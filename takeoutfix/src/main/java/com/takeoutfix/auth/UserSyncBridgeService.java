package com.takeoutfix.auth;

import com.takeoutfix.network.DirectAuthHttpsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javafx.application.Platform;
import javax.swing.*;
import java.awt.*;
import java.io.File;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Bridge between auth state, local persistent session file, and the GUI.
 *
 * Persistent login strategy:
 * - On startup, silent token verification is executed via SessionManager.
 * - Tokens are stored in the OS Keyring via CredentialStore.
 * - Public metadata is stored in ~/.takeoutfix/session.json.
 *
 * Cloud synchronization strategy:
 * - Only loads from Firebase once upon login to cache entitlements locally.
 * - During restoration, all operations update local session storage without repeated cloud calls.
 * - When the user pauses, stops/cancels, or completes an operation, or exits the application:
 *   checks online connectivity, and only if online, synchronizes usage totals to Firebase.
 */
@Service
public class UserSyncBridgeService {

    private static final Logger log = LoggerFactory.getLogger(UserSyncBridgeService.class);
    private static final String KEY_EMAIL = "email";

    private final ExecutorService executorService = Executors.newCachedThreadPool();
    private final java.util.concurrent.atomic.AtomicBoolean usageSyncRunning = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean retryStartupAuthentication = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean startupRetryRunning = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicLong sessionGeneration = new java.util.concurrent.atomic.AtomicLong();
    // Attribution only: a saved identity is not proof of a currently valid sign-in.
    private volatile String offlineUsageOwner;
    private final List<Consumer<Map<String, Object>>> listeners = new CopyOnWriteArrayList<>();
    private final FirebaseSyncService firebaseSyncService;
    private final CredentialStore credentialStore;
    private final GoogleAuthService googleAuthService;
    private final UsageAccumulator usageAccumulator;
    private final java.util.concurrent.ScheduledExecutorService usageCheckpoint = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "takeoutfix-usage-checkpoint");
        thread.setDaemon(true);
        return thread;
    });
    private final Object cloudEnrichmentLock = new Object();
    private long cloudEnrichmentGeneration;

    public UserSyncBridgeService() {
        this(new GoogleAuthService(), new CredentialStore());
    }

    @Autowired
    public UserSyncBridgeService(GoogleAuthService googleAuthService, CredentialStore credentialStore) {
        this(googleAuthService, credentialStore, new FirebaseSyncService());
    }

    UserSyncBridgeService(GoogleAuthService googleAuthService, CredentialStore credentialStore, FirebaseSyncService firebaseSyncService) {
        this.googleAuthService = googleAuthService;
        this.credentialStore = credentialStore;
        this.firebaseSyncService = firebaseSyncService;
        this.usageAccumulator = new UsageAccumulator(new UsageJournal(credentialStore.getConfigDir().toPath().resolve("pending-usage-v2")));
        usageCheckpoint.scheduleWithFixedDelay(this::checkpointCommittedUsage, 10, 10, java.util.concurrent.TimeUnit.SECONDS);
        usageCheckpoint.scheduleWithFixedDelay(this::syncIfOnline, 30, 30, java.util.concurrent.TimeUnit.SECONDS);
        UserController.setProfileUpdateListener(this::handleProfileUpdate);
    }

    public void recordCommittedOutput(long files, long bytes) {
        synchronized (UserController.class) {
            Object uid = UserController.hasSignedInCredentials()
                    ? UserController.getCurrentUserProfile().getOrDefault("uid", UserController.getCurrentUserProfile().get("googleId"))
                    : offlineUsageOwner;
            if (uid instanceof String id && !id.isBlank()) usageAccumulator.add(id, files, bytes);
        }
    }

    public void checkpointCommittedUsage() {
        try {
            usageAccumulator.checkpoint();
        } catch (java.io.IOException e) {
            log.warn("Could not checkpoint restored usage. It remains in memory for retry. Cause: {}", e.getClass().getSimpleName());
        }
    }

    public GoogleAuthService getGoogleAuthService() {
        return googleAuthService;
    }

    public SessionManager getSessionManager() {
        return googleAuthService.getSessionManager();
    }

    public void commitAuthenticatedSession(AuthSession session) {
        if (session == null || !session.isAuthenticated()) throw new IllegalArgumentException("Authenticated session required.");
        SessionManager manager = getSessionManager();
        synchronized (manager) {
            sessionGeneration.incrementAndGet();
            retryStartupAuthentication.set(false);
            offlineUsageOwner = null;
            manager.save(session);
            UserController.syncUser(session.toMap());
        }
        syncIfOnline();
    }

    public FirebaseSyncService getFirebaseSyncService() {
        return firebaseSyncService;
    }

    public void triggerCloudSync(Consumer<Boolean> onComplete) {
        final long generation;
        final Map<String, Object> current;
        synchronized (cloudEnrichmentLock) {
            generation = cloudEnrichmentGeneration;
            current = new HashMap<>(UserController.getCurrentUserProfile());
        }
        executorService.submit(() -> {
            Map<String, Object> enriched = new HashMap<>(current);
            try {
                DirectAuthHttpsService.enrichFromFirestoreIfPresent(enriched);
            } catch (Exception ignored) {
                // Non-fatal optional cloud enrichment failure
            }
            if (!applyCloudEnrichment(current, enriched, generation)) {
                if (onComplete != null) onComplete.accept(false);
                return;
            }
            firebaseSyncService.triggerImmediateSync(onComplete);
        });
    }

    static Map<String, Object> enrichmentChanges(Map<String, Object> original, Map<String, Object> enriched,
            Map<String, Object> active) {
        Map<String, Object> changes = new HashMap<>(enriched);
        changes.entrySet().removeIf(entry -> Objects.equals(original.get(entry.getKey()), entry.getValue())
                || !Objects.equals(original.get(entry.getKey()), active.get(entry.getKey())));
        return changes;
    }

    boolean applyCloudEnrichment(Map<String, Object> profile, Map<String, Object> enriched, long generation) {
        synchronized (cloudEnrichmentLock) {
            Object uid = profile.getOrDefault("uid", profile.get("googleId"));
            Map<String, Object> active = UserController.getCurrentUserProfile();
            Object activeUid = active.getOrDefault("uid", active.get("googleId"));
            if (generation != cloudEnrichmentGeneration || !(uid instanceof String id)
                    || id.isBlank() || !id.equals(activeUid) || !UserController.hasSignedInCredentials()) {
                return false;
            }
            UserController.updateUserProfile(enrichmentChanges(profile, enriched, active));
            saveProfileSession(active);
            return true;
        }
    }

    void invalidateCloudEnrichment() {
        synchronized (cloudEnrichmentLock) {
            cloudEnrichmentGeneration++;
        }
    }

    /** Attempts to send queued usage; unsuccessful batches stay on disk for retry. */
    public void syncIfOnline() {
        if (!isSignedIn()) {
            if (retryStartupAuthentication.get() && startupRetryRunning.compareAndSet(false, true)) {
                try {
                    verifyStartupSession(ignored -> startupRetryRunning.set(false));
                } catch (java.util.concurrent.RejectedExecutionException e) {
                    startupRetryRunning.set(false);
                    if (!executorService.isShutdown()) throw e;
                }
            }
            return;
        }
        if (!usageSyncRunning.compareAndSet(false, true)) {
            return;
        }
        try {
            executorService.submit(() -> {
                try {
                    if (!firebaseSyncService.hasPendingUsageForCurrentAccount()) return;
                    if (firebaseSyncService.pushCurrentTotalsToCloud()) firebaseSyncService.syncWithFirebase();
                } finally {
                    usageSyncRunning.set(false);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            usageSyncRunning.set(false);
            if (!executorService.isShutdown()) throw e;
        }
    }

    /**
     * Fast check to verify actual internet connectivity before executing cloud network calls.
     */
    public boolean checkOnlineConnectivity() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("8.8.8.8", 53), 1500);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void syncOnClose() {
        if (!isSignedIn()) return;
        try {
            if (checkOnlineConnectivity()) {
                firebaseSyncService.syncOnClose();
            } else {
                log.info("Application closed offline: cloud sync skipped safely.");
            }
        } catch (Exception ignored) {}
    }

    /**
     * IDE-style silent startup authentication.
     * Validates stored credentials against the token endpoint.
     */
    public void verifyStartupSession(Consumer<Boolean> onComplete) {
        long generation = sessionGeneration.get();
        executorService.submit(() -> {
            boolean valid = false;
            try {
                SessionManager manager = getSessionManager();
                synchronized (manager) {
                    if (generation == sessionGeneration.get() && !isSignedIn()) {
                        AuthSession saved = credentialStore.loadSession();
                        offlineUsageOwner = saved != null && saved.isAuthenticated() ? saved.getUid() : null;
                    }
                }
                SessionRestoreResult result = manager.restore();
                synchronized (manager) {
                    if (generation == sessionGeneration.get() && !isSignedIn()) {
                        retryStartupAuthentication.set(result instanceof SessionRestoreResult.AuthUnavailable);
                        if (!(result instanceof SessionRestoreResult.AuthUnavailable)) offlineUsageOwner = null;
                    }
                }
                if (result instanceof SessionRestoreResult.Authenticated auth) {
                    synchronized (manager) {
                        if (generation == sessionGeneration.get() && manager.getCurrentSession() == auth.session()) {
                            offlineUsageOwner = null;
                            UserController.syncUser(auth.session().toMap());
                            valid = true;
                        }
                    }
                    if (valid) {
                        triggerCloudSync(null);
                        syncIfOnline();
                    }
                }
            } catch (Exception e) {
                valid = false;
            }

            final boolean authOk = valid;
            runOnUiThread(() -> {
                if (onComplete != null) {
                    onComplete.accept(authOk);
                }
            });
        });
    }

    // ── Direct Email/Password & HTTPS Auth Methods ────────────────────────────

    public void signInWithEmail(String email, String password, Component parent,
            Consumer<Map<String, Object>> onSuccess, Consumer<String> onError) {
        executorService.submit(() -> {
            try {
                Map<String, Object> profile = DirectAuthHttpsService.signInWithEmailPassword(email, password);
                runOnUiThread(() -> {
                    UserController.syncUser(profile);
                    saveProfileSession(profile);
                    if (onSuccess != null) {
                        onSuccess.accept(profile);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    String msg = e.getMessage() != null ? e.getMessage() : "Authentication failed.";
                    if (onError != null) {
                        onError.accept(msg);
                    } else {
                        JOptionPane.showMessageDialog(parent, msg, "Sign-In Failed", JOptionPane.ERROR_MESSAGE);
                    }
                });
            }
        });
    }

    public void signUpWithEmail(String email, String password, Component parent,
            Consumer<Map<String, Object>> onSuccess, Consumer<String> onError) {
        executorService.submit(() -> {
            try {
                Map<String, Object> profile = DirectAuthHttpsService.signUpWithEmailPassword(email, password);
                runOnUiThread(() -> {
                    UserController.syncUser(profile);
                    saveProfileSession(profile);
                    if (onSuccess != null) {
                        onSuccess.accept(profile);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    String msg = e.getMessage() != null ? e.getMessage() : "Sign up failed.";
                    if (onError != null) {
                        onError.accept(msg);
                    } else {
                        JOptionPane.showMessageDialog(parent, msg, "Registration Failed", JOptionPane.ERROR_MESSAGE);
                    }
                });
            }
        });
    }

    public void sendPasswordReset(String email, Consumer<String> onSuccess, Consumer<String> onError) {
        executorService.submit(() -> {
            try {
                DirectAuthHttpsService.sendPasswordReset(email);
                runOnUiThread(() -> {
                    if (onSuccess != null) {
                        onSuccess.accept(DirectAuthHttpsService.PASSWORD_RESET_MESSAGE);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    String msg = e.getMessage() != null ? e.getMessage() : "Failed to send reset email.";
                    if (onError != null) {
                        onError.accept(msg);
                    }
                });
            }
        });
    }

    public void signInWithLinkOrToken(String input, Component parent, Consumer<Map<String, Object>> onSuccess,
            Consumer<String> onError) {
        executorService.submit(() -> {
            try {
                Map<String, Object> profile = DirectAuthHttpsService.parseAndAuthenticate(input);
                runOnUiThread(() -> {
                    UserController.syncUser(profile);
                    saveProfileSession(profile);
                    if (onSuccess != null) {
                        onSuccess.accept(profile);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    String msg = e.getMessage() != null ? e.getMessage() : "Verification failed.";
                    if (onError != null) {
                        onError.accept(msg);
                    } else {
                        JOptionPane.showMessageDialog(parent, msg, "Sign-In Failed", JOptionPane.ERROR_MESSAGE);
                    }
                });
            }
        });
    }

    // ── Browser Google Authentication Flow ───────────────────────────────────

    public static void openGoogleLogin(Component parent) {
        new GoogleAuthService().authenticate().whenComplete((session, error) -> runOnUiThread(() -> {
            if (error != null) {
                JOptionPane.showMessageDialog(parent,
                        "Google Sign-In was cancelled or failed:\n" + error.getMessage(),
                        "Sign-In Error", JOptionPane.ERROR_MESSAGE);
            } else if (session != null && session.isAuthenticated()) {
                UserController.syncUser(session.toMap());
                saveSessionFile(session.toMap());
                JOptionPane.showMessageDialog(parent,
                        "Welcome back, " + session.getDisplayName() + "!\nYour session is active.",
                        "Sign-In Successful", JOptionPane.INFORMATION_MESSAGE);
            }
        }));
    }

    public void startBrowserSignIn(Component parent) {
        googleAuthService.authenticate().whenComplete((session, error) -> runOnUiThread(() -> {
            if (error != null) {
                log.error("[Auth] Browser sign-in did not complete: {}", error.getClass().getSimpleName());
            } else if (session != null && session.isAuthenticated()) {
                UserController.syncUser(session.toMap());
                triggerCloudSync(null);
                if (parent != null) {
                    JOptionPane.showMessageDialog(parent,
                            "Welcome back, " + session.getDisplayName() + "!\nYou are now signed in.",
                            "Sign-In Successful", JOptionPane.INFORMATION_MESSAGE);
                }
            }
        }));
    }

    // ── Session persistence ──────────────────────────────────────────────────

    public static void saveSessionFile(Map<String, Object> profile) {
        saveSessionFile(profile, new CredentialStore());
    }

    private void saveProfileSession(Map<String, Object> profile) {
        saveSessionFile(profile, credentialStore);
    }

    private static void saveSessionFile(Map<String, Object> profile, CredentialStore store) {
        if (profile == null || profile.isEmpty())
            return;
        try {
            AuthSession session = AuthSession.fromMap(profile);
            if (session != null && session.isValid()) {
                store.saveSession(session);
            }
        } catch (Exception ignored) {
            // Non-fatal session persistence failure
        }
    }

    // ── Listener management ──────────────────────────────────────────────────

    public void addListener(Consumer<Map<String, Object>> listener) {
        listeners.add(listener);
        runOnUiThread(() -> listener.accept(UserController.getCurrentUserProfile()));
    }

    private void handleProfileUpdate(Map<String, Object> profile) {
        saveProfileSession(profile);
        for (Consumer<Map<String, Object>> listener : listeners) {
            try {
                listener.accept(profile);
            } catch (Exception ignored) {
                // Non-fatal listener callback failure
            }
        }
    }

    // ── Profile accessors ────────────────────────────────────────────────────

    public Map<String, Object> getCurrentProfile() {
        return UserController.getCurrentUserProfile();
    }

    public boolean isSignedIn() {
        return UserController.hasSignedInCredentials();
    }

    public String getCurrentEmail() {
        if (!isSignedIn()) {
            return "Guest · " + GuestQuotaStore.MAX_GUEST_FILES + " files";
        }
        return (String) getCurrentProfile().getOrDefault(KEY_EMAIL, "");
    }

    public String getCurrentName() {
        if (!isSignedIn()) {
            return "Guest User";
        }
        return (String) getCurrentProfile().getOrDefault("name",
                getCurrentProfile().getOrDefault("displayName", "Google User"));
    }

    public boolean isPaymentsEnabled() {
        return Boolean.TRUE.equals(getCurrentProfile().get("enablePricingAndPayments"));
    }

    private static final Map<String, Integer> PLAN_RANK = Map.of(
            "guest", -1, "free", 0, "recovery_pass", 1, "pro", 2, "super", 3);

    public String getCurrentPlan() {
        if (!isSignedIn()) {
            return "guest";
        }
        if (!isPaymentsEnabled()) {
            return "free";
        }
        return String.valueOf(getCurrentProfile().getOrDefault("plan", "free"));
    }

    public boolean isSuper() {
        if (!isSignedIn()) return false;
        if (!isPaymentsEnabled() || isFreeUnlimited()) return true;
        if (Boolean.TRUE.equals(getCurrentProfile().get("isAdmin"))) return true;
        return "super".equalsIgnoreCase(getCurrentPlan());
    }

    public boolean isProOrSuper() {
        if (!isSignedIn()) return false;
        if (!isPaymentsEnabled() || isFreeUnlimited()) return true;
        if (Boolean.TRUE.equals(getCurrentProfile().get("isAdmin"))) return true;
        return PLAN_RANK.getOrDefault(getCurrentPlan().toLowerCase(), 0) >= PLAN_RANK.get("pro");
    }

    public boolean isFreeUnlimited() {
        if (!isSignedIn()) return false;
        if (!isPaymentsEnabled()) return true;
        return Boolean.TRUE.equals(getCurrentProfile().get("isFreeUnlimited"))
                || Boolean.TRUE.equals(getCurrentProfile().get("isFreePromoActive"))
                || Boolean.TRUE.equals(getCurrentProfile().get("isAdmin"));
    }

    public boolean isFeaturesUnlocked() {
        if (!isPaymentsEnabled()) return true;
        return Boolean.TRUE.equals(getCurrentProfile().get("unlockFreeFeatures")) || isSuper();
    }

    public boolean isFeatureAllowed(String feature) {
        if (!isPaymentsEnabled() || isFeaturesUnlocked()) return true;
        if (feature == null || feature.isBlank()) return true;
        String f = feature.toLowerCase();
        if (f.contains("duplicate") || f.contains("compare") || f.contains("vault") || f.contains("ad_free")) {
            return isSuper();
        }
        if (f.contains("history")) {
            return isProOrSuper();
        }
        return isSignedIn();
    }

    public long getUsedFiles() {
        if (!isSignedIn()) return GuestQuotaStore.getRestoredFiles();
        Map<String, Object> p = getCurrentProfile();
        long f1 = getNumeric(p.get("usedFiles"));
        long f2 = getNumeric(p.get("filesProcessed"));
        long f3 = getNumeric(p.get("totalRestored"));
        long f4 = getNumeric(p.get("lifetimeFiles"));
        long f5 = getNumeric(p.get("totalFilesProcessed"));
        return Math.max(f1, Math.max(f2, Math.max(f3, Math.max(f4, f5))));
    }

    public long getUsedBytes() {
        if (!isSignedIn()) return GuestQuotaStore.getRestoredBytes();
        Map<String, Object> p = getCurrentProfile();
        long b1 = getNumeric(p.get("usedBytes"));
        long b2 = getNumeric(p.get("bytesProcessed"));
        long b3 = getNumeric(p.get("totalBytes"));
        long b4 = getNumeric(p.get("lifetimeBytes"));
        long b5 = getNumeric(p.get("totalBytesProcessed"));
        return Math.max(b1, Math.max(b2, Math.max(b3, Math.max(b4, b5))));
    }

    public long getMaxFiles() {
        if (!isSignedIn()) return GuestQuotaStore.MAX_GUEST_FILES;
        if (!isPaymentsEnabled() || isFreeUnlimited() || isProOrSuper()) return Long.MAX_VALUE;
        @SuppressWarnings("unchecked")
        Map<String, long[]> thresholds = (Map<String, long[]>) getCurrentProfile().get("tierThresholds");
        String plan = getCurrentPlan().toLowerCase();
        if (thresholds != null && thresholds.containsKey(plan)) {
            return thresholds.get(plan)[0];
        }
        return "recovery_pass".equals(plan) ? 3000L : 250L;
    }

    public long getMaxBytes() {
        if (!isSignedIn()) return Long.MAX_VALUE;
        if (!isPaymentsEnabled() || isFreeUnlimited() || isProOrSuper()) return Long.MAX_VALUE;
        @SuppressWarnings("unchecked")
        Map<String, long[]> thresholds = (Map<String, long[]>) getCurrentProfile().get("tierThresholds");
        String plan = getCurrentPlan().toLowerCase();
        if (thresholds != null && thresholds.containsKey(plan)) {
            long mb = thresholds.get(plan)[1];
            return mb == Long.MAX_VALUE ? Long.MAX_VALUE : mb * 1024L * 1024L;
        }
        return "recovery_pass".equals(plan) ? 3072L * 1024L * 1024L : 500L * 1024L * 1024L;
    }

    public boolean canProcessMoreFiles() {
        return canProcessMoreFiles(1);
    }

    public boolean canProcessMoreFiles(long nextFilesCount) {
        if (nextFilesCount < 0) return false;
        if (!isSignedIn()) return nextFilesCount <= GuestQuotaStore.getRemainingFiles();
        long max = getMaxFiles();
        return max == Long.MAX_VALUE || (getUsedFiles() + nextFilesCount) <= max;
    }

    public boolean canProcessMoreBytes(long nextBytes) {
        if (nextBytes < 0) return false;
        if (!isSignedIn()) return true;
        long max = getMaxBytes();
        return max == Long.MAX_VALUE || (getUsedBytes() + nextBytes) <= max;
    }

    public boolean isQuotaExceeded() {
        if (!isSignedIn()) return GuestQuotaStore.isExhausted();
        long maxFiles = getMaxFiles();
        long maxBytes = getMaxBytes();
        return (maxFiles != Long.MAX_VALUE && getUsedFiles() >= maxFiles)
                || (maxBytes != Long.MAX_VALUE && getUsedBytes() >= maxBytes);
    }

    public boolean pushRecoveryToCloud(int scanned, int matched, int unmatched, int errors, long bytesProcessed, long durationMs) {
        return firebaseSyncService.pushRecoveryToCloud(scanned, matched, unmatched, errors, bytesProcessed, durationMs);
    }

    private static void runOnUiThread(Runnable action) {
        if (action == null) return;
        try {
            if (Platform.isFxApplicationThread()) {
                action.run();
            } else {
                Platform.runLater(action);
            }
        } catch (IllegalStateException toolkitNotInitialized) {
            action.run();
        }
    }

    public void recordUsage(int files, long bytes) {
        if (isSignedIn()) UserController.incrementUsage(files, bytes);
        else GuestQuotaStore.recordRestoration(files, bytes);
    }

    // ── Mutators ─────────────────────────────────────────────────────────────

    public void signIn(String email, String plan) {
        Map<String, Object> updates = new HashMap<>(getCurrentProfile());
        updates.put(KEY_EMAIL, email);
        updates.put("plan", (plan == null || plan.isEmpty()) ? "free" : plan);
        updates.putIfAbsent("usedFiles", 0L);
        updates.putIfAbsent("usedBytes", 0L);
        UserController.updateUserProfile(updates);
    }

    /**
     * Explicit user-initiated sign-out. Deletes all local session and repository
     * state.
     */
    public boolean signOut() {
        synchronized (getSessionManager()) {
            return signOutLocked();
        }
    }

    private boolean signOutLocked() {
        sessionGeneration.incrementAndGet();
        retryStartupAuthentication.set(false);
        offlineUsageOwner = null;
        File sessionFile = new File(credentialStore.getConfigDir(), "session.json");
        File usersFile = new File(credentialStore.getConfigDir(), "users.json");
        invalidateCloudEnrichment();
        synchronized (UserController.class) {
            UserController.logout();
            firebaseSyncService.clearCachedTokens();
        }
        boolean cleared = true;
        try {
            cleared = credentialStore.clear();
        } catch (Exception e) {
            cleared = false;
            log.warn("Could not clear stored credentials: {}", e.getClass().getSimpleName());
        }
        try {
            if (!googleAuthService.signOut()) cleared = false;
        } catch (Exception e) {
            cleared = false;
            log.warn("Could not clear Google sign-in credentials: {}", e.getClass().getSimpleName());
        }
        try {
            if (sessionFile.exists()) {
                Files.deleteIfExists(sessionFile.toPath());
            }
        } catch (Exception e) {
            cleared = false;
            log.warn("Could not remove session file: {}", e.getClass().getSimpleName());
        }

        try {
            if (usersFile.exists()) {
                Files.deleteIfExists(usersFile.toPath());
            }
        } catch (Exception e) {
            cleared = false;
            log.warn("Could not remove local account file: {}", e.getClass().getSimpleName());
        }

        handleProfileUpdate(new HashMap<>());
        return cleared;
    }

    public void syncFromCloud(Map<String, Object> updates) {
        UserController.updateUserProfile(updates);
    }

    public void recordUsage(long files, long bytes) {
        recordUsageInternal(files, bytes, false);
    }

    public void recordUsageSync(long files, long bytes) {
        recordUsageInternal(files, bytes, true);
    }

    private void recordUsageInternal(long files, long bytes, boolean synchronous) {
        UserController.incrementUsage(files, bytes);
        saveProfileSession(UserController.getCurrentUserProfile());
        // Usage counts are saved purely into local storage/session during active execution.
        // Network cloud synchronization is invoked only when paused, stopped, completed,
        // or on app exit, preventing excessive and frequent network requests.
    }

    public void shutdown() {
        usageCheckpoint.shutdown();
        checkpointCommittedUsage();
        executorService.shutdownNow();
    }

    public static long getNumeric(Object obj) {
        if (obj instanceof Number num)
            return num.longValue();
        if (obj instanceof String str) {
            try {
                return Long.parseLong(str);
            } catch (Exception ignored) {
                // Return fallback 0 if parse fails
            }
        }
        return 0;
    }
}

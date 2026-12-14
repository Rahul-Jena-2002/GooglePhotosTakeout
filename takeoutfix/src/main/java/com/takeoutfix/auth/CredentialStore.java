package com.takeoutfix.auth;

import com.github.javakeyring.Keyring;
import com.github.javakeyring.KeyringStorageType;
import com.github.javakeyring.PasswordAccessException;
import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Crypt32Util;
import com.sun.jna.platform.win32.WinCrypt;
import com.sun.jna.platform.win32.WinError;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import org.springframework.stereotype.Component;

import java.util.Base64;

/**
 * Production-Grade Secure Credential Storage for TakeoutFix Desktop.
 *
 * Architecture:
 * - Public metadata (~/.takeoutfix/session.json): Non-sensitive account descriptors (uid, email, displayName).
 * - Ephemeral ID token & Long-Lived Refresh Token:
 *     * Primary: Native OS Credential Facility via Keyring (Windows Credential Manager, macOS Keychain, Linux Secret Service)
 *     * Fallback: Windows DPAPI. On other platforms an unavailable keyring leaves tokens in memory.
 *     * Plaintext tokens are NEVER stored in session.json.
 */
@Component
public class CredentialStore {

    public enum StorageTier {
        OS_KEYRING,
        ENCRYPTED_VAULT_FALLBACK,
        NONE
    }

    private static final Logger log = LoggerFactory.getLogger(CredentialStore.class);

    private final File configDir;
    private final File sessionMetadataFile;
    private final File encryptedCredentialsFile;

    private static final String SERVICE_NAME = "TakeoutFix";
    private static final String KEY_EMAIL = "email";
    private static final String KEY_REFRESH_TOKEN = "refreshToken";
    private static final String KEY_ID_TOKEN = "idToken";
    private static final String DPAPI_PREFIX = "dpapi-v1:";

    private static final int GCM_TAG_LENGTH = 128;
    private static final int PBKDF2_ITERATIONS = 65_536;
    private static final int KEY_LENGTH = 256;

    public CredentialStore() {
        this(new File(System.getProperty("user.home"), ".takeoutfix"));
    }

    public CredentialStore(File configDir) {
        this.configDir = configDir != null ? configDir : new File(System.getProperty("user.home"), ".takeoutfix");
        this.sessionMetadataFile = new File(this.configDir, "session.json");
        this.encryptedCredentialsFile = new File(this.configDir, ".credentials.enc");
        if (!this.configDir.exists()) {
            this.configDir.mkdirs();
        }
    }

    public File getConfigDir() {
        return configDir;
    }

    /**
     * Loads session credentials. Reads metadata from session.json and tokens from OS Keyring.
     */
    public synchronized AuthSession loadSession() {
        StoredSession stored = readSession(true);
        return stored == null ? null : stored.session();
    }

    private record StoredSession(AuthSession session, StorageTier tier) {}

    // Status checks must validate the same identity as startup without migrating any files.
    private StoredSession readSession(boolean migrate) {
        try {
            if (!sessionMetadataFile.isFile()) return null;
            JSONObject meta = new JSONObject(Files.readString(sessionMetadataFile.toPath(), StandardCharsets.UTF_8));
            String uid = meta.optString("uid", meta.optString("localId", ""));
            String email = meta.optString(KEY_EMAIL, "");
            if (uid.isBlank() || email.isBlank()) return null;

            boolean legacy = !meta.has("tokenStorage");
            StorageTier tier = legacy ? StorageTier.OS_KEYRING : StorageTier.valueOf(meta.getString("tokenStorage"));
            if (tier == StorageTier.NONE) return null;

            String displayName = meta.optString("displayName", email.split("@")[0]);
            String photoUrl = meta.optString("photoURL", meta.optString("photoUrl", ""));
            long expiresAt = meta.optLong("expiresAt", 0L);

            // Fetch tokens from secure OS Keyring (or encrypted fallback)
            String refreshToken = null;
            String idToken = null;

            JSONObject securePayload = tier == StorageTier.OS_KEYRING ? loadFromKeyring(email) : loadEncryptedBackup();
            if (legacy && securePayload == null) {
                tier = StorageTier.ENCRYPTED_VAULT_FALLBACK;
                securePayload = loadEncryptedBackup();
            }
            if (securePayload != null) {
                // A crash can leave the previous session.json beside another account's new backup.
                // Older protected records lack identity fields until the next successful save.
                if ((securePayload.has("uid") || securePayload.has(KEY_EMAIL))
                        && (!uid.equals(securePayload.optString("uid", ""))
                        || !email.equals(securePayload.optString(KEY_EMAIL, "")))) {
                    log.warn("[CredentialStore] Account details do not match saved credentials. Sign in again.");
                    return null;
                }
                refreshToken = securePayload.optString(KEY_REFRESH_TOKEN, "");
                idToken = securePayload.optString(KEY_ID_TOKEN, "");
            }

            // Compatibility fallback if migrating from older plaintext session.json
            if ((refreshToken == null || refreshToken.isBlank()) && legacy && meta.has(KEY_REFRESH_TOKEN)) {
                tier = StorageTier.NONE;
                refreshToken = meta.optString(KEY_REFRESH_TOKEN, "");
                if (idToken == null || idToken.isBlank()) {
                    idToken = meta.optString(KEY_ID_TOKEN, meta.optString("token", ""));
                }
            }

            if (refreshToken == null || refreshToken.isBlank()) {
                return null;
            }

            AuthSession session = new AuthSession(uid, email, displayName, photoUrl, idToken != null ? idToken : "",
                    refreshToken, expiresAt, meta.optString("provider", "unknown"));
            if (!migrate) return new StoredSession(session, tier);

            boolean legacyBackup = false;
            try {
                legacyBackup = securePayload != null && encryptedCredentialsFile.isFile()
                        && tier == StorageTier.ENCRYPTED_VAULT_FALLBACK
                        && !Files.readString(encryptedCredentialsFile.toPath(), StandardCharsets.UTF_8).startsWith(DPAPI_PREFIX);
            } catch (IOException e) {
                log.warn("[CredentialStore] Could not inspect legacy credential backup: {}", e.getClass().getSimpleName());
            }
            if (session.isAuthenticated() && (legacyBackup || meta.has(KEY_REFRESH_TOKEN) || meta.has(KEY_ID_TOKEN) || meta.has("token"))) {
                try {
                    tier = saveTokensToSecureStore(session);
                    if (tier != StorageTier.NONE) {
                        meta.remove(KEY_REFRESH_TOKEN);
                        meta.remove(KEY_ID_TOKEN);
                        meta.remove("token");
                        meta.put("tokenStorage", tier.name());
                        writeAtomically(sessionMetadataFile.toPath(), meta.toString(2));
                        if (tier == StorageTier.OS_KEYRING) Files.deleteIfExists(encryptedCredentialsFile.toPath());
                    }
                } catch (Exception e) {
                    log.warn("[CredentialStore] Could not migrate legacy session credentials: {}", e.getClass().getSimpleName());
                }
            }
            return new StoredSession(session, tier);
        } catch (Exception e) {
            log.error("[CredentialStore] Failed to load session: {}", e.getClass().getSimpleName());
        }
        return null;
    }

    /**
     * Saves session: persists tokens into OS Keyring and public profile metadata to session.json.
     */
    public synchronized void saveSession(AuthSession session) {
        if (session == null || !session.isAuthenticated()) {
            return;
        }

        try {
            if (!configDir.exists()) {
                configDir.mkdirs();
            }

            // 1. Securely store tokens in OS Keyring / Encrypted Vault
            StorageTier storageTier = saveTokensToSecureStore(session);

            // 2. Persist public metadata ONLY to session.json (No plaintext tokens)
            JSONObject meta = new JSONObject();
            meta.put("uid", session.getUid());
            meta.put("localId", session.getUid());
            meta.put(KEY_EMAIL, session.getEmail());
            meta.put("displayName", session.getDisplayName());
            meta.put("photoURL", session.getPhotoUrl());
            meta.put("provider", session.getProvider());
            meta.put("expiresAt", session.getExpiresAt());
            meta.put("lastActive", System.currentTimeMillis());
            meta.put("tokenStorage", storageTier.name());

            writeAtomically(sessionMetadataFile.toPath(), meta.toString(2));
            if (storageTier != StorageTier.ENCRYPTED_VAULT_FALLBACK) {
                try {
                    Files.deleteIfExists(encryptedCredentialsFile.toPath());
                } catch (Exception e) {
                    log.warn("[CredentialStore] Could not remove legacy credential backup: {}", e.getClass().getSimpleName());
                }
            }

        } catch (Exception e) {
            log.error("[CredentialStore] Failed to save credentials: {}", e.getClass().getSimpleName());
            throw new IllegalStateException("Could not save sign-in information on this device.", e);
        }
    }

    /**
     * Wipes credentials completely from OS Keyring, encrypted vault, and session.json.
     * Each step is isolated so that failure in one does not abort the remaining cleanup steps.
     */
    public synchronized boolean clear() {
        boolean cleared = true;
        // 1. Extract email BEFORE deleting the metadata file
        String accountEmail = null;
        if (sessionMetadataFile.exists()) {
            try {
                String metaContent = Files.readString(sessionMetadataFile.toPath(), StandardCharsets.UTF_8);
                if (metaContent != null && !metaContent.isBlank()) {
                    JSONObject meta = new JSONObject(metaContent);
                    accountEmail = meta.optString(KEY_EMAIL, null);
                }
                if (accountEmail == null || accountEmail.isBlank()) {
                    cleared = false;
                    log.warn("[CredentialStore] Session metadata has no account email; keyring cleanup cannot be verified.");
                }
            } catch (Exception e) {
                cleared = false;
                log.warn("[CredentialStore] Failed to read session metadata during sign-out: {}", e.getClass().getSimpleName());
            }
        }

        // 2. Delete from OS Keyring (Isolated try-catch, explicit logging, non-aborting)
        if (accountEmail != null && !accountEmail.isBlank()) {
            try (Keyring keyring = Keyring.create()) {
                try {
                    keyring.deletePassword(SERVICE_NAME, accountEmail);
                } catch (PasswordAccessException error) {
                    // java-keyring reports CredDelete's Windows error code in the exception message.
                    if (keyring.getKeyringStorageType() != KeyringStorageType.WINDOWS_CREDENTIAL_STORE
                            || !("Error code " + WinError.ERROR_NOT_FOUND).equals(error.getMessage())) {
                        throw error;
                    }
                }
                log.info("[CredentialStore] No credentials remain in the OS keyring for this account.");
            } catch (Exception e) {
                cleared = false;
                log.error("[CredentialStore] Failed to remove credentials from the OS keyring: {}", e.getClass().getSimpleName());
            }
        }

        // 3. Delete encrypted fallback vault (Isolated try-catch)
        if (encryptedCredentialsFile.exists()) {
            try {
                Files.deleteIfExists(encryptedCredentialsFile.toPath());
            } catch (Exception e) {
                cleared = false;
                log.error("[CredentialStore] Failed to delete encrypted credentials vault file: {}", e.getClass().getSimpleName());
            }
        }

        // 4. Delete session metadata file (Isolated try-catch, guaranteed to run)
        if (sessionMetadataFile.exists()) {
            try {
                Files.deleteIfExists(sessionMetadataFile.toPath());
            } catch (Exception e) {
                cleared = false;
                log.error("[CredentialStore] Failed to delete session.json: {}", e.getClass().getSimpleName());
            }
        }
        return cleared;
    }

    public synchronized boolean hasStoredCredential() {
        return readSession(false) != null;
    }

    /** Returns the verified storage tier for the current account only. */
    public synchronized StorageTier getStorageTier(String account) {
        if (account == null || account.isBlank()) return StorageTier.NONE;
        StoredSession stored = readSession(false);
        return stored != null && stored.session().getEmail().equalsIgnoreCase(account)
                ? stored.tier() : StorageTier.NONE;
    }

    private static final java.util.concurrent.atomic.AtomicBoolean KEYRING_LOGGED = new java.util.concurrent.atomic.AtomicBoolean(false);

    private static void logKeyringSaveFailure(Exception error) {
        if (KEYRING_LOGGED.compareAndSet(false, true)) {
            log.warn("[CredentialStore] Could not save to the OS keyring ({}).",
                    error.getClass().getSimpleName());
        }
    }

    // ── OS Keyring & Authenticated AES-GCM Storage ───────────────────────────

    private StorageTier saveTokensToSecureStore(AuthSession session) throws IOException {
        JSONObject payload = new JSONObject();
        payload.put("uid", session.getUid());
        payload.put(KEY_EMAIL, session.getEmail());
        payload.put(KEY_REFRESH_TOKEN, session.getRefreshToken());
        payload.put(KEY_ID_TOKEN, session.getIdToken());
        payload.put("savedAt", System.currentTimeMillis());

        String serialized = payload.toString();

        if (saveToKeyring(session.getEmail(), serialized)) {
            return StorageTier.OS_KEYRING;
        }
        if (!supportsWindowsBackup()) return StorageTier.NONE;
        saveWindowsBackup(serialized);
        return StorageTier.ENCRYPTED_VAULT_FALLBACK;
    }

    boolean supportsWindowsBackup() {
        return Platform.isWindows();
    }

    boolean saveToKeyring(String account, String serialized) {
        try (Keyring keyring = Keyring.create()) {
            keyring.setPassword(SERVICE_NAME, account, serialized);
            boolean verified = serialized.equals(keyring.getPassword(SERVICE_NAME, account));
            if (!verified) log.warn("[CredentialStore] OS keyring write could not be verified.");
            return verified;
        } catch (Exception error) {
            logKeyringSaveFailure(error);
            return false;
        }
    }

    JSONObject loadFromKeyring(String account) {
        try (Keyring keyring = Keyring.create()) {
            String secret = keyring.getPassword(SERVICE_NAME, account);
            if (secret != null && !secret.isBlank()) {
                return new JSONObject(secret);
            }
        } catch (Exception error) {
            // The backend can report missing entries as errors. Keep the next keyring attempt available.
            log.debug("[CredentialStore] Could not read from the OS keyring: {}", error.getClass().getSimpleName());
        }

        return null;
    }

    private JSONObject loadEncryptedBackup() {
        if (encryptedCredentialsFile.exists()) {
            try {
                String encContent = Files.readString(encryptedCredentialsFile.toPath(), StandardCharsets.UTF_8);
                if (encContent != null && !encContent.isBlank()) {
                    String decrypted = decrypt(encContent.trim());
                    if (decrypted != null && !decrypted.isBlank()) {
                        return new JSONObject(decrypted);
                    }
                }
            } catch (Exception ignored) {
                // Decryption error or corrupt file
            }
        }

        return null;
    }

    private void saveWindowsBackup(String serialized) throws IOException {
        byte[] protectedData = Crypt32Util.cryptProtectData(
                serialized.getBytes(StandardCharsets.UTF_8), WinCrypt.CRYPTPROTECT_UI_FORBIDDEN);
        writeAtomically(encryptedCredentialsFile.toPath(), DPAPI_PREFIX + Base64.getEncoder().encodeToString(protectedData));
    }

    static void writeAtomically(java.nio.file.Path destination, String contents) throws IOException {
        java.nio.file.Path target = destination.toAbsolutePath();
        java.nio.file.Path temporary = Files.createTempFile(target.getParent(), ".takeoutfix-", ".tmp");
        try {
            Files.writeString(temporary, contents, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            try { Files.deleteIfExists(temporary); }
            catch (IOException cleanupError) { e.addSuppressed(cleanupError); }
            throw e;
        }
    }

    private String decrypt(String ciphertextBundle) {
        try {
            if (ciphertextBundle.startsWith(DPAPI_PREFIX)) {
                if (!Platform.isWindows()) return null;
                byte[] data = Base64.getDecoder().decode(ciphertextBundle.substring(DPAPI_PREFIX.length()));
                return new String(Crypt32Util.cryptUnprotectData(data, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN),
                        StandardCharsets.UTF_8);
            }
            String[] parts = ciphertextBundle.split(":");
            if (parts.length != 2) return null;

            byte[] iv = Base64.getDecoder().decode(parts[0]);
            byte[] cipherText = Base64.getDecoder().decode(parts[1]);

            SecretKey key = deriveKey();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH, iv);
            cipher.init(Cipher.DECRYPT_MODE, key, spec);

            byte[] plainBytes = cipher.doFinal(cipherText);
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private SecretKey deriveKey() throws GeneralSecurityException {
        String userHome = System.getProperty("user.home", "takeoutfix");
        String userName = System.getProperty("user.name", "operator");
        String osArch = System.getProperty("os.arch", "x86_64");

        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] salt = md.digest(("TakeoutFix-Vault-Salt:" + userHome + ":" + userName).getBytes(StandardCharsets.UTF_8));

        char[] passphrase = ("TKFX-Secure-Storage:" + userName + "@" + osArch).toCharArray();
        PBEKeySpec spec = new PBEKeySpec(passphrase, salt, PBKDF2_ITERATIONS, KEY_LENGTH);
        SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        byte[] keyBytes = factory.generateSecret(spec).getEncoded();
        return new SecretKeySpec(keyBytes, "AES");
    }
}

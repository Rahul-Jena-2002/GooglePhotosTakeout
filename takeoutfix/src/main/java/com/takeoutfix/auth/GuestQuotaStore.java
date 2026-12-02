package com.takeoutfix.auth;

import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.prefs.Preferences;

/**
 * Local persistent quota tracker for Guest Mode (unauthenticated trial).
 * Enforces a cumulative 100-file guest allowance.
 * Uses dual-vault redundancy: standard JSON file + OS Java Preferences
 * so deleting either one automatically self-heals from the other.
 */
public final class GuestQuotaStore {

    private static final Logger log = LoggerFactory.getLogger(GuestQuotaStore.class);

    public static final int MAX_GUEST_FILES = 100;

    private static final File CONFIG_DIR = new File(System.getProperty("user.home"), ".takeoutfix");
    private static final File GUEST_QUOTA_FILE = new File(CONFIG_DIR, "guest_quota.json");

    private static final Preferences PREFS = Preferences.userNodeForPackage(GuestQuotaStore.class);
    private static final String PREF_KEY_FILES = "guest_quota_files";
    private static final String PREF_KEY_BYTES = "guest_quota_bytes";

    private static int cachedFiles = -1;
    private static long cachedBytes = -1;
    private static final GuestQuotaReservations RESERVATIONS = new GuestQuotaReservations(MAX_GUEST_FILES);

    public enum ReservationStatus { RESERVED, WAIT, LIMIT }
    public record ReservationAttempt(ReservationStatus status, Object token) {}

    private GuestQuotaStore() {}

    private static synchronized void loadIfNeeded() {
        if (cachedFiles >= 0 && cachedBytes >= 0) {
            return;
        }

        int fileCount = 0;
        long byteCount = 0;

        // 1. Read from OS Preferences (Registry on Windows)
        try {
            fileCount = PREFS.getInt(PREF_KEY_FILES, 0);
            byteCount = PREFS.getLong(PREF_KEY_BYTES, 0L);
        } catch (Exception ignored) {}

        // 2. Read from encrypted/locked local SQLite vault
        LocalSecureVault vault = LocalSecureVault.getInstance();
        fileCount = Math.max(fileCount, vault.getLong("guest_quota_files").orElse(0L).intValue());
        byteCount = Math.max(byteCount, vault.getLong("guest_quota_bytes").orElse(0L));

        // 3. One-time migration from legacy plain JSON file (if present), then remove plain file
        if (GUEST_QUOTA_FILE.exists()) {
            try {
                String content = Files.readString(GUEST_QUOTA_FILE.toPath(), StandardCharsets.UTF_8);
                JSONObject json = new JSONObject(content);
                int jsonFiles = json.optInt("files", 0);
                long jsonBytes = json.optLong("bytes", 0);
                fileCount = Math.max(fileCount, jsonFiles);
                byteCount = Math.max(byteCount, jsonBytes);
                Files.deleteIfExists(GUEST_QUOTA_FILE.toPath());
            } catch (Exception e) {
                log.warn("Failed to migrate guest quota store: {}", e.getClass().getSimpleName());
            }
        }

        cachedFiles = Math.max(0, fileCount);
        cachedBytes = Math.max(0L, byteCount);

        // Re-persist so missing/cleared vault is instantly self-healed
        persist();
    }

    private static synchronized void persist() {
        // 1. Persist to OS Preferences
        try {
            PREFS.putInt(PREF_KEY_FILES, cachedFiles);
            PREFS.putLong(PREF_KEY_BYTES, cachedBytes);
            PREFS.flush();
        } catch (Exception e) {
            log.warn("Failed to flush preferences: {}", e.getClass().getSimpleName());
        }

        // 2. Persist to encrypted/locked SQLite vault
        LocalSecureVault vault = LocalSecureVault.getInstance();
        vault.putLong("guest_quota_files", cachedFiles);
        vault.putLong("guest_quota_bytes", cachedBytes);
    }

    public static synchronized int getRestoredFiles() {
        loadIfNeeded();
        return cachedFiles;
    }

    public static synchronized long getRestoredBytes() {
        loadIfNeeded();
        return cachedBytes;
    }

    public static synchronized void recordRestoration(int files, long bytes) {
        loadIfNeeded();
        cachedFiles += Math.max(0, files);
        cachedBytes += Math.max(0, bytes);
        persist();
    }

    public static synchronized ReservationAttempt tryReserve(long bytes) {
        loadIfNeeded();
        GuestQuotaReservations.Attempt attempt = RESERVATIONS.tryReserve(cachedFiles, bytes);
        return new ReservationAttempt(ReservationStatus.valueOf(attempt.status().name()), attempt.token());
    }

    public static synchronized void finishReservation(Object token, boolean completed) {
        long bytes = RESERVATIONS.release(token);
        if (completed) recordRestoration(1, bytes);
    }

    public static synchronized boolean isExhausted() {
        loadIfNeeded();
        return cachedFiles >= MAX_GUEST_FILES;
    }

    public static synchronized int getRemainingFiles() {
        loadIfNeeded();
        return Math.max(0, MAX_GUEST_FILES - cachedFiles);
    }

    public static synchronized void resetForTesting() {
        cachedFiles = 0;
        cachedBytes = 0;
        if (GUEST_QUOTA_FILE.exists()) {
            try {
                GUEST_QUOTA_FILE.delete();
            } catch (Exception ignored) {}
        }
    }
}

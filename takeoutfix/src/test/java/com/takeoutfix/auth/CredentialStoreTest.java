package com.takeoutfix.auth;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

public class CredentialStoreTest {

    @TempDir
    Path tempDir;

    private CredentialStore store;

    @BeforeEach
    public void setup() {
        store = new CredentialStore(tempDir.toFile());
        store.clear();
    }

    @AfterEach
    public void tearDown() {
        if (store != null) {
            store.clear();
        }
    }

    @Test
    public void clearReportsMissingAccountIdentity() throws Exception {
        Path config = java.nio.file.Files.createDirectory(tempDir.resolve("missing-account"));
        java.nio.file.Files.writeString(config.resolve("session.json"), "{}");
        CredentialStore fake = new CredentialStore(config.toFile());
        assertFalse(fake.clear());
        assertFalse(java.nio.file.Files.exists(config.resolve("session.json")));
    }

    @Test
    public void clearReportsFailureAndContinuesOtherCleanup() throws Exception {
        Path config = java.nio.file.Files.createDirectory(tempDir.resolve("clear-failure"));
        Path metadata = java.nio.file.Files.createDirectory(config.resolve("session.json"));
        java.nio.file.Files.writeString(metadata.resolve("keep"), "keep");
        Path backup = config.resolve(".credentials.enc");
        java.nio.file.Files.writeString(backup, "backup");
        CredentialStore fake = new CredentialStore(config.toFile());
        assertFalse(fake.clear());
        assertFalse(java.nio.file.Files.exists(backup));
        assertTrue(java.nio.file.Files.exists(metadata.resolve("keep")));
    }

    @Test
    public void sessionFileReplacementDoesNotTruncateOnFailure() throws Exception {
        Path destination = java.nio.file.Files.createDirectory(tempDir.resolve("destination"));
        java.nio.file.Files.writeString(destination.resolve("keep.txt"), "keep");
        assertThrows(java.io.IOException.class, () -> CredentialStore.writeAtomically(destination, "replacement"));
        assertEquals("keep", java.nio.file.Files.readString(destination.resolve("keep.txt")));
        try (var files = java.nio.file.Files.list(tempDir)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith(".takeoutfix-")));
        }
    }

    @Test
    public void sessionFileReplacementWritesNewContents() throws Exception {
        Path destination = tempDir.resolve("session.json");
        java.nio.file.Files.writeString(destination, "old");
        CredentialStore.writeAtomically(destination, "new");
        assertEquals("new", java.nio.file.Files.readString(destination));
    }

    @Test
    public void saveReportsMetadataWriteFailure() throws Exception {
        Path config = java.nio.file.Files.createDirectory(tempDir.resolve("write-failure"));
        Path metadata = java.nio.file.Files.createDirectory(config.resolve("session.json"));
        java.nio.file.Files.writeString(metadata.resolve("keep"), "keep");
        CredentialStore fake = new CredentialStore(config.toFile()) {
            @Override boolean saveToKeyring(String account, String serialized) { return true; }
        };
        AuthSession session = new AuthSession("uid", "test@example.invalid", "Test", "", "id", "refresh", 1);
        assertThrows(IllegalStateException.class, () -> fake.saveSession(session));
    }

    @Test
    void emailProviderSurvivesRefreshAndReload() throws Exception {
        var stored = new java.util.concurrent.atomic.AtomicReference<String>();
        CredentialStore store = new CredentialStore(tempDir.toFile()) {
            @Override boolean saveToKeyring(String account, String serialized) { stored.set(serialized); return true; }
            @Override org.json.JSONObject loadFromKeyring(String account) { return new org.json.JSONObject(stored.get()); }
        };
        var session = new AuthSession("uid", "test@example.invalid", "Test", "", "id", "refresh", 1, "password");
        store.saveSession(AuthSession.fromMap(session.toMap()).withNewTokens("new-id", "new-refresh", 2));
        assertEquals("password", store.loadSession().getProvider());
    }

    @Test
    public void plaintextSessionMigratesDuringLoadWhenKeyringAvailable() throws Exception {
        Path config = java.nio.file.Files.createDirectory(tempDir.resolve("legacy-plaintext"));
        Path metadata = config.resolve("session.json");
        java.nio.file.Files.writeString(metadata, """
                {"uid":"uid","email":"fixture@example.invalid","refreshToken":"legacy-refresh","idToken":"legacy-id"}
                """);
        var stored = new java.util.concurrent.atomic.AtomicReference<String>();
        CredentialStore fake = new CredentialStore(config.toFile()) {
            @Override boolean saveToKeyring(String account, String serialized) { stored.set(serialized); return true; }
            @Override org.json.JSONObject loadFromKeyring(String account) { return stored.get() == null ? null : new org.json.JSONObject(stored.get()); }
        };
        assertEquals("legacy-refresh", fake.loadSession().getRefreshToken());
        String migrated = java.nio.file.Files.readString(metadata);
        assertFalse(migrated.contains("legacy-refresh"));
        assertFalse(migrated.contains("legacy-id"));
        assertEquals("unknown", fake.loadSession().getProvider());
        assertEquals("legacy-refresh", fake.loadSession().getRefreshToken());
    }

    @Test
    public void plaintextSessionIsPreservedIfProtectedStorageUnavailable() throws Exception {
        Path config = java.nio.file.Files.createDirectory(tempDir.resolve("legacy-unavailable"));
        Path metadata = config.resolve("session.json");
        String original = "{\"uid\":\"uid\",\"email\":\"fixture@example.invalid\",\"refreshToken\":\"legacy-refresh\"}";
        java.nio.file.Files.writeString(metadata, original);
        CredentialStore fake = new CredentialStore(config.toFile()) {
            @Override boolean saveToKeyring(String account, String serialized) { return false; }
            @Override boolean supportsWindowsBackup() { return false; }
            @Override org.json.JSONObject loadFromKeyring(String account) { return null; }
        };
        assertEquals("legacy-refresh", fake.loadSession().getRefreshToken());
        assertEquals(original, java.nio.file.Files.readString(metadata));
    }

    @Test
    public void plaintextSessionIsPreservedIfMigrationFails() throws Exception {
        Path config = java.nio.file.Files.createDirectory(tempDir.resolve("legacy-error"));
        Path metadata = config.resolve("session.json");
        String original = "{\"uid\":\"uid\",\"email\":\"fixture@example.invalid\",\"refreshToken\":\"legacy-refresh\"}";
        java.nio.file.Files.writeString(metadata, original);
        CredentialStore fake = new CredentialStore(config.toFile()) {
            @Override boolean saveToKeyring(String account, String serialized) { throw new IllegalStateException("fixture"); }
            @Override org.json.JSONObject loadFromKeyring(String account) { return null; }
        };
        assertEquals("legacy-refresh", fake.loadSession().getRefreshToken());
        assertEquals(original, java.nio.file.Files.readString(metadata));
    }

    @Test
    public void protectedSessionDoesNotFallBackToPlaintextMetadata() throws Exception {
        Path config = java.nio.file.Files.createDirectory(tempDir.resolve("protected-metadata"));
        Path metadata = config.resolve("session.json");
        CredentialStore fake = new CredentialStore(config.toFile()) {
            @Override org.json.JSONObject loadFromKeyring(String account) { return null; }
        };
        for (var tier : new CredentialStore.StorageTier[] {
                CredentialStore.StorageTier.OS_KEYRING, CredentialStore.StorageTier.ENCRYPTED_VAULT_FALLBACK }) {
            java.nio.file.Files.writeString(metadata, new org.json.JSONObject()
                    .put("uid", "fixture-uid")
                    .put("email", "fixture@example.invalid")
                    .put("tokenStorage", tier.name())
                    .put("refreshToken", "obsolete-fixture-value")
                    .toString());
            assertFalse(fake.hasStoredCredential(), tier.name());
            assertNull(fake.loadSession(), tier.name());
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void interruptedAccountSwitchRejectsMismatchedWindowsBackup() throws Exception {
        Path config = java.nio.file.Files.createDirectory(tempDir.resolve("interrupted-switch"));
        CredentialStore local = new CredentialStore(config.toFile()) {
            @Override boolean saveToKeyring(String account, String serialized) { return false; }
        };
        Path metadata = config.resolve("session.json");
        local.saveSession(new AuthSession("first", "first@example.invalid", "First", "", "id1", "refresh1", 1));
        String previous = java.nio.file.Files.readString(metadata);
        local.saveSession(new AuthSession("second", "second@example.invalid", "Second", "", "id2", "refresh2", 1));
        String current = java.nio.file.Files.readString(metadata);
        // Simulate interruption between replacing the encrypted backup and replacing session.json.
        java.nio.file.Files.writeString(metadata, previous);
        assertNull(local.loadSession());
        assertFalse(local.hasStoredCredential());
        assertEquals(CredentialStore.StorageTier.NONE, local.getStorageTier("first@example.invalid"));
        assertEquals(CredentialStore.StorageTier.NONE, local.getStorageTier("second@example.invalid"));
        java.nio.file.Files.writeString(metadata, current);
        assertEquals("refresh2", local.loadSession().getRefreshToken());
        assertTrue(local.hasStoredCredential());
        assertEquals(CredentialStore.StorageTier.NONE, local.getStorageTier("first@example.invalid"));
        assertEquals(CredentialStore.StorageTier.ENCRYPTED_VAULT_FALLBACK, local.getStorageTier("second@example.invalid"));
    }

    @Test
    void credentialChecksRejectUnknownStorageAndMismatchedIdentityWithoutRewritingMetadata() throws Exception {
        Path config = java.nio.file.Files.createDirectory(tempDir.resolve("credential-identity"));
        Path metadata = config.resolve("session.json");
        String email = "test@example.invalid";
        CredentialStore local = new CredentialStore(config.toFile()) {
            @Override org.json.JSONObject loadFromKeyring(String account) {
                return new org.json.JSONObject().put("uid", "original").put("email", email).put("refreshToken", "fixture");
            }
        };
        for (String tier : new String[]{"OS_KEYRING", "UNKNOWN"}) {
            var data = new org.json.JSONObject().put("uid", tier.equals("UNKNOWN") ? "original" : "other")
                    .put("email", email).put("tokenStorage", tier).toString();
            java.nio.file.Files.writeString(metadata, data);
            assertNull(local.loadSession());
            assertFalse(local.hasStoredCredential());
            assertEquals(CredentialStore.StorageTier.NONE, local.getStorageTier(email));
            assertEquals(data, java.nio.file.Files.readString(metadata));
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    public void fallbackDoesNotRestoreStaleKeyringToken() throws Exception {
        Path config = java.nio.file.Files.createDirectory(tempDir.resolve("stale-keyring"));
        CredentialStore fake = new CredentialStore(config.toFile()) {
            @Override boolean saveToKeyring(String account, String serialized) { return false; }
            @Override org.json.JSONObject loadFromKeyring(String account) {
                return new org.json.JSONObject().put("refreshToken", "old-refresh").put("idToken", "old-id");
            }
        };
        fake.saveSession(new AuthSession("uid", "test@example.invalid", "Test", "", "new-id", "new-refresh", 1));
        AuthSession restored = fake.loadSession();
        assertNotNull(restored);
        assertEquals("new-refresh", restored.getRefreshToken());
        assertEquals(CredentialStore.StorageTier.ENCRYPTED_VAULT_FALLBACK, fake.getStorageTier("test@example.invalid"));
    }

    @Test
    public void verifiedKeyringWriteRemovesLegacyBackup() throws Exception {
        Path config = java.nio.file.Files.createDirectory(tempDir.resolve("verified"));
        Path backup = config.resolve(".credentials.enc");
        java.nio.file.Files.writeString(backup, "old backup");
        CredentialStore fake = new CredentialStore(config.toFile()) {
            @Override boolean saveToKeyring(String account, String serialized) { return true; }
        };
        fake.saveSession(new AuthSession("uid", "test@example.invalid", "Test", "", "id", "refresh", 1));
        assertFalse(java.nio.file.Files.exists(backup));
        assertFalse(java.nio.file.Files.readString(config.resolve("session.json")).contains("refresh"));
    }

    @Test
    public void unavailableKeyringWithoutDpapiKeepsSignInForThisSessionOnly() throws Exception {
        Path config = java.nio.file.Files.createDirectory(tempDir.resolve("fallback"));
        var vault = config.resolve(".credentials.enc");
        java.nio.file.Files.writeString(vault, "legacy backup");
        CredentialStore fake = new CredentialStore(config.toFile()) {
            @Override boolean saveToKeyring(String account, String serialized) { return false; }
            @Override boolean supportsWindowsBackup() { return false; }
            @Override org.json.JSONObject loadFromKeyring(String account) {
                throw new AssertionError("Session-only metadata must not look up an old keyring record");
            }
        };
        var session = new AuthSession("uid", "test@example.invalid", "Test", "", "fixture-id", "fixture-refresh", 1);
        var manager = new SessionManager(fake, null);
        manager.save(session);
        assertSame(session, manager.getCurrentSession());
        assertFalse(java.nio.file.Files.exists(vault));
        assertFalse(java.nio.file.Files.readString(config.resolve("session.json")).contains("fixture-refresh"));
        assertFalse(fake.hasStoredCredential());
        assertNull(fake.loadSession());
        assertEquals(CredentialStore.StorageTier.NONE, fake.getStorageTier(session.getEmail()));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    public void windowsFallbackMigratesLegacyCredentialsOnSuccessfulSave() throws Exception {
        Path config = java.nio.file.Files.createDirectory(tempDir.resolve("windows-fallback"));
        CredentialStore fake = new CredentialStore(config.toFile()) {
            @Override boolean saveToKeyring(String account, String serialized) { return false; }
        };
        Path metadata = config.resolve("session.json");
        java.nio.file.Files.writeString(metadata, """
                {"uid":"uid","email":"fixture@example.invalid","tokenStorage":"ENCRYPTED_VAULT_FALLBACK"}
                """);
        var legacyKey = CredentialStore.class.getDeclaredMethod("deriveKey");
        legacyKey.setAccessible(true);
        byte[] iv = new byte[12];
        var cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, (java.security.Key) legacyKey.invoke(fake),
                new javax.crypto.spec.GCMParameterSpec(128, iv));
        byte[] payload = cipher.doFinal("""
                {"idToken":"legacy-id","refreshToken":"legacy-refresh"}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var base64 = java.util.Base64.getEncoder();
        Path vault = config.resolve(".credentials.enc");
        java.nio.file.Files.writeString(vault, base64.encodeToString(iv) + ":" + base64.encodeToString(payload));

        AuthSession legacy = fake.loadSession();
        assertNotNull(legacy);
        assertEquals("legacy-refresh", legacy.getRefreshToken());
        assertTrue(java.nio.file.Files.readString(vault).startsWith("dpapi-v1:"));
        fake.saveSession(legacy);

        String encrypted = java.nio.file.Files.readString(vault);
        assertTrue(encrypted.startsWith("dpapi-v1:"));
        assertFalse(java.nio.file.Files.readString(metadata).contains("legacy-refresh"));
        assertEquals("legacy-refresh", fake.loadSession().getRefreshToken());
        java.nio.file.Files.writeString(vault, "dpapi-v1:AAAA");
        assertNull(fake.loadSession());
    }

    @Test
    public void testSaveAndLoadSession() {
        AuthSession original = new AuthSession(
                "uid-test-456",
                "credential-test-" + java.util.UUID.randomUUID() + "@example.invalid",
                "Test User",
                "https://photos.google.com/icon.png",
                "id-token-secure-123",
                "refresh-token-secret-789",
                System.currentTimeMillis() + 3600_000
        );

        store.saveSession(original);

        assertTrue(store.hasStoredCredential());

        AuthSession loaded = store.loadSession();
        assertNotNull(loaded);
        assertEquals(original.getUid(), loaded.getUid());
        assertEquals(original.getEmail(), loaded.getEmail());
        assertEquals(original.getDisplayName(), loaded.getDisplayName());
        // Verify tokens are restored from the credential store.
        assertEquals(original.getIdToken(), loaded.getIdToken());
        assertEquals(original.getRefreshToken(), loaded.getRefreshToken());

        // Clear credentials
        store.clear();
        assertNull(store.loadSession());
        assertFalse(store.hasStoredCredential());
    }

    @Test
    public void testRejectSessionWithoutRefreshToken() throws Exception {
        java.io.File sessionFile = tempDir.resolve("session.json").toFile();

        // Simulate the bug: session.json with only email & displayName, NO tokens
        org.json.JSONObject badSession = new org.json.JSONObject();
        badSession.put("email", "missing-credential-" + java.util.UUID.randomUUID() + "@example.invalid");
        badSession.put("displayName", "Fake User");
        java.nio.file.Files.writeString(sessionFile.toPath(), badSession.toString());

        // Must reject session because no refreshToken exists
        assertFalse(store.hasStoredCredential());
        assertNull(store.loadSession());
    }
}

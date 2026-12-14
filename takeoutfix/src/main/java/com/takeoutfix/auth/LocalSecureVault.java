package com.takeoutfix.auth;

import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Crypt32Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Base64;
import java.util.Optional;
import java.util.Set;

/**
 * Local encrypted and process-locked SQLite vault (~/.takeoutfix/takeoutfix.db).
 * Values are sealed with AES-256-GCM using a Windows DPAPI-protected master key
 * (or an owner-only key file on macOS and Linux).
 */
public final class LocalSecureVault {

    private static final Logger log = LoggerFactory.getLogger(LocalSecureVault.class);
    private static final int GCM_IV_LEN = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final Set<PosixFilePermission> KEY_PERMISSIONS = PosixFilePermissions.fromString("rw-------");

    private static final Path DEFAULT_DIR = Path.of(System.getProperty("user.home"), ".takeoutfix");
    private static final SecureRandom RNG = new SecureRandom();

    private final Path dbPath;
    private final Path keyPath;
    private final Path lockPath;
    private FileChannel lockChannel;
    private FileLock fileLock;
    private SecretKey masterKey;

    private static final class DefaultVault {
        static final LocalSecureVault INSTANCE = new LocalSecureVault(DEFAULT_DIR);
    }

    public static LocalSecureVault getInstance() {
        return DefaultVault.INSTANCE;
    }

    LocalSecureVault(Path baseDir) {
        this.dbPath = baseDir.resolve("takeoutfix.db");
        this.keyPath = baseDir.resolve(".vault.key");
        this.lockPath = baseDir.resolve("takeoutfix.db.lock");
        init();
    }

    private synchronized void init() {
        try {
            Files.createDirectories(dbPath.getParent());
            acquireLock();
            this.masterKey = loadOrCreateMasterKey();
            try (Connection conn = openConnection(); Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("CREATE TABLE IF NOT EXISTS vault_kv (k TEXT PRIMARY KEY, v BLOB NOT NULL, updated_at INTEGER NOT NULL)");
            }
        } catch (Exception e) {
            log.warn("LocalSecureVault initialization warning: {}", e.getClass().getSimpleName());
        }
    }

    private void acquireLock() {
        if (fileLock != null && fileLock.isValid()) return;
        try {
            lockChannel = FileChannel.open(lockPath,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.READ);
            fileLock = lockChannel.tryLock();
        } catch (Exception ignored) {
            // Another instance may hold the advisory lock; SQLite busy_timeout still serializes writes.
        }
    }

    private Connection openConnection() throws Exception {
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout=5000");
            return connection;
        } catch (Exception failure) {
            try { connection.close(); } catch (Exception closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }

    private SecretKey loadOrCreateMasterKey() throws Exception {
        if (Files.exists(keyPath)) {
            if (!Platform.isWindows()) Files.setPosixFilePermissions(keyPath, KEY_PERMISSIONS);
            byte[] stored = Files.readAllBytes(keyPath);
            byte[] raw = Platform.isWindows()
                    ? Crypt32Util.cryptUnprotectData(stored)
                    : Base64.getDecoder().decode(new String(stored, StandardCharsets.UTF_8).trim());
            return new SecretKeySpec(raw, "AES");
        }
        KeyGenerator kg = KeyGenerator.getInstance("AES");
        kg.init(256, RNG);
        SecretKey key = kg.generateKey();
        byte[] raw = key.getEncoded();
        byte[] out = Platform.isWindows()
                ? Crypt32Util.cryptProtectData(raw)
                : Base64.getEncoder().encode(raw);
        Path pending = Platform.isWindows()
                ? Files.createTempFile(keyPath.getParent(), ".vault-", ".key")
                : Files.createTempFile(keyPath.getParent(), ".vault-", ".key",
                    PosixFilePermissions.asFileAttribute(KEY_PERMISSIONS));
        try {
            Files.write(pending, out);
            // Publish the complete key without replacing one created by another process.
            try {
                if (Platform.isWindows()) {
                    Files.move(pending, keyPath);
                } else {
                    Files.createLink(keyPath, pending);
                }
            } catch (FileAlreadyExistsException concurrentCreation) {
                return loadOrCreateMasterKey();
            }
        } finally {
            Files.deleteIfExists(pending);
        }
        return key;
    }

    public synchronized void putString(String key, String value) {
        if (key == null || value == null || masterKey == null) return;
        try {
            byte[] iv = new byte[GCM_IV_LEN];
            RNG.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, masterKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] packed = ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array();

            try (Connection conn = openConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "INSERT INTO vault_kv (k, v, updated_at) VALUES (?, ?, ?) " +
                                 "ON CONFLICT(k) DO UPDATE SET v = excluded.v, updated_at = excluded.updated_at")) {
                ps.setString(1, key);
                ps.setBytes(2, packed);
                ps.setLong(3, System.currentTimeMillis());
                ps.executeUpdate();
            }
        } catch (Exception e) {
            log.warn("LocalSecureVault write failed: {}", e.getClass().getSimpleName());
        }
    }

    public synchronized Optional<String> getString(String key) {
        if (key == null || masterKey == null) return Optional.empty();
        try (Connection conn = openConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT v FROM vault_kv WHERE k = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                byte[] packed = rs.getBytes(1);
                if (packed == null || packed.length <= GCM_IV_LEN) return Optional.empty();
                byte[] iv = new byte[GCM_IV_LEN];
                byte[] encrypted = new byte[packed.length - GCM_IV_LEN];
                System.arraycopy(packed, 0, iv, 0, GCM_IV_LEN);
                System.arraycopy(packed, GCM_IV_LEN, encrypted, 0, encrypted.length);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, masterKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
                byte[] plain = cipher.doFinal(encrypted);
                return Optional.of(new String(plain, StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            log.debug("LocalSecureVault read failed: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    public void putLong(String key, long value) {
        putString(key, Long.toString(value));
    }

    public Optional<Long> getLong(String key) {
        return getString(key).flatMap(s -> {
            try {
                return Optional.of(Long.parseLong(s.trim()));
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
        });
    }

    public boolean isLocked() {
        return fileLock != null && fileLock.isValid();
    }
}

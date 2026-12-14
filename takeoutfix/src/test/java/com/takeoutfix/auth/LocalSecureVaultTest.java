package com.takeoutfix.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.LinkedHashSet;
import java.net.URLClassLoader;
import java.io.File;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.util.HexFormat;
import javax.crypto.SecretKey;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalSecureVaultTest {
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void separateProcessesShareOneNewKey(@TempDir Path directory) throws Exception {
        var classpath = new LinkedHashSet<String>();
        classpath.add(System.getProperty("java.class.path"));
        for (ClassLoader loader = getClass().getClassLoader(); loader != null; loader = loader.getParent()) {
            if (loader instanceof URLClassLoader urls) {
                for (var url : urls.getURLs()) if (url.getProtocol().equals("file")) classpath.add(Path.of(url.toURI()).toString());
            }
        }
        var processes = new ArrayList<Process>();
        try {
            for (int i = 0; i < 4; i++) {
                processes.add(new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                        "-cp", String.join(File.pathSeparator, classpath), VaultProbe.class.getName(),
                        directory.toString(), Integer.toString(i))
                        .redirectError(directory.resolve("probe-" + i + ".log").toFile()).start());
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            for (int i = 0; i < processes.size(); i++) {
                while (!Files.exists(directory.resolve("ready-" + i)) && System.nanoTime() < deadline && processes.get(i).isAlive()) {
                    Thread.sleep(20);
                }
                assertTrue(Files.exists(directory.resolve("ready-" + i)),
                        "Probe did not start: " + Files.readString(directory.resolve("probe-" + i + ".log")));
            }
            Files.createFile(directory.resolve("start"));
            String expected = null;
            for (var process : processes) {
                assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Probe timed out");
                assertEquals(0, process.exitValue());
                String digest = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
                assertTrue(digest.matches("[0-9a-f]{64}"));
                if (expected == null) expected = digest;
                else assertEquals(expected, digest);
            }
        } finally {
            for (var process : processes) if (process.isAlive()) process.destroyForcibly();
        }
    }

    public static class VaultProbe {
        public static void main(String[] args) throws Exception {
            Path directory = Path.of(args[0]);
            Files.createFile(directory.resolve("ready-" + args[1]));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!Files.exists(directory.resolve("start")) && System.nanoTime() < deadline) Thread.sleep(10);
            if (!Files.exists(directory.resolve("start"))) throw new IllegalStateException("Timed out");
            var vault = new LocalSecureVault(directory.resolve("vault"));
            var keyField = LocalSecureVault.class.getDeclaredField("masterKey");
            keyField.setAccessible(true);
            byte[] key = ((SecretKey) keyField.get(vault)).getEncoded();
            System.out.print(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key)));
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void concurrentKeyCreationUsesOneCompleteKey(@TempDir Path directory) throws Exception {
        var vault = new LocalSecureVault(directory);
        var loadKey = LocalSecureVault.class.getDeclaredMethod("loadOrCreateMasterKey");
        loadKey.setAccessible(true);
        var executor = Executors.newFixedThreadPool(8);
        try {
            for (int round = 0; round < 8; round++) {
                Files.deleteIfExists(directory.resolve(".vault.key"));
                var start = new CountDownLatch(1);
                var results = new ArrayList<java.util.concurrent.Future<byte[]>>();
                for (int i = 0; i < 8; i++) {
                    results.add(executor.submit(() -> {
                        start.await();
                        return ((SecretKey) loadKey.invoke(vault)).getEncoded();
                    }));
                }
                start.countDown();
                byte[] expected = results.get(0).get();
                for (var result : results) assertArrayEquals(expected, result.get());
                assertArrayEquals(expected, ((SecretKey) loadKey.invoke(vault)).getEncoded());
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void storesQuotedKeysAsLiteralDistinctRecords(@TempDir Path directory) {
        var vault = new LocalSecureVault(directory);
        vault.putString("Jo's account", "First value");
        vault.putString("Jo’s account", "Second value");
        vault.putString("Jo's account", "Updated value");

        assertEquals(Optional.of("Updated value"), vault.getString("Jo's account"));
        assertEquals(Optional.of("Second value"), vault.getString("Jo’s account"));
        assertEquals(Optional.empty(), vault.getString("Jo"));
    }

    @Test
    void waitsForAnotherDatabaseWriterBeforeSaving(@TempDir Path directory) throws Exception {
        var vault = new LocalSecureVault(directory);
        var started = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("takeoutfix.db"));
             var statement = connection.createStatement()) {
            statement.execute("BEGIN IMMEDIATE");
            var write = executor.submit(() -> {
                started.countDown();
                vault.putString("pending", "saved");
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            Thread.sleep(3500); // Longer than the driver's default three-second wait.
            statement.execute("COMMIT");
            write.get(10, TimeUnit.SECONDS);
            assertEquals(Optional.of("saved"), vault.getString("pending"));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void newAndExistingKeysAreOwnerOnly(@TempDir Path directory) throws Exception {
        LocalSecureVault vault = new LocalSecureVault(directory);
        vault.putString("sample", "saved");
        Path key = directory.resolve(".vault.key");
        var ownerOnly = PosixFilePermissions.fromString("rw-------");
        assertEquals(ownerOnly, Files.getPosixFilePermissions(key));

        Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-r--r--"));
        LocalSecureVault reopened = new LocalSecureVault(directory);
        assertEquals(ownerOnly, Files.getPosixFilePermissions(key));
        assertEquals("saved", reopened.getString("sample").orElseThrow());
    }
}

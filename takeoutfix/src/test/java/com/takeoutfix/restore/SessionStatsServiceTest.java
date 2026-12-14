package com.takeoutfix.restore;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.takeoutfix.shared.history.OperationHistoryService;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SessionStatsServiceTest {

    @TempDir
    Path tempDir;
    private SessionStatsService statsService;

    @BeforeEach
    void setUp() {
        statsService = new SessionStatsService(tempDir.resolve("stats.json").toFile(),
                new OperationHistoryService(tempDir.resolve("history.json").toFile()));
        statsService.reset();
    }

    @AfterEach
    void tearDown() {
        statsService.reset();
    }

    @Test
    void resetWaitsForAnotherProcessHoldingTheTotalsLock() throws Exception {
        Path totals = tempDir.resolve("locked-totals.json");
        var history = new OperationHistoryService(tempDir.resolve("history.json").toFile());
        new SessionStatsService(totals.toFile(), history).record(7, 70);
        String classpath = String.join(java.io.File.pathSeparator,
                Path.of(SessionStatsServiceTest.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
                Path.of(SessionStatsService.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
                Path.of(org.json.JSONObject.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        String javaExe = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process child = null;
        try (var channel = java.nio.channels.FileChannel.open(tempDir.resolve("locked-totals.json.lock"),
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            child = new ProcessBuilder(javaExe, "-cp", classpath, TotalsResetter.class.getName(), totals.toString())
                    .redirectErrorStream(true).start();
            awaitFile(tempDir.resolve("reset-ready"));
            assertFalse(child.waitFor(300, java.util.concurrent.TimeUnit.MILLISECONDS));
            assertEquals(7, new org.json.JSONObject(java.nio.file.Files.readString(totals)).getLong("totalFiles"));
        } finally {
            if (child != null) {
                assertTrue(child.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(0, child.exitValue(), new String(child.getInputStream().readAllBytes()));
            }
        }
        var reloaded = new SessionStatsService(totals.toFile(), history);
        assertEquals(0, reloaded.getTotalFiles());
        assertEquals(0, reloaded.getTotalBytes());
    }

    public static class TotalsResetter {
        public static void main(String[] args) throws Exception {
            Path totals = Path.of(args[0]);
            var history = new OperationHistoryService(totals.getParent().resolve("history.json").toFile());
            var service = new SessionStatsService(totals.toFile(), history);
            java.nio.file.Files.createFile(totals.getParent().resolve("reset-ready"));
            service.reset();
            if (service.hasPendingSave()) throw new IllegalStateException("Reset was not saved");
        }
    }

    @Test
    void separateProcessesRetainBothCompletedRuns() throws Exception {
        Path totals = tempDir.resolve("process-totals.json");
        String classpath = String.join(java.io.File.pathSeparator,
                Path.of(SessionStatsServiceTest.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
                Path.of(SessionStatsService.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
                Path.of(org.json.JSONObject.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        String javaExe = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process first = new ProcessBuilder(javaExe, "-cp", classpath, TotalsWriter.class.getName(), totals.toString(), "0")
                .redirectErrorStream(true).start();
        Process second = new ProcessBuilder(javaExe, "-cp", classpath, TotalsWriter.class.getName(), totals.toString(), "1")
                .redirectErrorStream(true).start();
        try {
            awaitFile(tempDir.resolve("totals-ready-0"));
            awaitFile(tempDir.resolve("totals-ready-1"));
            java.nio.file.Files.createFile(tempDir.resolve("totals-start"));
            assertTrue(first.waitFor(30, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(second.waitFor(30, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, first.exitValue(), new String(first.getInputStream().readAllBytes()));
            assertEquals(0, second.exitValue(), new String(second.getInputStream().readAllBytes()));
            var reloaded = new SessionStatsService(totals.toFile(),
                    new OperationHistoryService(tempDir.resolve("history.json").toFile()));
            assertEquals(40, reloaded.getTotalFiles());
            assertEquals(400, reloaded.getTotalBytes());
        } finally {
            first.destroyForcibly();
            second.destroyForcibly();
        }
    }

    private static void awaitFile(Path path) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
        while (!java.nio.file.Files.exists(path) && System.nanoTime() < deadline) Thread.sleep(20);
        if (!java.nio.file.Files.exists(path)) throw new java.io.IOException("Timed out waiting for fixture");
    }

    public static class TotalsWriter {
        public static void main(String[] args) throws Exception {
            Path totals = Path.of(args[0]);
            var history = new OperationHistoryService(totals.getParent().resolve("history.json").toFile());
            var service = new SessionStatsService(totals.toFile(), history);
            java.nio.file.Files.createFile(totals.getParent().resolve("totals-ready-" + args[1]));
            awaitFile(totals.getParent().resolve("totals-start"));
            for (int i = 0; i < 20; i++) service.record(1, 10);
        }
    }

    @Test
    void resetTotalsStayZeroWhenHistoryExists() {
        var history = new OperationHistoryService(tempDir.resolve("history.json").toFile());
        history.recordOperation("restore", "SUCCESS", java.time.Instant.now(), java.time.Instant.now(), 10, 500, "fixture");
        statsService.reset();
        var reloaded = new SessionStatsService(tempDir.resolve("stats.json").toFile(), history);
        assertEquals(0, reloaded.getTotalFiles());
        assertEquals(0, reloaded.getTotalBytes());
    }

    @Test
    void retriesFirstWriteWithoutCountingItTwice() throws Exception {
        Path parent = tempDir.resolve("blocked-parent");
        java.nio.file.Files.writeString(parent, "not a directory");
        Path totals = parent.resolve("totals.json");
        var history = new OperationHistoryService(tempDir.resolve("history.json").toFile());
        var service = new SessionStatsService(totals.toFile(), history);
        service.record(2, 200);
        java.nio.file.Files.delete(parent);
        service.record(1, 100);
        var reloaded = new SessionStatsService(totals.toFile(), history);
        assertEquals(3, reloaded.getTotalFiles());
        assertEquals(300, reloaded.getTotalBytes());
    }

    @Test
    void separateInstancesRetainBothCompletedRuns() throws Exception {
        Path totals = tempDir.resolve("shared.json");
        var history = new OperationHistoryService(tempDir.resolve("history.json").toFile());
        var first = new SessionStatsService(totals.toFile(), history);
        var second = new SessionStatsService(totals.toFile(), history);
        var workers = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var start = new java.util.concurrent.CountDownLatch(1);
            var a = workers.submit(() -> { start.await(); for (int i = 0; i < 20; i++) first.record(1, 10); return null; });
            var b = workers.submit(() -> { start.await(); for (int i = 0; i < 20; i++) second.record(1, 10); return null; });
            start.countDown();
            a.get();
            b.get();
        } finally {
            workers.shutdownNow();
        }
        var result = new SessionStatsService(totals.toFile(), history);
        assertEquals(40, result.getTotalFiles());
        assertEquals(400, result.getTotalBytes());
    }

    @Test
    void damagedTotalsAreNotOverwrittenByACompletedRun() throws Exception {
        Path totals = tempDir.resolve("damaged.json");
        java.nio.file.Files.writeString(totals, "broken");
        var service = new SessionStatsService(totals.toFile(),
                new OperationHistoryService(tempDir.resolve("history.json").toFile()));
        service.record(2, 200);
        assertEquals("broken", java.nio.file.Files.readString(totals));
        java.nio.file.Files.writeString(totals, "{\"totalFiles\": 4, \"totalBytes\": 400}");
        service.record(1, 100);
        var reloaded = new SessionStatsService(totals.toFile(),
                new OperationHistoryService(tempDir.resolve("history.json").toFile()));
        assertEquals(7, reloaded.getTotalFiles());
        assertEquals(700, reloaded.getTotalBytes());
    }

    @Test
    void persistsWhenTheTotalsDirectoryDoesNotYetExist() {
        Path totals = tempDir.resolve("new-owner").resolve("totals.json");
        var history = new OperationHistoryService(tempDir.resolve("history.json").toFile());
        var first = new SessionStatsService(totals.toFile(), history);
        first.record(7, 1234);

        var reloaded = new SessionStatsService(totals.toFile(), history);
        assertEquals(7, reloaded.getTotalFiles());
        assertEquals(1234, reloaded.getTotalBytes());
    }

    @Test
    @DisplayName("Should record file count and bytes accurately")
    void testRecordStats() {
        statsService.record(50, 1024 * 1024);
        assertEquals(50, statsService.getTotalFiles());
        assertEquals(1024 * 1024, statsService.getTotalBytes());

        statsService.record(25, 2048 * 1024);
        assertEquals(75, statsService.getTotalFiles());
        assertEquals(3072 * 1024, statsService.getTotalBytes());
    }

    @Test
    @DisplayName("Should synchronize to absolute value")
    void testSyncStats() {
        statsService.record(100, 5000);
        statsService.sync(250, 10000);

        assertEquals(250, statsService.getTotalFiles());
        assertEquals(10000, statsService.getTotalBytes());
    }

    @Test
    @DisplayName("Should reset totals to zero")
    void testResetStats() {
        statsService.record(100, 5000);
        statsService.reset();

        assertEquals(0, statsService.getTotalFiles());
        assertEquals(0, statsService.getTotalBytes());
    }
}

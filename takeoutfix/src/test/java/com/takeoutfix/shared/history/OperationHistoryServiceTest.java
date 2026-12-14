package com.takeoutfix.shared.history;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.nio.channels.FileChannel;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Operation History Service Unit Tests")
class OperationHistoryServiceTest {

    @Test
    void concurrentServiceInstancesKeepEveryRun(@TempDir Path tempDir) throws Exception {
        Path history = tempDir.resolve("history.json");
        var workers = Executors.newFixedThreadPool(8);
        try {
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 40; i++) {
                tasks.add(workers.submit(() -> new OperationHistoryService(history.toFile())
                        .recordOperation("Restore", "SUCCESS", null, null, 1, 2, "")));
            }
            for (var task : tasks) task.get(15, TimeUnit.SECONDS);
            assertEquals(40, new OperationHistoryService(history.toFile()).loadRecordsChecked().size());
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void concurrentProcessesKeepEveryRun(@TempDir Path tempDir) throws Exception {
        Path history = tempDir.resolve("history.json");
        String cp = String.join(File.pathSeparator,
                Path.of(OperationHistoryServiceTest.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
                Path.of(OperationHistoryService.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
                Path.of(org.json.JSONArray.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process first = new ProcessBuilder(java, "-cp", cp, HistoryWriter.class.getName(), history.toString(), "0")
                .redirectErrorStream(true).start();
        Process second = new ProcessBuilder(java, "-cp", cp, HistoryWriter.class.getName(), history.toString(), "1")
                .redirectErrorStream(true).start();
        try {
            awaitFile(tempDir.resolve("ready-0"));
            awaitFile(tempDir.resolve("ready-1"));
            Files.createFile(tempDir.resolve("start"));
            assertTrue(first.waitFor(20, TimeUnit.SECONDS));
            assertTrue(second.waitFor(20, TimeUnit.SECONDS));
            assertEquals(0, first.exitValue(), new String(first.getInputStream().readAllBytes()));
            assertEquals(0, second.exitValue(), new String(second.getInputStream().readAllBytes()));
            assertEquals(40, new OperationHistoryService(history.toFile()).loadRecordsChecked().size());
        } finally {
            first.destroyForcibly();
            second.destroyForcibly();
        }
    }

    public static class HistoryWriter {
        public static void main(String[] args) throws Exception {
            Path path = Path.of(args[0]);
            Files.createFile(path.getParent().resolve("ready-" + args[1]));
            awaitFile(path.getParent().resolve("start"));
            var history = new OperationHistoryService(path.toFile());
            for (int i = 0; i < 20; i++) history.recordOperation("Restore", "SUCCESS", null, null, 1, 2, "");
        }
    }

    @Test
    void clearWaitsForAnotherProcessHoldingTheHistoryLock(@TempDir Path tempDir) throws Exception {
        Path history = tempDir.resolve("history.json");
        Files.writeString(history, "[]");
        String cp = String.join(File.pathSeparator,
                Path.of(OperationHistoryServiceTest.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
                Path.of(OperationHistoryService.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
                Path.of(org.json.JSONArray.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process child = null;
        try (var channel = FileChannel.open(tempDir.resolve("history.json.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            child = new ProcessBuilder(java, "-cp", cp, HistoryClearer.class.getName(), history.toString())
                    .redirectErrorStream(true).start();
            awaitFile(tempDir.resolve("clear-ready"));
            assertFalse(child.waitFor(300, TimeUnit.MILLISECONDS));
            assertTrue(Files.exists(history));
        } finally {
            if (child != null) {
                assertTrue(child.waitFor(10, TimeUnit.SECONDS));
                assertEquals(0, child.exitValue(), new String(child.getInputStream().readAllBytes()));
            }
        }
        assertFalse(Files.exists(history));
    }

    public static class HistoryClearer {
        public static void main(String[] args) throws Exception {
            Path path = Path.of(args[0]);
            Files.createFile(path.getParent().resolve("clear-ready"));
            new OperationHistoryService(path.toFile()).clearHistory();
        }
    }

    private static void awaitFile(Path path) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!Files.exists(path) && System.nanoTime() < deadline) Thread.sleep(10);
        if (!Files.exists(path)) throw new AssertionError("Timed out waiting for fixture signal");
    }

    @Test
    void damagedHistoryIsNotOverwrittenByANewRun(@TempDir Path tempDir) throws Exception {
        Path history = tempDir.resolve("history.json");
        for (String damaged : List.of("", "[{\"id\":\"old\"},null]", "not json")) {
            Files.writeString(history, damaged);
            OperationHistoryService service = new OperationHistoryService(history.toFile());
            assertThrows(IllegalStateException.class,
                    () -> service.recordOperation("Restore", "SUCCESS", null, null, 1, 2, ""));
            assertEquals(damaged, Files.readString(history));
        }
    }

    @Test
    void missingByteCountsAreNotEstimatedOrWrittenDuringReads(@TempDir Path tempDir) throws Exception {
        Path history = tempDir.resolve("history.json");
        String contents = "[{\"itemsProcessed\":4,\"bytesProcessed\":0}]";
        Files.writeString(history, contents);
        OperationHistoryService service = new OperationHistoryService(history.toFile());
        assertEquals(0, service.loadRecords().get(0).bytesProcessed());
        assertEquals("", service.loadRecords().get(0).restoreLogPath());
        assertEquals(contents, Files.readString(history));
        service.recordOperation("Restore", "SUCCESS", null, null, 3, 0, "");
        assertEquals(0, service.loadRecords().get(0).bytesProcessed());
    }

    @Test
    void testRecordAndRetrieveOperation(@TempDir Path tempDir) {
        File testHistoryFile = tempDir.resolve("operations_history.json").toFile();
        OperationHistoryService service = new OperationHistoryService(testHistoryFile);
        Instant now = Instant.now();

        service.recordOperation(
                "Fix Google Photos",
                "SUCCESS",
                now.minusSeconds(10),
                now,
                142,
                1024 * 1024 * 50,
                "Restored 142 items from Takeout archive with zero errors.",
                tempDir.resolve("restoration_log-9c6e3371-3fa1-44f0-b145-68e5149766cb.log").toString()
        );

        List<OperationHistoryService.OperationRecord> records = service.loadRecords();
        assertFalse(records.isEmpty());

        OperationHistoryService.OperationRecord latest = records.get(0);
        assertEquals("Fix Google Photos", latest.operationType());
        assertEquals("SUCCESS", latest.status());
        assertEquals(142, latest.itemsProcessed());
        assertEquals(1024 * 1024 * 50, latest.bytesProcessed());
        assertEquals(tempDir.resolve("restoration_log-9c6e3371-3fa1-44f0-b145-68e5149766cb.log").toString(),
                latest.restoreLogPath());
    }
}

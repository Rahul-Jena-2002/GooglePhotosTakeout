package com.takeoutfix.shared.history;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Durable Operation History Event Store.
 * Records task lifecycles, affected file counts, timestamps, and outcomes
 * into ~/.takeoutfix/logs/operations_history.json so user activity survives restarts.
 */
public class OperationHistoryService {

    private static final File DEFAULT_LOGS_DIR = new File(
            System.getProperty("user.home"), ".takeoutfix" + File.separator + "logs");
    private static final File DEFAULT_HISTORY_FILE = new File(DEFAULT_LOGS_DIR, "operations_history.json");

    private final File historyFile;
    private static final Object HISTORY_WRITE_LOCK = new Object();

    public record OperationRecord(
            String id,
            String operationType,
            String status,
            Instant startedAt,
            Instant completedAt,
            long itemsProcessed,
            long bytesProcessed,
            String summary,
            String restoreLogPath
    ) {
        public OperationRecord(String id, String operationType, String status, Instant startedAt,
                               Instant completedAt, long itemsProcessed, long bytesProcessed, String summary) {
            this(id, operationType, status, startedAt, completedAt, itemsProcessed, bytesProcessed, summary, "");
        }
    }

    public OperationHistoryService() {
        this(DEFAULT_HISTORY_FILE);
    }

    public OperationHistoryService(File historyFile) {
        this.historyFile = historyFile != null ? historyFile : DEFAULT_HISTORY_FILE;
        ensureLogDir();
    }

    private void ensureLogDir() {
        File parent = historyFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
    }

    /**
     * Records a completed or cancelled operation to the persistent history log.
     */
    public synchronized void recordOperation(String operationType,
                                            String status,
                                            Instant startedAt,
                                            Instant completedAt,
                                            long itemsProcessed,
                                            long bytesProcessed,
                                            String summary) {
        recordOperation(operationType, status, startedAt, completedAt, itemsProcessed, bytesProcessed, summary, "");
    }

    public synchronized void recordOperation(String operationType, String status, Instant startedAt,
                                             Instant completedAt, long itemsProcessed, long bytesProcessed,
                                             String summary, String restoreLogPath) {
        ensureLogDir();
        synchronized (HISTORY_WRITE_LOCK) {
            var lockPath = historyFile.toPath().toAbsolutePath().resolveSibling(historyFile.getName() + ".lock");
            try (var channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var lock = channel.lock()) {
                recordLocked(operationType, status, startedAt, completedAt, itemsProcessed, bytesProcessed, summary, restoreLogPath);
            } catch (IOException error) {
                throw new UncheckedIOException("Could not coordinate run history.", error);
            }
        }
    }

    private void recordLocked(String operationType, String status, Instant startedAt, Instant completedAt,
                              long itemsProcessed, long bytesProcessed, String summary, String restoreLogPath) {
        List<OperationRecord> records;
        try {
            records = readRecords();
        } catch (IOException | RuntimeException error) {
            throw new IllegalStateException("Could not read existing run history; it was left unchanged.", error);
        }

        OperationRecord newRecord = new OperationRecord(
                UUID.randomUUID().toString(),
                operationType,
                status,
                startedAt != null ? startedAt : Instant.now(),
                completedAt != null ? completedAt : Instant.now(),
                itemsProcessed,
                bytesProcessed,
                summary != null ? summary : "",
                restoreLogPath
        );

        // Prepend new record (most recent first), retain up to 500 records
        records.add(0, newRecord);
        if (records.size() > 500) {
            records = records.subList(0, 500);
        }

        saveRecords(records);
    }

    /**
     * Loads all historical operation records.
     */
    public synchronized List<OperationRecord> loadRecords() {
        try {
            return readRecords();
        } catch (IOException | RuntimeException error) {
            return List.of();
        }
    }

    /** Loads history without hiding read or format errors from the caller. */
    public synchronized List<OperationRecord> loadRecordsChecked() throws IOException {
        try {
            return readRecords();
        } catch (RuntimeException error) {
            throw new IOException("Could not read run history.", error);
        }
    }

    private List<OperationRecord> readRecords() throws IOException {
        List<OperationRecord> list = new ArrayList<>();
        String content;
        try {
            content = Files.readString(historyFile.toPath(), StandardCharsets.UTF_8);
        } catch (NoSuchFileException missing) {
            return list;
        }
        if (content.isBlank()) throw new IOException("Run history is empty.");

        JSONArray arr = new JSONArray(content);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.getJSONObject(i);
            long items = obj.optLong("itemsProcessed", 0);
            long bytes = obj.optLong("bytesProcessed", 0);
            list.add(new OperationRecord(
                    obj.optString("id", UUID.randomUUID().toString()),
                    obj.optString("operationType", "Unknown"),
                    obj.optString("status", "COMPLETED"),
                    Instant.ofEpochMilli(obj.optLong("startedAt", System.currentTimeMillis())),
                    Instant.ofEpochMilli(obj.optLong("completedAt", System.currentTimeMillis())),
                    items,
                    bytes,
                    obj.optString("summary", ""),
                    obj.optString("restoreLogPath", "")
            ));
        }
        return list;
    }

    /**
     * Clears all historical records from persistent storage.
     */
    public synchronized void clearHistory() throws IOException {
        synchronized (HISTORY_WRITE_LOCK) {
            ensureLogDir();
            var lockPath = historyFile.toPath().toAbsolutePath().resolveSibling(historyFile.getName() + ".lock");
            try (var channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var lock = channel.lock()) {
                clearHistoryLocked();
            }
        }
    }

    private void clearHistoryLocked() throws IOException {
        var path = historyFile.toPath();
        try {
            var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()) throw new IOException("History path is not a regular file.");
        } catch (NoSuchFileException missing) {
            return;
        }
        Files.deleteIfExists(path);
    }

    private void saveRecords(List<OperationRecord> records) {
        try {
            JSONArray arr = new JSONArray();
            for (OperationRecord r : records) {
                JSONObject obj = new JSONObject();
                obj.put("id", r.id());
                obj.put("operationType", r.operationType());
                obj.put("status", r.status());
                obj.put("startedAt", r.startedAt().toEpochMilli());
                obj.put("completedAt", r.completedAt().toEpochMilli());
                obj.put("itemsProcessed", r.itemsProcessed());
                obj.put("bytesProcessed", r.bytesProcessed());
                obj.put("summary", r.summary());
                if (r.restoreLogPath() != null && !r.restoreLogPath().isBlank()) {
                    obj.put("restoreLogPath", r.restoreLogPath());
                }
                arr.put(obj);
            }
            writeHistoryFile(historyFile.toPath().toAbsolutePath(), arr);
        } catch (IOException error) {
            throw new UncheckedIOException("Could not save run history.", error);
        }
    }

    static void writeHistoryFile(java.nio.file.Path target, JSONArray arr) throws IOException {
        java.nio.file.Path temporary = null;
        try {
            temporary = Files.createTempFile(target.getParent(), ".history-", ".tmp");
            Files.writeString(temporary, arr.toString(2), StandardCharsets.UTF_8);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException error) {
                    System.err.println("Could not remove temporary run-history file.");
                }
            }
        }
    }

    public File getHistoryFile() {
        return historyFile;
    }

    /** Formats elapsed duration, returning "Unknown" when start/end timestamps are missing or unrecorded. */
    public static String formatDuration(Instant startedAt, Instant completedAt) {
        if (startedAt == null || completedAt == null) return "Unknown";
        long millis = java.time.Duration.between(startedAt, completedAt).toMillis();
        if (millis <= 0 || startedAt.toEpochMilli() <= 0) return "Unknown";
        long totalSec = millis / 1000;
        if (totalSec < 1) return "< 1s";
        long hours = totalSec / 3600;
        long mins = (totalSec % 3600) / 60;
        long secs = totalSec % 60;
        if (hours > 0) return String.format("%dh %dm %ds", hours, mins, secs);
        if (mins > 0) return String.format("%dm %ds", mins, secs);
        return secs + "s";
    }
}

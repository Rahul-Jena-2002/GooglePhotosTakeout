package com.takeoutfix.restore;

import com.takeoutfix.shared.history.OperationHistoryService;
import org.json.JSONObject;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Tracks cumulative restoration stats (total files and bytes processed)
 * across all sessions. Stats are persisted to a JSON file in the user's
 * home directory so they survive application restarts.
 */
@Service
public class SessionStatsService {
    private static final Object TOTALS_WRITE_LOCK = new Object();

    private static final File DEFAULT_STATS_FILE = new File(
            System.getProperty("user.home"), ".takeoutfix_stats.json");
    private final File statsFile;
    private final OperationHistoryService historyService;

    private final AtomicLong totalFiles = new AtomicLong(0);
    private final AtomicLong totalBytes = new AtomicLong(0);
    private long pendingFiles;
    private long pendingBytes;
    private boolean pendingSave;

    public SessionStatsService() {
        this(DEFAULT_STATS_FILE, null);
    }

    public SessionStatsService(File statsFile, OperationHistoryService historyService) {
        this.statsFile = statsFile;
        this.historyService = historyService;
        load();
    }

    public static SessionStatsService forActivityDirectory(Path directory) {
        var history = new OperationHistoryService(directory.resolve("operations_history.json").toFile());
        return new SessionStatsService(directory.resolve("totals.json").toFile(), history);
    }

    /** Adds a completed session's counts to the running totals and persists. */
    public synchronized void record(long files, long bytes) {
        synchronized (TOTALS_WRITE_LOCK) {
            try {
                Path target = statsFile.toPath().toAbsolutePath();
                Files.createDirectories(target.getParent());
                try (var channel = FileChannel.open(target.resolveSibling(target.getFileName() + ".lock"),
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE); var lock = channel.lock()) {
                    long previousFiles = totalFiles.get() - pendingFiles;
                    long previousBytes = totalBytes.get() - pendingBytes;
                    if (Files.exists(target)) {
                        JSONObject existing = new JSONObject(Files.readString(target));
                        previousFiles = existing.getLong("totalFiles");
                        previousBytes = existing.getLong("totalBytes");
                        if (previousFiles < 0 || previousBytes < 0) throw new IOException("Invalid totals");
                    }
                    long nextFiles = Math.addExact(previousFiles, Math.addExact(pendingFiles, files));
                    long nextBytes = Math.addExact(previousBytes, Math.addExact(pendingBytes, bytes));
                    writeTotals(target, nextFiles, nextBytes);
                    pendingFiles = 0;
                    pendingBytes = 0;
                    pendingSave = false;
                    totalFiles.set(nextFiles);
                    totalBytes.set(nextBytes);
                }
            } catch (IOException | RuntimeException error) {
                System.err.println("Could not save activity totals; existing totals were preserved.");
                pendingFiles += files;
                pendingBytes += bytes;
                pendingSave = true;
                totalFiles.addAndGet(files);
                totalBytes.addAndGet(bytes);
            }
        }
    }

    /** Synchronizes running totals to an absolute value and persists. */
    public synchronized void sync(long files, long bytes) {
        pendingFiles = 0;
        pendingBytes = 0;
        totalFiles.set(files);
        totalBytes.set(bytes);
        pendingSave = !save();
    }

    public long getTotalFiles() { return totalFiles.get(); }
    public long getTotalBytes() { return totalBytes.get(); }
    public synchronized boolean hasPendingSave() { return pendingSave; }

    /** Resets all totals (used by the dev purge utility). */
    public synchronized void reset() {
        pendingFiles = 0;
        pendingBytes = 0;
        totalFiles.set(0);
        totalBytes.set(0);
        pendingSave = !save();
    }

    // ── persistence ─────────────────────────────────────────────────────────────

    private void load() {
        if (statsFile.exists()) {
            try {
                String content = Files.readString(statsFile.toPath());
                if (content != null && !content.isBlank()) {
                    JSONObject json = new JSONObject(content);
                    long files = json.getLong("totalFiles");
                    long bytes = json.getLong("totalBytes");
                    if (files < 0 || bytes < 0) throw new IOException("Invalid totals");
                    totalFiles.set(files);
                    totalBytes.set(bytes);
                    return;
                }
            } catch (Exception ignored) {
                // Corrupt or unreadable — start fresh
            }
        }

        // Fall back to history only when no valid totals file is available.
        try {
            OperationHistoryService history = historyService != null ? historyService : new OperationHistoryService();
            List<OperationHistoryService.OperationRecord> records = history.loadRecords();
            long filesSum = 0;
            long bytesSum = 0;
            for (var r : records) {
                filesSum += r.itemsProcessed();
                bytesSum += r.bytesProcessed();
            }
            if (filesSum > 0 || bytesSum > 0) {
                totalFiles.set(filesSum);
                totalBytes.set(bytesSum);
            }
        } catch (Exception ignored) {}
    }

    private boolean save() {
        synchronized (TOTALS_WRITE_LOCK) {
            try {
                Path target = statsFile.toPath().toAbsolutePath();
                Files.createDirectories(target.getParent());
                try (var channel = FileChannel.open(target.resolveSibling(target.getFileName() + ".lock"),
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE); var lock = channel.lock()) {
                    writeTotals(target, totalFiles.get(), totalBytes.get());
                }
                return true;
            } catch (IOException | RuntimeException error) {
                System.err.println("Could not save activity totals.");
                return false;
            }
        }
    }

    private void writeTotals(Path target, long files, long bytes) throws IOException {
        JSONObject json = new JSONObject();
        json.put("totalFiles", files);
        json.put("totalBytes", bytes);
        Path temporary = Files.createTempFile(target.getParent(), ".totals-", ".tmp");
        try {
            Files.writeString(temporary, json.toString(2));
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}

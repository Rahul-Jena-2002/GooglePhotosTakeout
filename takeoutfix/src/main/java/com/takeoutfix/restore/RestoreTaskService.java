package com.takeoutfix.restore;

import com.takeoutfix.auth.UserSyncBridgeService;
import com.takeoutfix.restore.infrastructure.ExtractionService;
import com.takeoutfix.shared.history.OperationHistoryService;

import java.io.File;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

public final class RestoreTaskService {
    private final ExtractionService extractionService;
    private final UserSyncBridgeService userSyncBridgeService;

    public RestoreTaskService(ExtractionService extractionService, UserSyncBridgeService userSyncBridgeService) {
        this.extractionService = extractionService;
        this.userSyncBridgeService = userSyncBridgeService;
    }

    public TakeoutRestoreTask createRestoreTask(File source, File output, boolean shutdownRequested,
                                               boolean zipOutput, boolean estimateDates, boolean organizeMonth) {
        PowerManager.PostAction postAction = shutdownRequested
                ? PowerManager.PostAction.KEEP_AWAKE_THEN_SHUTDOWN
                : PowerManager.PostAction.KEEP_AWAKE_ONLY;

        return new TakeoutRestoreTask(
                extractionService,
                source.getAbsolutePath(),
                output.getAbsolutePath(),
                postAction,
                Optional.empty(),
                false,
                zipOutput,
                -1,
                0,
                estimateDates,
                organizeMonth
        );
    }

    public CompletableFuture<Void> recordCompletion(int restored, long bytes, boolean needsReview, TakeoutRestoreTask task) {
        var report = task.getReportPath();
        var completedAt = Instant.now();
        long startMs = task.getStartTimeMs();
        long taskDurationMs = task.getDurationMs();
        var startedAt = startMs > 0
                ? Instant.ofEpochMilli(startMs)
                : (taskDurationMs > 0 ? completedAt.minusMillis(taskDurationMs) : completedAt);
        return CompletableFuture.runAsync(() -> {
            try {
                SessionStatsService.forActivityDirectory(task.getActivityDirectory()).record(restored, bytes);
                new OperationHistoryService(task.getActivityDirectory().resolve("operations_history.json").toFile()).recordOperation(
                        "Fix Google Photos", needsReview ? "NEEDS_REVIEW" : "SUCCESS", startedAt,
                        completedAt, restored, bytes,
                        needsReview ? "Restoration finished; some files need review." : "Google Photos Takeout restoration completed.",
                        report == null ? "" : report.toString()
                );
                if (userSyncBridgeService != null) {
                    long durationMs = Math.max(0L, completedAt.toEpochMilli() - startedAt.toEpochMilli());
                    userSyncBridgeService.pushRecoveryToCloud(task.getActivityDirectory(), restored, restored, 0,
                            needsReview ? 1 : 0, bytes, durationMs);
                }
            } catch (Exception error) {
                System.err.println("Could not save restoration history: " + error.getClass().getSimpleName());
            }
        });
    }
}

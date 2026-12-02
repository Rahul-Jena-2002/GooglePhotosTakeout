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
    private final SessionStatsService statsService;
    private final UserSyncBridgeService userSyncBridgeService;

    public RestoreTaskService(ExtractionService extractionService, SessionStatsService statsService) {
        this(extractionService, statsService, null);
    }

    public RestoreTaskService(ExtractionService extractionService, SessionStatsService statsService, UserSyncBridgeService userSyncBridgeService) {
        this.extractionService = extractionService;
        this.statsService = statsService;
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

    public void recordCompletion(int restored, long bytes, boolean needsReview, TakeoutRestoreTask task) {
        var report = task.getReportPath();
        var completedAt = Instant.now();
        long startMs = task.getStartTimeMs();
        long taskDurationMs = task.getDurationMs();
        var startedAt = startMs > 0
                ? Instant.ofEpochMilli(startMs)
                : (taskDurationMs > 0 ? completedAt.minusMillis(taskDurationMs) : completedAt);
        CompletableFuture.runAsync(() -> {
            try {
                if (statsService != null) statsService.record(restored, bytes);
                new OperationHistoryService().recordOperation(
                        "Fix Google Photos", needsReview ? "NEEDS_REVIEW" : "SUCCESS", startedAt,
                        completedAt, restored, bytes,
                        needsReview ? "Restoration finished; some files need review." : "Google Photos Takeout restoration completed.",
                        report == null ? "" : report.toString()
                );
                if (userSyncBridgeService != null && userSyncBridgeService.isSignedIn()) {
                    long durationMs = Math.max(0L, completedAt.toEpochMilli() - startedAt.toEpochMilli());
                    userSyncBridgeService.pushRecoveryToCloud(restored, restored, 0, needsReview ? 1 : 0, bytes, durationMs);
                }
            } catch (Exception error) {
                System.err.println("Could not save restoration history: " + error.getClass().getSimpleName());
            }
        });
    }
}

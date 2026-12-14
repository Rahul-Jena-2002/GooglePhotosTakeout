package com.takeoutfix.restore.infrastructure;

import com.takeoutfix.restore.PowerManager;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.assertThrows;

class ExtractionStartupTest {
    @Test
    void failedSubmissionDoesNotLeaveExtractorRunning() throws Exception {
        var service = new ExtractionService(null, null, null, null, null, null);
        var field = ExtractionService.class.getDeclaredField("masterExecutor");
        field.setAccessible(true);
        ((ExecutorService) field.get(service)).shutdown();

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThrows(RejectedExecutionException.class, () -> service.startExtraction(
                    "source", "output", PowerManager.PostAction.KEEP_AWAKE_ONLY,
                    Optional.empty(), false, false, -1, 0, false, false));
        }
    }
}

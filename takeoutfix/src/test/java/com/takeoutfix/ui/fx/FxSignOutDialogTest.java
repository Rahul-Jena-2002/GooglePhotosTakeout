package com.takeoutfix.ui.fx;

import javafx.application.Platform;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class FxSignOutDialogTest {
    @Test
    void cleanupRunsOffTheUiThreadAndRefreshesAfterClosing() throws InterruptedException {
        var ready = new CountDownLatch(1);
        try {
            Platform.startup(() -> {
                Platform.setImplicitExit(false);
                ready.countDown();
            });
        } catch (IllegalStateException alreadyRunning) {
            Platform.runLater(ready::countDown);
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));

        var workerStarted = new CountDownLatch(1);
        var releaseWorker = new CountDownLatch(1);
        var uiChecked = new CountDownLatch(1);
        var completed = new CountDownLatch(1);
        var ranInBackground = new AtomicBoolean();
        var result = new AtomicReference<Throwable>();
        Platform.runLater(() -> FxSignOutDialog.show(null, () -> {
            ranInBackground.set(!Platform.isFxApplicationThread());
            workerStarted.countDown();
            try {
                releaseWorker.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return true;
        }, () -> {
            try {
                assertTrue(Platform.isFxApplicationThread());
                assertNull(signOutStage());
            } catch (Throwable error) {
                result.compareAndSet(null, error);
            } finally {
                completed.countDown();
            }
        }));
        try {
            assertTrue(workerStarted.await(5, TimeUnit.SECONDS));
            Platform.runLater(() -> {
                try {
                    var dialog = signOutStage();
                    assertNotNull(dialog);
                    assertEquals(Modality.APPLICATION_MODAL, dialog.getModality());
                } catch (Throwable error) {
                    result.compareAndSet(null, error);
                } finally {
                    uiChecked.countDown();
                }
            });
            assertTrue(uiChecked.await(5, TimeUnit.SECONDS));
            assertTrue(ranInBackground.get());
        } finally {
            releaseWorker.countDown();
        }
        assertTrue(completed.await(5, TimeUnit.SECONDS));
        if (result.get() != null) fail(result.get());
    }

    private static Stage signOutStage() {
        return Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                .filter(stage -> stage.isShowing() && "Signing out".equals(stage.getTitle()))
                .findFirst().orElse(null);
    }
}

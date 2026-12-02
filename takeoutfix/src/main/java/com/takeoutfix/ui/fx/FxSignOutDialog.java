package com.takeoutfix.ui.fx;

import com.takeoutfix.task.TaskManager;
import javafx.concurrent.Task;
import javafx.event.Event;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.layout.HBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;

import java.util.function.BooleanSupplier;

final class FxSignOutDialog {
    private FxSignOutDialog() {}

    static void show(Window owner, BooleanSupplier signOut, Runnable refresh) {
        if (TaskManager.getInstance().getActiveTaskCount() > 0) {
            alert(owner, Alert.AlertType.INFORMATION, "Finish or cancel background work before signing out.");
            return;
        }

        var progress = new ProgressIndicator();
        progress.setPrefSize(24, 24);
        var content = new HBox(12, progress, new Label("Removing saved sign-in information…"));
        content.setAlignment(Pos.CENTER_LEFT);
        content.setPadding(new Insets(20));
        var scene = new Scene(content);
        if (owner != null && owner.getScene() != null) {
            scene.getStylesheets().setAll(owner.getScene().getStylesheets());
        }

        var dialog = new Stage(StageStyle.UTILITY);
        dialog.initOwner(owner);
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.setTitle("Signing out");
        dialog.setResizable(false);
        dialog.setScene(scene);
        dialog.setOnCloseRequest(Event::consume);

        Task<Boolean> cleanup = new Task<>() {
            @Override protected Boolean call() {
                return signOut.getAsBoolean();
            }
        };
        cleanup.setOnSucceeded(event -> {
            dialog.hide();
            refresh.run();
            if (!cleanup.getValue()) {
                alert(owner, Alert.AlertType.WARNING,
                        "Signed out, but some account information could not be removed from this device. "
                                + "Check your system credential store and local TakeoutFix account files.");
            }
        });
        cleanup.setOnFailed(event -> {
            dialog.hide();
            refresh.run();
            alert(owner, Alert.AlertType.WARNING, "Sign-out could not be completed. Check your account status and try again.");
        });
        dialog.show();
        Thread worker = new Thread(cleanup, "TakeoutFix-SignOut");
        worker.setDaemon(true);
        worker.start();
    }

    private static void alert(Window owner, Alert.AlertType type, String message) {
        var alert = new Alert(type, message);
        alert.initOwner(owner);
        alert.showAndWait();
    }
}

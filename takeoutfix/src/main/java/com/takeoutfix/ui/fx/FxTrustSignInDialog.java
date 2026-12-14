package com.takeoutfix.ui.fx;

import com.takeoutfix.auth.UserSyncBridgeService;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

import java.util.prefs.Preferences;

/**
 * Offers optional sign-in before a restore.
 */
public class FxTrustSignInDialog extends Stage {

    private final UserSyncBridgeService userService;
    private final Runnable onProceed;

    public FxTrustSignInDialog(Stage owner, UserSyncBridgeService userService, Runnable onProceed) {
        this.userService = userService;
        this.onProceed = onProceed;

        initOwner(owner);
        initModality(Modality.APPLICATION_MODAL);
        initStyle(StageStyle.DECORATED);
        setTitle("Before you restore");
        setResizable(false);

        VBox root = new VBox(16);
        root.setAlignment(Pos.TOP_LEFT);
        root.setPadding(new Insets(24));
        root.setPrefWidth(440);
        root.getStyleClass().add("sign-in-modal");

        Label title = new Label("Ready to restore your photos?");
        title.getStyleClass().add("page-title");
        title.setWrapText(true);

        Label subtitle = new Label("Restore for free as a guest, or sign in with Google to use your account.");
        subtitle.setWrapText(true);
        subtitle.getStyleClass().add("text-muted");
        root.getChildren().addAll(title, subtitle);
        Label backup = new Label("Your photos stay on this computer. Save restored copies to a separate folder and keep your original export.");
        backup.setWrapText(true);
        backup.getStyleClass().add("text-muted");
        root.getChildren().add(backup);

        // 3. Actions
        VBox actionsBox = new VBox(8);
        actionsBox.setAlignment(Pos.CENTER);
        actionsBox.setMaxWidth(Double.MAX_VALUE);

        // Continue as Guest (Default / Quick proceed)
        Button btnGuest = new Button("Continue as guest");
        btnGuest.setMaxWidth(Double.MAX_VALUE);
        btnGuest.setPrefHeight(38);
        btnGuest.getStyleClass().add("btn-primary");
        btnGuest.setOnAction(e -> {
            close();
            if (onProceed != null) onProceed.run();
        });

        // Sign In with Google
        Button btnGoogle = new Button("Sign in with Google");
        btnGoogle.setMaxWidth(Double.MAX_VALUE);
        btnGoogle.setPrefHeight(36);
        btnGoogle.getStyleClass().add("btn-secondary");
        btnGoogle.setGraphic(UiIcons.createGoogleIcon(16));
        btnGoogle.setGraphicTextGap(8);
        btnGoogle.setOnAction(e -> {
            close();
            FxSignInDialog signInDialog = new FxSignInDialog(owner, userService, success -> {
                if (onProceed != null) onProceed.run();
            });
            signInDialog.showAndWait();
        });

        actionsBox.getChildren().add(btnGuest);
        actionsBox.getChildren().add(btnGoogle);
        root.getChildren().add(actionsBox);

        // 4. "Don't show again" Checkbox
        CheckBox dontShowAgainCheck = new CheckBox("Skip this reminder next time");
        dontShowAgainCheck.selectedProperty().addListener((obs, oldVal, newVal) -> {
            Preferences prefs = Preferences.userNodeForPackage(TakeoutRestoreView.class);
            prefs.putBoolean("suppress_trust_popup", newVal);
        });
        root.getChildren().add(dontShowAgainCheck);

        Scene scene = new Scene(root);
        if (owner != null && owner.getScene() != null) {
            scene.getStylesheets().addAll(owner.getScene().getStylesheets());
        } else {
            var css = getClass().getResource("/css/takeoutfix-dark.css");
            if (css != null) scene.getStylesheets().add(css.toExternalForm());
        }

        setScene(scene);
    }

}

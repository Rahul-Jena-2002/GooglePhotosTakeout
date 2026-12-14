package com.takeoutfix.ui.fx;

import com.takeoutfix.auth.AuthSession;
import com.takeoutfix.auth.CredentialStore;
import com.takeoutfix.auth.UserSyncBridgeService;
import com.takeoutfix.network.DirectAuthHttpsService;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Native Pure JavaFX Sign-In Dialog for TakeoutFix Desktop.
 * Supports browser-based Google sign-in for TakeoutFix Desktop.
 */
public class FxSignInDialog extends Stage {

    private final UserSyncBridgeService userService;
    private final Consumer<Boolean> onAuthComplete;
    private final CredentialStore credentialStore = new CredentialStore();
    private CompletableFuture<AuthSession> browserSignIn;

    // Inputs
    private final Button btnGoogleSignIn = new Button("Continue with Google");

    // Status feedback
    private final Label statusLabel = new Label();
    private final ProgressIndicator progressSpinner = new ProgressIndicator();

    public FxSignInDialog(Stage owner, UserSyncBridgeService userService, Consumer<Boolean> onAuthComplete) {
        this.userService = userService;
        this.onAuthComplete = onAuthComplete;

        initOwner(owner);
        initModality(Modality.APPLICATION_MODAL);
        initStyle(StageStyle.DECORATED);
        setTitle("Sign in to TakeoutFix");
        setResizable(false);
        applyWindowIcons();
        setOnHidden(event -> {
            if (browserSignIn != null) browserSignIn.cancel(false);
        });

        VBox root = new VBox(0);
        root.setAlignment(Pos.TOP_CENTER);
        root.setPadding(new Insets(24, 34, 20, 34));
        root.getStyleClass().add("sign-in-modal");
        root.setPrefWidth(390);

        // 1. Brand Logo Header
        VBox brandBox = new VBox(4);
        brandBox.setAlignment(Pos.CENTER);

        ImageView logoView = null;
        try {
            var stream = getClass().getResourceAsStream("/icons/icon.png");
            if (stream != null) {
                logoView = new ImageView(new Image(stream, 48, 48, true, true));
            }
        } catch (Exception ignored) {}

        if (logoView != null) {
            brandBox.getChildren().add(logoView);
        } else {
            brandBox.getChildren().add(UiIcons.createSvgIcon(UiIcons.RESTORE, 36, "#8b5cf6"));
        }

        Label titleLabel = new Label("TakeoutFix");
        titleLabel.setStyle("-fx-font-size: 20px; -fx-font-weight: 800; -fx-padding: 4 0 0 0;");

        brandBox.getChildren().add(titleLabel);
        root.getChildren().add(brandBox);

        // Spacer
        root.getChildren().add(createSpacer(18));

        // 6. Continue with Google Button
        btnGoogleSignIn.setMaxWidth(Double.MAX_VALUE);
        btnGoogleSignIn.setPrefHeight(38);
        btnGoogleSignIn.getStyleClass().add("btn-secondary");
        btnGoogleSignIn.setStyle("-fx-font-size: 13px; -fx-font-weight: 700; -fx-background-radius: 6;");
        btnGoogleSignIn.setGraphic(UiIcons.createGoogleIcon(18));
        btnGoogleSignIn.setGraphicTextGap(10);
        btnGoogleSignIn.setOnAction(e -> handleBrowserSignIn());
        root.getChildren().add(btnGoogleSignIn);

        // Continue as Guest Option
        Button btnContinueGuest = new Button("Continue as guest");
        btnContinueGuest.setMaxWidth(Double.MAX_VALUE);
        btnContinueGuest.setPrefHeight(32);
        btnContinueGuest.getStyleClass().add("btn-ghost");
        btnContinueGuest.setOnAction(e -> {
            close();
            if (onAuthComplete != null) onAuthComplete.accept(false);
        });
        root.getChildren().addAll(createSpacer(6), btnContinueGuest);

        // Spacer
        root.getChildren().add(createSpacer(10));

        // 7. Manual Token Link

        // Spacer
        root.getChildren().add(createSpacer(10));

        // 8. Status & Spinner
        HBox statusBox = new HBox(8);
        statusBox.setAlignment(Pos.CENTER);
        progressSpinner.setPrefSize(18, 18);
        progressSpinner.setVisible(false);
        progressSpinner.setManaged(false);
        statusLabel.setStyle("-fx-font-size: 11px; -fx-text-fill: -color-danger-fg; -fx-alignment: center;");
        statusLabel.setWrapText(true);
        statusBox.getChildren().addAll(progressSpinner, statusLabel);
        root.getChildren().add(statusBox);

        // Spacer
        Region bottomSpacer = new Region();
        VBox.setVgrow(bottomSpacer, Priority.ALWAYS);
        root.getChildren().add(bottomSpacer);

        var footer = PolicyLinks.create();
        footer.setAlignment(Pos.CENTER);
        footer.setPadding(new Insets(10, 0, 0, 0));
        root.getChildren().add(footer);

        Scene scene = new Scene(root);
        if (owner != null && owner.getScene() != null) {
            scene.getStylesheets().addAll(owner.getScene().getStylesheets());
        } else {
            var css = getClass().getResource("/css/takeoutfix-dark.css");
            if (css != null) scene.getStylesheets().add(css.toExternalForm());
        }

        setScene(scene);
    }

    private Region createSpacer(double height) {
        Region r = new Region();
        r.setPrefHeight(height);
        r.setMinHeight(height);
        return r;
    }

    private void handleBrowserSignIn() {
        setLoading(true, "Opening Google sign-in in your browser…");
        AuthSession previousSession = userService.getSessionManager().getCurrentSession();

        var authService = userService.getGoogleAuthService();
        browserSignIn = authService.authenticateOnWebsite();
        browserSignIn.whenComplete((session, error) -> Platform.runLater(() -> {
            if (!isShowing()) return;
            toFront();
            requestFocus();
            setLoading(false, "");
            if (error != null) {
                showError("Browser sign-in didn’t finish. Please try again.");
            } else if (session != null && session.isAuthenticated()) {
                if (userService.getSessionManager().getCurrentSession() != previousSession) {
                    showError("Your sign-in session changed. Please try again.");
                } else {
                    saveAndCompleteAuth(session);
                }
            } else {
                showError("Google Sign-In failed.");
            }
        }));
    }

    private void saveAndCompleteAuth(AuthSession session) {
        try {
            if (userService != null) {
                userService.commitAuthenticatedSession(session);
                userService.triggerCloudSync(null);
            } else {
                credentialStore.saveSession(session);
            }
        } catch (IllegalStateException error) {
            showError("Could not save sign-in information on this device. Check device storage and try again.");
            return;
        }
        close();
        if (onAuthComplete != null) {
            onAuthComplete.accept(true);
        }
    }

    private void setLoading(boolean loading, String message) {
        btnGoogleSignIn.setDisable(loading);
        progressSpinner.setVisible(loading);
        progressSpinner.setManaged(loading);
        statusLabel.setText(message);
        statusLabel.setStyle("-fx-font-size: 11px; -fx-text-fill: #3b82f6;");
    }

    private void showError(String msg) {
        statusLabel.setText(msg);
        statusLabel.setStyle("-fx-font-size: 11px; -fx-text-fill: -color-danger-fg;");
    }

    private void applyWindowIcons() {
        try {
            int[] sizes = {16, 24, 32, 48};
            for (int s : sizes) {
                var stream = getClass().getResourceAsStream("/icons/icon.png");
                if (stream != null) {
                    getIcons().add(new Image(stream, s, s, true, true));
                }
            }
        } catch (Exception ignored) {}
    }
}

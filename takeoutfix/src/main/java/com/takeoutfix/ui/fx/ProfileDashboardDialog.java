package com.takeoutfix.ui.fx;

import com.takeoutfix.auth.UserSyncBridgeService;
import com.takeoutfix.network.SystemHardwareInfo;
import com.takeoutfix.restore.SessionStatsService;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

/**
 * Interactive Personal Dashboard & Profile Flyout for TakeoutFix Desktop.
 * Opens when the user clicks their profile pill in the header.
 * Centralizes user identity, plan tier, lifetime restoration stats, hardware specs, and sign-out controls.
 */
public class ProfileDashboardDialog extends Stage {

    public ProfileDashboardDialog(Stage owner,
                                  UserSyncBridgeService userService,
                                  SessionStatsService statsService,
                                  Runnable onSignOut) {
        initOwner(owner);
        initModality(Modality.APPLICATION_MODAL);
        initStyle(StageStyle.UTILITY);
        setTitle("TakeoutFix account");
        setResizable(false);

        VBox root = new VBox(14);
        root.setPadding(new Insets(22, 26, 22, 26));
        root.setPrefWidth(420);
        root.getStyleClass().add("glass-card");

        boolean signedIn = userService != null && userService.isSignedIn();
        String name = signedIn ? userService.getCurrentName() : "Guest User";
        String email = signedIn ? userService.getCurrentEmail() : "Local-only Session";
        String initial = name.isEmpty() ? "U" : name.substring(0, 1).toUpperCase();

        // 1. User Header Row
        HBox userRow = new HBox(14);
        userRow.setAlignment(Pos.CENTER_LEFT);

        Label avatarLabel = new Label(initial);
        avatarLabel.setAlignment(Pos.CENTER);
        avatarLabel.setPrefSize(48, 48);
        avatarLabel.setMinSize(48, 48);
        avatarLabel.setStyle("-fx-background-color: -color-accent-subtle; -fx-text-fill: -color-fg-default; -fx-font-size: 18px; -fx-font-weight: 800; -fx-background-radius: 24;");

        VBox userDetails = new VBox(2);
        Label nameLbl = new Label(name);
        nameLbl.setStyle("-fx-font-size: 15px; -fx-font-weight: 800;");

        Label emailLbl = new Label(email);
        emailLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: -color-fg-muted;");

        String planLabelText = "GUEST MODE";
        if (signedIn) {
            if (!userService.isPaymentsEnabled() || userService.isFreeUnlimited()) {
                planLabelText = userService.isSuper() ? "SUPER PLAN" : "UNLIMITED ACCESS";
            } else {
                String plan = userService.getCurrentPlan().toUpperCase().replace("_", " ");
                planLabelText = plan + " PLAN";
            }
        }
        Label tierBadge = new Label(planLabelText);
        tierBadge.setStyle("-fx-font-size: 10px; -fx-font-weight: 700; -fx-text-fill: -color-fg-muted; -fx-background-color: -color-bg-default; -fx-padding: 2 6 2 6; -fx-background-radius: 4;");

        userDetails.getChildren().addAll(nameLbl, emailLbl, tierBadge);
        userRow.getChildren().addAll(avatarLabel, userDetails);
        root.getChildren().add(userRow);

        root.getChildren().add(new Separator());

        // 2. Lifetime Operations Stats (2x2 Grid)
        Label opsTitle = new Label("LOCAL RESTORATION HISTORY");
        opsTitle.setStyle("-fx-font-size: 10px; -fx-font-weight: 800; -fx-text-fill: -color-fg-muted;");

        GridPane statsGrid = new GridPane();
        statsGrid.setHgap(10);
        statsGrid.setVgap(10);

        long files = statsService != null ? statsService.getTotalFiles() : 0;
        long bytes = statsService != null ? statsService.getTotalBytes() : 0;
        double mb = bytes / (1024.0 * 1024.0);
        String storageStr = (mb > 1024.0) ? String.format("%.2f GB", mb / 1024.0) : String.format("%.1f MB", mb);

        statsGrid.add(createStatTile("DATA PROCESSED", storageStr), 0, 0);
        statsGrid.add(createStatTile("FILES RECORDED", String.valueOf(files)), 1, 0);
        statsGrid.add(createStatTile("MEDIA", "Processed locally"), 0, 1);
        statsGrid.add(createStatTile("ACCOUNT", signedIn ? "Signed in" : "Guest"), 1, 1);

        ColumnConstraints col1 = new ColumnConstraints();
        col1.setPercentWidth(50);
        ColumnConstraints col2 = new ColumnConstraints();
        col2.setPercentWidth(50);
        statsGrid.getColumnConstraints().addAll(col1, col2);

        root.getChildren().addAll(opsTitle, statsGrid);

        // 3. Host System Summary
        Label sysTitle = new Label("SYSTEM INFORMATION");
        sysTitle.setStyle("-fx-font-size: 10px; -fx-font-weight: 800; -fx-text-fill: -color-fg-muted;");

        VBox sysBox = new VBox(4);
        sysBox.setStyle("-fx-background-color: -color-bg-default; -fx-padding: 8 10 8 10; -fx-background-radius: 6;");

        int cores = Runtime.getRuntime().availableProcessors();

        Label cpuLbl = new Label("Processor: " + SystemHardwareInfo.getCpuName() + " · " + cores + " logical processors");
        cpuLbl.setWrapText(true);
        cpuLbl.setStyle("-fx-font-size: 11px;");

        long totalRam = -1;
        try {
            var bean = java.lang.management.ManagementFactory.getOperatingSystemMXBean();
            if (bean instanceof com.sun.management.OperatingSystemMXBean os) totalRam = os.getTotalMemorySize();
        } catch (RuntimeException | LinkageError ignored) {
            // System memory information is optional.
        }
        Label ramLbl = new Label(totalRam > 0
                ? String.format(java.util.Locale.US, "System RAM: %.1f GB", totalRam / (1024.0 * 1024.0 * 1024.0))
                : "System RAM: Unavailable");
        ramLbl.setStyle("-fx-font-size: 11px;");

        Label modulesLbl = new Label("Memory modules: Checking…");
        modulesLbl.setWrapText(true);
        modulesLbl.setStyle("-fx-font-size: 11px;");
        java.util.concurrent.CompletableFuture.supplyAsync(SystemHardwareInfo::getMemoryModuleSummary)
                .thenAccept(summary -> Platform.runLater(() -> modulesLbl.setText("Memory modules: "
                        + (summary.isEmpty() ? "Unavailable" : summary))));

        sysBox.getChildren().addAll(cpuLbl, ramLbl, modulesLbl);
        root.getChildren().addAll(sysTitle, sysBox);

        // 4. Action Buttons
        HBox btnRow = new HBox(10);
        btnRow.setAlignment(Pos.CENTER_RIGHT);
        btnRow.setPadding(new Insets(6, 0, 0, 0));

        if (signedIn) {
            Button btnSync = new Button("Refresh Account");
            btnSync.getStyleClass().add("btn-secondary");
            btnSync.setOnAction(e -> {
                btnSync.setDisable(true);
                btnSync.setText("Refreshing...");
                userService.triggerCloudSync(success -> Platform.runLater(() -> {
                    btnSync.setText(Boolean.TRUE.equals(success) ? "Account refreshed" : "Retry account refresh");
                    btnSync.setDisable(false);
                }));
            });

            Button btnSignOut = new Button("Sign Out");
            btnSignOut.getStyleClass().add("btn-danger");
            btnSignOut.setOnAction(e -> {
                close();
                if (onSignOut != null) onSignOut.run();
            });

            btnRow.getChildren().addAll(btnSync, btnSignOut);
        } else {
            Label guestHint = new Label("Sign in to enable account sync.");
            guestHint.setStyle("-fx-font-size: 10px; -fx-text-fill: -color-fg-muted;");
            HBox.setHgrow(guestHint, Priority.ALWAYS);
            btnRow.getChildren().add(guestHint);
        }

        Button btnClose = new Button("Close");
        btnClose.getStyleClass().add("btn-secondary");
        btnClose.setOnAction(e -> close());
        btnRow.getChildren().add(btnClose);

        root.getChildren().add(btnRow);

        Scene scene = new Scene(root);
        if (owner != null && owner.getScene() != null) {
            scene.getStylesheets().addAll(owner.getScene().getStylesheets());
        } else {
            var css = getClass().getResource("/css/takeoutfix-dark.css");
            if (css != null) scene.getStylesheets().add(css.toExternalForm());
        }
        setScene(scene);
    }

    private VBox createStatTile(String title, String val) {
        VBox tile = new VBox(2);
        tile.setStyle("-fx-background-color: -color-bg-default; -fx-padding: 8 10 8 10; -fx-background-radius: 6;");

        Label t = new Label(title);
        t.setStyle("-fx-font-size: 9px; -fx-font-weight: 800; -fx-text-fill: -color-fg-muted;");

        Label v = new Label(val);
        v.setStyle("-fx-font-size: 13px; -fx-font-weight: 800;");

        tile.getChildren().addAll(t, v);
        return tile;
    }
}

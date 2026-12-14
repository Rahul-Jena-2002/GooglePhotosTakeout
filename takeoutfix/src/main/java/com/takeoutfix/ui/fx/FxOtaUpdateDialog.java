package com.takeoutfix.ui.fx;

import com.takeoutfix.shared.util.AppVersion;
import com.takeoutfix.task.TaskManager;
import com.takeoutfix.updates.UpdateCheckerService;
import com.takeoutfix.updates.UpdateDownloader;
import com.takeoutfix.updates.UpdateInstaller;
import com.takeoutfix.updates.UpdateVerifier;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.Image;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

import java.awt.Desktop;
import java.io.File;
import java.net.URI;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Modern JavaFX In-App OTA Update Dialog for TakeoutFix.
 * Implements the full background download, SHA-256 verification, and external installer restart flow.
 *
 * Safe engineering policy: OTA updates only modify application binaries.
 * User photo libraries, duplicate quarantine vaults, metadata backups, and user settings
 * in ~/.takeoutfix remain completely untouched.
 */
public class FxOtaUpdateDialog extends Stage {

    private final UpdateCheckerService.UpdateInfo updateInfo;
    private final UpdateDownloader downloader = new UpdateDownloader();
    private final Runnable onReadinessChanged;

    private File downloadedFile = null;
    private boolean isDownloading = false;
    private boolean launchingInstaller;
    private volatile boolean discarded;

    // UI Controls
    private final VBox downloadProgressBox = new VBox(8);
    private final ProgressBar progressBar = new ProgressBar(0);
    private final Label progressStatusLabel = new Label();
    private final Label speedLabel = new Label("");
    private final Button btnPrimaryAction = new Button("Download update");
    private final Button btnLater = new Button("Later");
    private final Button btnGithub = new Button("View on GitHub");

    public FxOtaUpdateDialog(Stage owner, UpdateCheckerService.UpdateInfo updateInfo, Runnable onReadinessChanged) {
        this.updateInfo = updateInfo;
        this.onReadinessChanged = onReadinessChanged;

        initOwner(owner);
        initModality(Modality.APPLICATION_MODAL);
        initStyle(StageStyle.DECORATED);
        setTitle("TakeoutFix Software Update");
        setMinWidth(480);
        setMinHeight(390);
        applyWindowIcons();

        VBox root = new VBox(16);
        root.setPadding(new Insets(24));
        root.getStyleClass().add("card");
        root.setPrefWidth(520);
        root.setPrefHeight(490);

        String version = updateInfo == null ? "TakeoutFix update" : "TakeoutFix " + updateInfo.versionTag();
        Label title = new Label(version);
        title.getStyleClass().add("page-title");
        title.setWrapText(true);
        String installed = "Installed version: " + AppVersion.getVersion();
        if (updateInfo != null && updateInfo.sizeBytes() > 0) {
            installed += String.format(Locale.US, " %s Download size: %.0f MB", "\u00b7", updateInfo.sizeBytes() / (1024.0 * 1024.0));
        }
        Label installedVersion = new Label(installed);
        installedVersion.getStyleClass().add("text-secondary");
        installedVersion.setWrapText(true);
        root.getChildren().add(new VBox(4, title, installedVersion));

        Label notesTitle = new Label("Release notes");
        notesTitle.getStyleClass().add("card-title");
        VBox notes = new VBox(8);
        String rawNotes = updateInfo != null && updateInfo.releaseNotes() != null && !updateInfo.releaseNotes().isBlank()
                ? updateInfo.releaseNotes()
                : "Release notes are not available. See the release page for details.";
        for (String line : rawNotes.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            boolean heading = trimmed.startsWith("#");
            Label paragraph = new Label(heading ? trimmed.replaceFirst("^#+\\s*", "") : trimmed);
            paragraph.getStyleClass().add(heading ? "card-title" : "text-secondary");
            paragraph.setWrapText(true);
            notes.getChildren().add(paragraph);
        }

        ScrollPane scrollPane = new ScrollPane(notes);
        scrollPane.setAccessibleText("Release notes");
        scrollPane.setFitToWidth(true);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scrollPane.getStyleClass().add("update-notes-scroll");
        VBox.setVgrow(scrollPane, Priority.ALWAYS);
        VBox notesBox = new VBox(8, notesTitle, scrollPane);
        notesBox.getStyleClass().add("inner-container");
        notesBox.setPadding(new Insets(12));
        VBox.setVgrow(notesBox, Priority.ALWAYS);
        root.getChildren().add(notesBox);

        // 3. Download Progress Box (Hidden until started)
        setupDownloadProgressBox();
        root.getChildren().add(downloadProgressBox);

        // 4. Action Buttons Row
        HBox actions = new HBox(10);
        actions.setAlignment(Pos.CENTER_RIGHT);

        btnGithub.getStyleClass().add("btn-ghost");
        btnGithub.setOnAction(e -> {
            if (updateInfo != null && updateInfo.htmlUrl() != null) {
                openUrl(updateInfo.htmlUrl());
            }
        });

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        btnLater.getStyleClass().add("btn-secondary");
        btnLater.setCancelButton(true);
        btnLater.setOnAction(e -> close());
        setOnHidden(event -> {
            if (onReadinessChanged == null) discardDownload();
        });

        btnPrimaryAction.getStyleClass().add("btn-primary");
        boolean hasDownload = canDownload();
        if (!hasDownload) {
            btnPrimaryAction.setText("Open release page");
            btnPrimaryAction.setOnAction(e -> {
                openUrl(updateInfo.htmlUrl());
                close();
            });
            btnGithub.setVisible(false);
            btnGithub.setManaged(false);
            btnPrimaryAction.setDisable(updateInfo == null || updateInfo.htmlUrl() == null || updateInfo.htmlUrl().isBlank());
        }
        if (hasDownload) btnPrimaryAction.setOnAction(e -> handlePrimaryAction());

        actions.getChildren().addAll(btnGithub, spacer, btnLater, btnPrimaryAction);
        root.getChildren().add(actions);

        Scene scene = new Scene(root);
        setScene(scene);
        setOnShowing(event -> {
            if (owner != null && owner.getScene() != null) {
                scene.getStylesheets().setAll(owner.getScene().getStylesheets());
            }
        });
    }

    private void setupDownloadProgressBox() {
        downloadProgressBox.setManaged(false);
        downloadProgressBox.setVisible(false);
        downloadProgressBox.setPadding(new Insets(8, 12, 8, 12));
        downloadProgressBox.getStyleClass().add("inner-container");

        HBox labels = new HBox(8);
        labels.setAlignment(Pos.CENTER_LEFT);
        progressStatusLabel.getStyleClass().add("text-primary");
        progressStatusLabel.setWrapText(true);
        speedLabel.getStyleClass().add("text-secondary");

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        labels.getChildren().addAll(progressStatusLabel, sp, speedLabel);

        progressBar.setMaxWidth(Double.MAX_VALUE);
        progressBar.setPrefHeight(8);

        downloadProgressBox.getChildren().addAll(labels, progressBar);
    }

    private boolean canDownload() {
        return updateInfo != null && updateInfo.downloadUrl() != null && !updateInfo.downloadUrl().isBlank()
                && updateInfo.sizeBytes() > 0
                && updateInfo.sha256() != null && updateInfo.sha256().matches("(?i)[0-9a-f]{64}");
    }

    boolean isReadyToInstall() {
        return downloadedFile != null;
    }

    void prepareInBackground() {
        if (!canDownload() || isDownloading || isReadyToInstall()) return;
        handlePrimaryAction();
    }

    void discardDownload() {
        discarded = true;
        downloader.cancel();
        if (downloadedFile != null) {
            downloadedFile.delete();
            downloadedFile = null;
        }
    }

    void installPreparedUpdate() {
        if (launchingInstaller || !isReadyToInstall()) return;
        if (TaskManager.getInstance().getActiveTaskCount() > 0) {
            progressStatusLabel.setText("Finish your active tasks before installing the update.");
            return;
        }
        launchingInstaller = true;
        btnPrimaryAction.setDisable(true);
        progressStatusLabel.setText("Checking the installer…");
        File installer = downloadedFile;
        CompletableFuture.supplyAsync(() -> UpdateVerifier.verifyFile(installer, updateInfo.sha256()))
                .thenAccept(valid -> Platform.runLater(() -> {
                    launchingInstaller = false;
                    btnPrimaryAction.setDisable(false);
                    if (!isShowing()) return;
                    if (!valid) {
                        installer.delete();
                        downloadedFile = null;
                        if (onReadinessChanged != null) onReadinessChanged.run();
                        progressStatusLabel.setText("Installer verification failed. Download the update again.");
                        btnPrimaryAction.setText("Retry download");
                        return;
                    }
                    if (TaskManager.getInstance().getActiveTaskCount() > 0) {
                        progressStatusLabel.setText("Finish your active tasks before installing the update.");
                        return;
                    }
                    try {
                        UpdateInstaller.launchAndExit(installer, updateInfo.sha256());
                        downloadedFile = null; // The installer owns the file after handoff.
                    } catch (Exception ex) {
                        progressStatusLabel.setText("Could not open the installer. Try again or use the release page.");
                    }
                }));
    }

    private void handlePrimaryAction() {
        if (isReadyToInstall()) {
            installPreparedUpdate();
            return;
        }

        if (!canDownload()) {
            // Fallback to github releases page if no binary URL
            if (updateInfo != null && updateInfo.htmlUrl() != null) {
                openUrl(updateInfo.htmlUrl());
            }
            close();
            return;
        }

        // Start OTA Background Download
        isDownloading = true;
        downloadProgressBox.setManaged(true);
        downloadProgressBox.setVisible(true);
        btnPrimaryAction.setDisable(true);
        progressStatusLabel.setText("Downloading update…");
        speedLabel.setText("");
        progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        btnPrimaryAction.setText("Downloading…");
        btnLater.setText(onReadinessChanged != null ? "Later" : "Cancel");

        String downloadUrl = updateInfo.downloadUrl();
        String fileName = extractFileName(downloadUrl, updateInfo.versionTag());

        downloader.downloadAsync(downloadUrl, fileName, updateInfo.sizeBytes(), (read, total, pct, speed) -> {
            Platform.runLater(() -> {
                if (discarded) return;
                if (pct >= 0) {
                    progressBar.setProgress(pct);
                    progressStatusLabel.setText(String.format(Locale.US, "Downloading update... %d%%", (int) (pct * 100)));
                } else {
                    progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
                    progressStatusLabel.setText("Downloading update...");
                }
                if (speed > 0) {
                    speedLabel.setText(String.format(Locale.US, "%.1f MB/s", speed));
                }
            });
        }).thenAcceptAsync(file -> {
            Platform.runLater(() -> {
                if (discarded) return;
                progressStatusLabel.setText("Verifying SHA-256 integrity...");
                speedLabel.setText("");
                progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
            });

            boolean valid = UpdateVerifier.verifyFile(file, updateInfo.sha256());
            if (!valid || discarded) file.delete();
            Platform.runLater(() -> {
                isDownloading = false;
                if (discarded) {
                    if (valid) file.delete();
                    return;
                }
                if (!valid) {
                    progressStatusLabel.setText("SHA-256 verification failed (checksum mismatch).");
                    btnPrimaryAction.setDisable(false);
                    btnPrimaryAction.setText("Retry download");
                    btnLater.setText("Close");
                    return;
                }

                // Verification passed!
                downloadedFile = file;
                progressBar.setProgress(1.0);
                progressStatusLabel.setText("Update verified and ready to install.");
                btnPrimaryAction.setDisable(false);
                btnPrimaryAction.setText("Install update");
                btnLater.setText("Later");
                if (onReadinessChanged != null) onReadinessChanged.run();
            });
        }).exceptionally(ex -> {
            Platform.runLater(() -> {
                isDownloading = false;
                if (discarded) return;
                progressStatusLabel.setText("Could not download the update.");
                btnPrimaryAction.setDisable(false);
                btnPrimaryAction.setText("Retry download");
                btnLater.setText("Close");
            });
            return null;
        });
    }

    private String extractFileName(String url, String tag) {
        try {
            int lastSlash = url.lastIndexOf('/');
            if (lastSlash != -1 && lastSlash < url.length() - 1) {
                String candidate = url.substring(lastSlash + 1);
                if (candidate.contains(".")) {
                    return candidate;
                }
            }
        } catch (Exception ignored) {}
        return "TakeoutFix-" + tag + ".msi";
    }

    private void openUrl(String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(new URI(url));
            }
        } catch (Exception ignored) {}
    }

    private void applyWindowIcons() {
        try {
            var stream = getClass().getResourceAsStream("/icons/icon.png");
            if (stream != null) {
                getIcons().add(new Image(stream));
            }
        } catch (Exception ignored) {}
    }
}

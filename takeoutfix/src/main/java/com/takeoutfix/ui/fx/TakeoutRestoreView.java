package com.takeoutfix.ui.fx;

import com.takeoutfix.auth.GuestQuotaStore;
import com.takeoutfix.auth.UserSyncBridgeService;
import com.takeoutfix.restore.PowerManager;
import com.takeoutfix.restore.SessionStatsService;
import com.takeoutfix.restore.RestoreTaskService;
import com.takeoutfix.restore.TakeoutRestoreTask;
import com.takeoutfix.restore.TakeoutScanTask;
import com.takeoutfix.restore.infrastructure.ExtractionService;
import com.takeoutfix.restore.infrastructure.FileOperationService;
import com.takeoutfix.restore.infrastructure.MediaScanner;
import com.takeoutfix.task.BackgroundTask;
import com.takeoutfix.task.TaskManager;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.awt.Desktop;
import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;

/**
 * Enterprise IntelliJ-style Takeout Restoration Center.
 * Clean, restrained layout with high-contrast typography and purple brand accents.
 */
public class TakeoutRestoreView extends VBox {
    private static final PseudoClass DROP_TARGET = PseudoClass.getPseudoClass("drop-target");
    private static final String SAMPLE_ARCHIVE = "takeout-sample.zip";

    private final Stage stage;
    private final ExtractionService extractionService;
    private final UserSyncBridgeService userService;
    private final RestoreTaskService restoreTasks;
    private final Consumer<WorkspaceType> onToolSwitch;

    // KPI Metric Labels
    private final Label kpiScanned = new Label("0");
    private final Label kpiRestored = new Label("0");
    private final Label kpiNeedsReview = new Label("0");
    private final Label kpiFailed = new Label("0");

    // Paths & Source Telemetry
    private File selectedSource = null;
    private File selectedOutput = null;
    private static final String SOURCE_HINT = "Extract your ZIP first. You can also drop the extracted folder here.";
    private static final String EMPTY_SOURCE = "No Takeout folder selected";
    private static final String EMPTY_OUTPUT = "No output folder selected";

    private final Label sourcePathLabel = new Label(EMPTY_SOURCE);
    private final Label sourceMetaLabel = new Label(SOURCE_HINT);
    private final Label outputPathLabel = new Label(EMPTY_OUTPUT);
    private final Button btnSourceClear = new Button();
    private final Button btnDestClear = new Button();

    // Action Controls
    private final Button btnStart = new Button("Start Restoration");
    private final Button btnScan = new Button("Scan Archive");
    private final Button btnPause = new Button("Pause");
    private final Button btnCancel = new Button("Stop");
    private final Button btnOpenOutput = new Button("Open Output Folder");

    // Telemetry
    private final Label operationStateLabel = new Label("Ready to restore");
    private final Label currentFileLabel = new Label("Select an extracted Takeout folder and an output folder to begin.");
    private final Label filesRatioLabel = new Label("0 / 0 files (0%)");
    private final ProgressBar progressBar = new ProgressBar(0.0);
    private final Label elapsedValLabel = new Label("00:00:00");
    private final Label speedValLabel = new Label("0.0 f/s • 0.0 MB/s");
    private final Label etaValLabel = new Label("--:--");
    private final Label processedBytesLabel = new Label("0 MB");
    private final BooleanProperty operationStarted = new SimpleBooleanProperty(false);

    // Restoration Options (All unchecked by default)
    private final CheckBox organizeMonthCheck = new CheckBox("Organize by year and month");
    private final CheckBox splitVolumesCheck = new CheckBox("Create 2 GB ZIP files");
    private final CheckBox estimateDatesCheck = new CheckBox("Estimate missing dates");
    private final CheckBox keepAwakeCheck = new CheckBox("Keep computer awake");
    private final CheckBox shutdownAfterCheck = new CheckBox("Shut down when finished");

    private long sourceSizeBytes = 0;
    private final Label storageNote = new Label();

    private final RestoreLogPanel logPanel;
    private final TitledPane activityPane;
    private final ScrollPane workspaceScroll;

    private boolean isRunning = false;
    private boolean isPaused = false;
    private boolean guestQuotaBlocked = false;
    private long startTimeMs = 0;
    private final PowerManager powerManager = new PowerManager();
    private com.takeoutfix.restore.TakeoutRestoreTask activeRestoreTask = null;
    private com.takeoutfix.restore.TakeoutScanTask activeScanTask = null;

    private Timeline telemetryTimeline;

    private void startTelemetryTimeline() {
        stopTelemetryTimeline();
        telemetryTimeline = new Timeline(new KeyFrame(Duration.seconds(1), e -> {
            if (isRunning && !isPaused && startTimeMs > 0) {
                long elapsedSec = (System.currentTimeMillis() - startTimeMs) / 1000;
                long hours = elapsedSec / 3600;
                long mins = (elapsedSec % 3600) / 60;
                long secs = elapsedSec % 60;
                elapsedValLabel.setText(String.format("%02d:%02d:%02d", hours, mins, secs));
                updateStorageDisplay();
            }
        }));
        telemetryTimeline.setCycleCount(Animation.INDEFINITE);
        telemetryTimeline.play();
    }

    private void stopTelemetryTimeline() {
        if (telemetryTimeline != null) {
            telemetryTimeline.stop();
            telemetryTimeline = null;
        }
    }

    public TakeoutRestoreView(Stage stage,
                              ExtractionService extractionService,
                              UserSyncBridgeService userService,
                              SessionStatsService statsService,
                              Consumer<WorkspaceType> onToolSwitch) {
        this.stage = stage;
        this.extractionService = extractionService;
        this.userService = userService;
        this.restoreTasks = new RestoreTaskService(extractionService, statsService, userService);
        this.onToolSwitch = onToolSwitch;

        getStyleClass().add("restore-workspace");
        setSpacing(16);
        setPadding(new Insets(24));
        VBox.setVgrow(this, Priority.ALWAYS);

        logPanel = new RestoreLogPanel(stage, this::showAlert);
        activityPane = new TitledPane(null, logPanel);
        var warnings = logPanel.warningCountProperty();
        var errors = logPanel.errorCountProperty();
        activityPane.textProperty().bind(Bindings.createStringBinding(() -> {
            int warningCount = warnings.get();
            int errorCount = errors.get();
            return "Activity & logs"
                    + (warningCount == 0 ? "" : " · " + warningCount + (warningCount == 1 ? " warning" : " warnings"))
                    + (errorCount == 0 ? "" : " · " + errorCount + (errorCount == 1 ? " error" : " errors"));
        }, warnings, errors));
        activityPane.setAnimated(false);
        activityPane.setExpanded(false);
        activityPane.getStyleClass().add("restore-activity");

        VBox workspace = new VBox(16, buildHeaderRow(), buildRestoreSetup(), buildOutcomeSummary(), activityPane);
        workspace.setMaxWidth(820);
        StackPane scrollContent = new StackPane(workspace);
        scrollContent.setAlignment(Pos.TOP_CENTER);
        workspaceScroll = new ScrollPane(scrollContent);
        workspaceScroll.setFitToWidth(true);
        workspaceScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        workspaceScroll.getStyleClass().add("restore-workspace-scroll");
        VBox.setVgrow(workspaceScroll, Priority.ALWAYS);
        VBox actions = buildActionButtonsBox();
        actions.setMaxWidth(workspace.getMaxWidth());
        StackPane actionBar = new StackPane(actions);
        actionBar.getStyleClass().add("restore-action-bar");
        getChildren().addAll(workspaceScroll, actionBar);

        // Options unchecked by default
        organizeMonthCheck.setSelected(false);
        splitVolumesCheck.setSelected(false);
        estimateDatesCheck.setSelected(false);
        organizeMonthCheck.disableProperty().bind(splitVolumesCheck.selectedProperty());
        organizeMonthCheck.setTooltip(new Tooltip("Year/month organization is available for folder output."));
        splitVolumesCheck.selectedProperty().addListener((observable, wasSelected, selected) -> {
            if (selected) organizeMonthCheck.setSelected(false);
        });
        keepAwakeCheck.setSelected(false);
        shutdownAfterCheck.setSelected(false);

        updateButtonStates();
        updateStorageDisplay();
        setupExtractionListeners();
    }

    private HBox buildHeaderRow() {
        HBox header = new HBox(12);
        header.setAlignment(Pos.CENTER_LEFT);

        VBox titleBox = new VBox(4);
        Label mainTitle = new Label("Restore your photos");
        mainTitle.getStyleClass().addAll("page-title", "header-title");
        mainTitle.getStyleClass().add("restore-hero-title");

        Label subtitle = new Label("Add available dates, locations, and details to copies of your photos.");
        subtitle.getStyleClass().addAll("page-description", "header-subtitle");
        subtitle.setStyle("-fx-font-size: 13px;");
        subtitle.setWrapText(true);

        titleBox.getChildren().addAll(mainTitle, subtitle);
        header.getChildren().add(titleBox);
        return header;
    }

    private VBox buildOutcomeSummary() {
        var title = new Label("File outcomes");
        title.getStyleClass().add("card-title");
        var metrics = new FlowPane(20, 8,
                createMetric("Scanned", kpiScanned),
                createMetric("Restored", kpiRestored),
                createMetric("Needs review", kpiNeedsReview),
                createMetric("Failed", kpiFailed));
        var summary = new VBox(8, title, metrics);
        summary.getStyleClass().addAll("inner-container", "restore-outcomes");
        summary.setPadding(new Insets(12));
        summary.visibleProperty().bind(operationStarted);
        summary.managedProperty().bind(summary.visibleProperty());
        return summary;
    }

    private void updateProcessedBytes(long bytes) {
        processedBytesLabel.setText(formatStorageSize(bytes));
    }

    private VBox createMetric(String label, Label value) {
        var name = new Label(label);
        name.getStyleClass().add("text-secondary");
        name.setLabelFor(value);
        value.getStyleClass().add("kpi-value");
        var metric = new VBox(2, name, value);
        metric.setMinWidth(100);
        return metric;
    }

    private VBox buildRestoreSetup() {
        var options = new TitledPane("Restore options", buildRestorationOptionsCard());
        options.setAnimated(false);
        options.setExpanded(false);
        options.getStyleClass().add("restore-options");

        var setup = new VBox(16, buildSourceBox(), buildDestinationBox(), options, buildProgressTelemetryBox());
        setup.getStyleClass().add("restore-setup");
        return setup;
    }

    private VBox buildSourceBox() {
        VBox box = new VBox(8);
        box.getStyleClass().addAll("inner-container", "restore-source-card");
        box.setPadding(new Insets(16));

        Label title = new Label("Takeout source");
        title.setStyle("-fx-font-size: 15px; -fx-font-weight: 700;");
        title.getStyleClass().add("card-title");
        title.setGraphic(UiIcons.createSvgIcon(UiIcons.FOLDER, 16, "currentColor"));
        title.setGraphicTextGap(8);

        sourceMetaLabel.getStyleClass().add("text-muted");
        sourceMetaLabel.setWrapText(true);
        sourceMetaLabel.visibleProperty().bind(btnSourceClear.visibleProperty());
        sourceMetaLabel.managedProperty().bind(sourceMetaLabel.visibleProperty());

        HBox row = new HBox(8);
        row.setAlignment(Pos.CENTER_LEFT);

        Button btnFolder = new Button("Choose folder");
        btnFolder.setAccessibleText("Choose Takeout folder");
        btnFolder.getStyleClass().add("btn-secondary");
        btnFolder.setGraphic(UiIcons.createSvgIcon(UiIcons.FOLDER, 14, "currentColor"));
        btnFolder.setGraphicTextGap(7);
        btnFolder.setMinWidth(Region.USE_PREF_SIZE);
        btnFolder.setStyle("-fx-font-size: 14.5px; -fx-font-weight: 600; -fx-pref-height: 38px; -fx-padding: 0 16 0 16;");
        btnFolder.setOnAction(e -> chooseSourceFolder());

        HBox pathDisplay = new HBox(8);
        pathDisplay.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(pathDisplay, Priority.ALWAYS);
        pathDisplay.getStyleClass().add("path-display-box");
        pathDisplay.setStyle("-fx-border-radius: 6; -fx-background-radius: 6; -fx-border-width: 1; -fx-padding: 4 10 4 10; -fx-pref-height: 36px;");

        Label pathIcon = new Label();
        pathIcon.setGraphic(UiIcons.createSvgIcon(UiIcons.FOLDER, 13, "currentColor"));

        sourcePathLabel.setStyle("-fx-font-size: 14.5px;");
        sourcePathLabel.getStyleClass().add("text-secondary");
        sourcePathLabel.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        HBox.setHgrow(sourcePathLabel, Priority.ALWAYS);

        btnSourceClear.getStyleClass().add("btn-ghost");
        btnSourceClear.setAccessibleText("Clear Takeout folder");
        btnSourceClear.setTooltip(new Tooltip("Clear Takeout folder"));
        btnSourceClear.setGraphic(UiIcons.createSvgIcon(UiIcons.X, 12, "currentColor"));
        btnSourceClear.managedProperty().bind(btnSourceClear.visibleProperty());
        btnSourceClear.setStyle("-fx-font-size: 13px; -fx-font-weight: 600; -fx-padding: 2 6 2 6; -fx-cursor: hand;");
        btnSourceClear.setVisible(false);
        btnSourceClear.setOnAction(e -> clearSource());

        pathDisplay.getChildren().addAll(pathIcon, sourcePathLabel, btnSourceClear);
        row.getChildren().addAll(pathDisplay, btnFolder);
        pathDisplay.visibleProperty().bind(btnSourceClear.visibleProperty());
        pathDisplay.managedProperty().bind(pathDisplay.visibleProperty());
        row.alignmentProperty().bind(Bindings.when(btnSourceClear.visibleProperty())
                .then(Pos.CENTER_LEFT).otherwise(Pos.CENTER));

        Label dropTitle = new Label("Drop an extracted Takeout folder");
        dropTitle.getStyleClass().add("card-title");
        Label dropHint = new Label("Extract your ZIP first and keep the photos and JSON files together.");
        dropHint.getStyleClass().add("text-muted");
        dropHint.setWrapText(true);
        var sampleLink = new Hyperlink("Save sample ZIP…");
        sampleLink.setOnAction(event -> saveSampleArchive());
        var dropIntro = new VBox(4, UiIcons.createSvgIcon(UiIcons.FOLDER, 28, "currentColor"), dropTitle, dropHint, sampleLink);
        dropIntro.getStyleClass().add("restore-drop-intro");
        dropIntro.setAlignment(Pos.CENTER);
        dropIntro.visibleProperty().bind(btnSourceClear.visibleProperty().not());
        dropIntro.managedProperty().bind(dropIntro.visibleProperty());
        box.getChildren().addAll(title, dropIntro, sourceMetaLabel, row);
        btnSourceClear.visibleProperty().addListener((observable, previous, selected) ->
                box.pseudoClassStateChanged(PseudoClass.getPseudoClass("source-selected"), selected));

        box.setOnDragOver(event -> {
            if (event.getGestureSource() != box && event.getDragboard().hasFiles()) {
                event.acceptTransferModes(TransferMode.COPY);
                box.pseudoClassStateChanged(DROP_TARGET, true);
            }
            event.consume();
        });
        box.setOnDragExited(event -> {
            box.pseudoClassStateChanged(DROP_TARGET, false);
            event.consume();
        });
        box.setOnDragDropped(event -> {
            box.pseudoClassStateChanged(DROP_TARGET, false);
            Dragboard db = event.getDragboard();
            boolean success = false;
            if (db.hasFiles() && !db.getFiles().isEmpty()) {
                File source = db.getFiles().get(0);
                if (source.isDirectory()) {
                    setSourceFile(source);
                    success = true;
                } else {
                    showAlert("Select a Folder", "Extract your Takeout ZIP first, then select or drop the extracted folder.");
                }
            }
            event.setDropCompleted(success);
            event.consume();
        });

        return box;
    }

    private VBox buildDestinationBox() {
        VBox box = new VBox(8);
        box.getStyleClass().add("inner-container");
        box.setPadding(new Insets(16));

        Label title = new Label("Save restored copies");
        title.setStyle("-fx-font-size: 15px; -fx-font-weight: 700;");
        title.getStyleClass().add("card-title");
        title.setGraphic(UiIcons.createSvgIcon(UiIcons.OUTPUT_FOLDER, 16, "currentColor"));
        title.setGraphicTextGap(8);

        HBox row = new HBox(8);
        row.setAlignment(Pos.CENTER_LEFT);

        Button btnDest = new Button("Choose folder");
        btnDest.setAccessibleText("Choose output folder");
        btnDest.getStyleClass().add("btn-secondary");
        btnDest.setGraphic(UiIcons.createSvgIcon(UiIcons.OUTPUT_FOLDER, 14, "currentColor"));
        btnDest.setGraphicTextGap(7);
        btnDest.setMinWidth(Region.USE_PREF_SIZE);
        btnDest.setStyle("-fx-font-size: 14.5px; -fx-font-weight: 600; -fx-pref-height: 38px; -fx-padding: 0 16 0 16;");
        btnDest.setOnAction(e -> chooseDestinationFolder());

        HBox pathDisplay = new HBox(8);
        pathDisplay.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(pathDisplay, Priority.ALWAYS);
        pathDisplay.getStyleClass().add("path-display-box");
        pathDisplay.setStyle("-fx-border-radius: 6; -fx-background-radius: 6; -fx-border-width: 1; -fx-padding: 4 10 4 10; -fx-pref-height: 36px;");

        Label pathIcon = new Label();
        pathIcon.setGraphic(UiIcons.createSvgIcon(UiIcons.OUTPUT_FOLDER, 13, "currentColor"));

        outputPathLabel.setStyle("-fx-font-size: 14.5px;");
        outputPathLabel.getStyleClass().add("text-secondary");
        outputPathLabel.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        HBox.setHgrow(outputPathLabel, Priority.ALWAYS);

        btnDestClear.getStyleClass().add("btn-ghost");
        btnDestClear.setAccessibleText("Clear output folder");
        btnDestClear.setTooltip(new Tooltip("Clear output folder"));
        btnDestClear.setGraphic(UiIcons.createSvgIcon(UiIcons.X, 12, "currentColor"));
        btnDestClear.managedProperty().bind(btnDestClear.visibleProperty());
        btnDestClear.setStyle("-fx-font-size: 13px; -fx-font-weight: 600; -fx-padding: 2 6 2 6; -fx-cursor: hand;");
        btnDestClear.setVisible(false);
        btnDestClear.setOnAction(e -> clearDestination());

        pathDisplay.getChildren().addAll(pathIcon, outputPathLabel, btnDestClear);
        row.getChildren().addAll(pathDisplay, btnDest);
        storageNote.getStyleClass().add("text-muted");
        storageNote.setWrapText(true);
        storageNote.managedProperty().bind(storageNote.visibleProperty());
        box.getChildren().addAll(title, row, storageNote);

        box.setOnDragOver(event -> {
            if (event.getGestureSource() != box && event.getDragboard().hasFiles()) {
                event.acceptTransferModes(TransferMode.COPY);
                box.pseudoClassStateChanged(DROP_TARGET, true);
            }
            event.consume();
        });
        box.setOnDragExited(event -> {
            box.pseudoClassStateChanged(DROP_TARGET, false);
            event.consume();
        });
        box.setOnDragDropped(event -> {
            box.pseudoClassStateChanged(DROP_TARGET, false);
            Dragboard db = event.getDragboard();
            boolean success = false;
            if (db.hasFiles() && !db.getFiles().isEmpty()) {
                File f = db.getFiles().get(0);
                setDestinationFile(f.isDirectory() ? f : f.getParentFile());
                success = true;
            }
            event.setDropCompleted(success);
            event.consume();
        });

        return box;
    }

    private VBox buildActionButtonsBox() {
        VBox actions = new VBox(8);
        FlowPane row = new FlowPane(8, 8);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setMinHeight(Region.USE_PREF_SIZE);

        btnStart.getStyleClass().add("btn-primary");
        btnStart.setGraphic(UiIcons.createSvgIcon(UiIcons.PLAY, 14, "currentColor"));
        btnStart.setGraphicTextGap(8);
        btnStart.setMinWidth(Region.USE_PREF_SIZE);
        btnStart.setMaxWidth(Double.MAX_VALUE);
        btnStart.setStyle("-fx-font-size: 15px; -fx-font-weight: 700; -fx-pref-height: 48px; -fx-padding: 0 16 0 16; -fx-background-radius: 8;");
        btnStart.setOnAction(e -> handleStart());

        btnScan.getStyleClass().add("btn-secondary");
        btnScan.setGraphic(UiIcons.createSvgIcon(UiIcons.SEARCH, 13, "currentColor"));
        btnScan.setGraphicTextGap(7);
        btnScan.setMinWidth(Region.USE_PREF_SIZE);
        btnScan.setStyle("-fx-font-size: 14.5px; -fx-font-weight: 600; -fx-pref-height: 38px; -fx-padding: 0 14 0 14; -fx-background-radius: 6;");
        btnScan.setTooltip(new Tooltip("Scan archive and preview matched items without writing to disk."));
        btnScan.setOnAction(e -> handleScan());

        btnPause.getStyleClass().add("btn-secondary");
        btnPause.setGraphic(UiIcons.createSvgIcon(UiIcons.PAUSE, 12, "currentColor"));
        btnPause.setGraphicTextGap(6);
        btnPause.setMinWidth(Region.USE_PREF_SIZE);
        btnPause.setStyle("-fx-font-size: 14.5px; -fx-font-weight: 600; -fx-pref-height: 38px; -fx-padding: 0 12 0 12; -fx-background-radius: 6;");
        btnPause.setDisable(true);
        btnPause.managedProperty().bind(btnPause.visibleProperty());
        btnPause.setOnAction(e -> handlePause());

        btnCancel.getStyleClass().add("btn-secondary");
        btnCancel.setText("Stop");
        btnCancel.setGraphic(UiIcons.createSvgIcon(UiIcons.STOP, 11, "currentColor"));
        btnCancel.setGraphicTextGap(6);
        btnCancel.setMinWidth(Region.USE_PREF_SIZE);
        btnCancel.setStyle("-fx-font-size: 14.5px; -fx-font-weight: 600; -fx-pref-height: 38px; -fx-padding: 0 12 0 12; -fx-background-radius: 6;");
        btnCancel.setDisable(true);
        btnCancel.managedProperty().bind(btnCancel.visibleProperty());
        btnCancel.setOnAction(e -> handleCancel());

        btnOpenOutput.getStyleClass().add("btn-secondary");
        btnOpenOutput.setGraphic(UiIcons.createSvgIcon(UiIcons.OUTPUT_FOLDER, 13, "currentColor"));
        btnOpenOutput.setGraphicTextGap(7);
        btnOpenOutput.setMinWidth(Region.USE_PREF_SIZE);
        btnOpenOutput.setStyle("-fx-font-size: 14.5px; -fx-font-weight: 600; -fx-pref-height: 38px; -fx-padding: 0 14 0 14; -fx-background-radius: 6;");
        btnOpenOutput.setOnAction(e -> handleOpenOutput());

        row.getChildren().addAll(btnStart, btnScan, btnPause, btnCancel, btnOpenOutput);
        actions.getChildren().add(row);
        return actions;
    }

    private VBox buildProgressTelemetryBox() {
        VBox box = new VBox(7);
        box.getStyleClass().add("inner-container");
        box.setStyle("-fx-background-radius: 6; -fx-border-radius: 6; -fx-border-width: 1; -fx-padding: 8 12 8 12;");

        HBox statusRow = new HBox(8);
        statusRow.setAlignment(Pos.CENTER_LEFT);

        operationStateLabel.setStyle("-fx-font-size: 14.5px; -fx-font-weight: 700;");
        operationStateLabel.getStyleClass().add("text-primary");
        statusRow.getChildren().add(operationStateLabel);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        filesRatioLabel.setStyle("-fx-font-size: 14.5px; -fx-font-weight: 700; -fx-font-family: 'JetBrains Mono', 'Cascadia Code', 'Consolas', monospace;"); filesRatioLabel.getStyleClass().add("brand-accent");
        filesRatioLabel.visibleProperty().bind(operationStarted);
        filesRatioLabel.managedProperty().bind(filesRatioLabel.visibleProperty());

        statusRow.getChildren().addAll(spacer, filesRatioLabel);

        currentFileLabel.getStyleClass().add("text-secondary");
        currentFileLabel.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);

        progressBar.setMaxWidth(Double.MAX_VALUE);
        progressBar.setPrefHeight(6);
        progressBar.setAccessibleText("Restore progress");
        progressBar.visibleProperty().bind(operationStarted);
        progressBar.managedProperty().bind(progressBar.visibleProperty());

        FlowPane telemetryRow = new FlowPane(20, 8,
                createMetric("Elapsed time", elapsedValLabel),
                createMetric("Processing speed", speedValLabel),
                createMetric("Estimated time left", etaValLabel),
                createMetric("Media processed", processedBytesLabel));
        telemetryRow.getStyleClass().add("restore-telemetry");
        telemetryRow.setAlignment(Pos.CENTER_LEFT);
        telemetryRow.visibleProperty().bind(operationStarted);
        telemetryRow.managedProperty().bind(telemetryRow.visibleProperty());

        box.getChildren().addAll(statusRow, currentFileLabel, progressBar, telemetryRow);
        return box;
    }

    private VBox buildRestorationOptionsCard() {
        VBox card = new VBox(6);
        card.getStyleClass().add("inner-container");
        card.setStyle("-fx-background-radius: 8; -fx-border-radius: 8; -fx-border-width: 1; -fx-padding: 10 12 10 12;");

        // Group 1: Output & Structure
        Label outputGroupLabel = new Label("Output & Structure");
        outputGroupLabel.getStyleClass().addAll("section-sub-title", "text-muted");
        outputGroupLabel.setStyle("-fx-font-size: 13px; -fx-font-weight: 700; -fx-text-transform: uppercase; -fx-padding: 4 0 2 0;");

        organizeMonthCheck.getStyleClass().add("text-primary");
        organizeMonthCheck.setWrapText(true);
        organizeMonthCheck.setStyle("-fx-font-size: 14.5px; -fx-cursor: hand;");
        splitVolumesCheck.getStyleClass().add("text-primary");
        splitVolumesCheck.setWrapText(true);
        splitVolumesCheck.setStyle("-fx-font-size: 14.5px; -fx-cursor: hand;");
        estimateDatesCheck.getStyleClass().add("text-primary");
        estimateDatesCheck.setStyle("-fx-font-size: 14.5px; -fx-cursor: hand;");
        estimateDatesCheck.setWrapText(true);
        Label estimateNote = new Label("Estimates use nearby files and can be wrong. Check them before importing.");
        estimateNote.getStyleClass().add("text-muted");
        estimateNote.setWrapText(true);

        // Group 2: System & Power
        Label systemGroupLabel = new Label("System & Power");
        systemGroupLabel.getStyleClass().addAll("section-sub-title", "text-muted");
        systemGroupLabel.setStyle("-fx-font-size: 13px; -fx-font-weight: 700; -fx-text-transform: uppercase; -fx-padding: 6 0 2 0;");

        keepAwakeCheck.getStyleClass().add("text-primary");
        keepAwakeCheck.setWrapText(true);
        keepAwakeCheck.setStyle("-fx-font-size: 14.5px; -fx-cursor: hand;");
        shutdownAfterCheck.getStyleClass().add("text-primary");
        shutdownAfterCheck.setWrapText(true);
        shutdownAfterCheck.setStyle("-fx-font-size: 14.5px; -fx-cursor: hand;");

        card.getChildren().addAll(
                outputGroupLabel,
                organizeMonthCheck,
                splitVolumesCheck,
                estimateDatesCheck,
                estimateNote,
                systemGroupLabel,
                keepAwakeCheck,
                shutdownAfterCheck
        );
        return card;
    }

    private void updateStorageDisplay() {
        storageNote.setVisible(selectedOutput != null);
        if (selectedOutput == null) return;

        long freeBytes;
        try {
            freeBytes = selectedOutput.getUsableSpace();
        } catch (SecurityException error) {
            storageNote.setText("Free space could not be checked. Verify the output location before restoring.");
            return;
        }
        String available = freeBytes > 0
                ? formatStorageSize(freeBytes) + " free in the output location"
                : "No free space reported for the output location";
        if (sourceSizeBytes == 0) {
            storageNote.setText(available);
        } else if (freeBytes < sourceSizeBytes) {
            storageNote.setText(available + ". Source media is " + formatStorageSize(sourceSizeBytes) + ". Check available space before restoring.");
        } else {
            storageNote.setText(available + ". Source media is " + formatStorageSize(sourceSizeBytes) + ".");
        }
    }

    private String formatStorageSize(long bytes) {
        if (bytes <= 0) return "0 MB";
        if (bytes < 1024L * 1024) return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0);
        double gb = bytes / (1024.0 * 1024.0 * 1024.0);
        if (gb >= 1.0) {
            return String.format(java.util.Locale.US, "%.1f GB", gb);
        } else {
            double mb = bytes / (1024.0 * 1024.0);
            return String.format(java.util.Locale.US, "%.0f MB", mb);
        }
    }

    public void appendLog(String level, String message) {
        logPanel.appendLog(level, message);
    }

    private void saveSampleArchive() {
        var chooser = new DirectoryChooser();
        chooser.setTitle("Choose where to save the sample ZIP");
        File folder = chooser.showDialog(stage);
        if (folder == null) return;

        try {
            Path sample = copySampleArchive(folder.toPath());
            showAlert("Sample ZIP saved", "Extract " + sample.getFileName()
                    + " and choose the extracted folder as your Takeout source. Use a separate folder for restored copies.");
        } catch (FileAlreadyExistsException existing) {
            showErrorAlert("Sample ZIP already exists", "Choose a different folder or use the sample ZIP already there.");
        } catch (IOException failure) {
            showErrorAlert("Could not save the sample ZIP", "Check that you can write to the chosen folder, then try again.");
        }
    }

    private static Path copySampleArchive(Path folder) throws IOException {
        try (var archive = TakeoutRestoreView.class.getResourceAsStream("/samples/" + SAMPLE_ARCHIVE)) {
            if (archive == null) throw new IOException("Bundled sample archive unavailable");
            Path target = folder.resolve(SAMPLE_ARCHIVE);
            Path pending = Files.createTempFile(folder, ".takeout-sample-", ".tmp");
            try {
                Files.copy(archive, pending, StandardCopyOption.REPLACE_EXISTING);
                return Files.move(pending, target);
            } finally {
                Files.deleteIfExists(pending);
            }
        }
    }

    private void chooseSourceFolder() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Select Google Takeout Directory");
        File dir = chooser.showDialog(stage);
        if (dir != null) {
            setSourceFile(dir);
        }
    }

    private void setSourceFile(File file) {
        this.selectedSource = file;
        sourceSizeBytes = 0;
        sourcePathLabel.setText(file.getAbsolutePath());
        sourcePathLabel.setStyle("-fx-font-size: 14.5px; -fx-font-weight: 600;");
        sourcePathLabel.getStyleClass().add("text-primary");
        btnSourceClear.setVisible(true);

        sourceMetaLabel.setText("Scanning archive...");
        updateButtonStates();
        updateStorageDisplay();
        new Thread(() -> {
            try {
                if (file.isDirectory()) {
                    List<File> media = new MediaScanner().listMediaFiles(file);
                    long totalBytes = 0;
                    for (File m : media) totalBytes += m.length();
                    long sizeBytes = totalBytes;
                    long sizeMb = totalBytes / (1024 * 1024);
                    int count = media.size();
                    Platform.runLater(() -> {
                        if (!file.equals(selectedSource)) return;
                        sourceSizeBytes = sizeBytes;
                        sourceMetaLabel.setText(String.format("%,d media files • %,d MB", count, sizeMb));
                        updateStorageDisplay();
                    });
                }
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (!file.equals(selectedSource)) return;
                    sourceMetaLabel.setText("Could not inspect the selected source");
                    appendLog("WARN", "Could not inspect source: " + e.getMessage());
                    updateStorageDisplay();
                });
            }
        }, "source-scan-thread").start();
    }

    private void clearSource() {
        selectedSource = null;
        sourceSizeBytes = 0;
        sourcePathLabel.setText(EMPTY_SOURCE);
        sourcePathLabel.setStyle("-fx-font-size: 14.5px;");
        sourcePathLabel.getStyleClass().add("text-secondary");
        sourceMetaLabel.setText(SOURCE_HINT);
        btnSourceClear.setVisible(false);
        updateButtonStates();
        updateStorageDisplay();
    }

    private void chooseDestinationFolder() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Select Restored Destination Folder");
        File dir = chooser.showDialog(stage);
        if (dir != null) {
            setDestinationFile(dir);
        }
    }

    private void setDestinationFile(File file) {
        this.selectedOutput = file;
        outputPathLabel.setText(file.getAbsolutePath());
        outputPathLabel.setStyle("-fx-font-size: 14.5px; -fx-font-weight: 600;");
        outputPathLabel.getStyleClass().add("text-primary");
        btnDestClear.setVisible(true);
        updateButtonStates();
        updateStorageDisplay();
    }

    private void clearDestination() {
        selectedOutput = null;
        outputPathLabel.setText(EMPTY_OUTPUT);
        outputPathLabel.setStyle("-fx-font-size: 14.5px;");
        outputPathLabel.getStyleClass().add("text-secondary");
        btnDestClear.setVisible(false);
        updateButtonStates();
        updateStorageDisplay();
    }

    private void handleScan() {
        if (isRunning) {
            showAlert("Process Running", "A scan or restoration process is already actively running.");
            return;
        }
        if (selectedSource == null) {
            showAlert("Source Folder Required", "Select the extracted Google Takeout folder to scan.");
            return;
        }
        executeScanArchive(false);
    }

    private void handleStart() {
        if (isRunning) {
            showAlert("Process Running", "A scan or restoration process is already actively running.");
            return;
        }
        if (selectedSource == null) {
            showAlert("Source Folder Required", "Select the extracted Google Takeout folder to begin.");
            return;
        }
        if (selectedOutput == null) {
            showAlert("Output Location Required", "Please designate an output destination folder.");
            return;
        }

        if (hasSafeDestination()) executeScanArchive(true);
    }

    private boolean hasSafeDestination() {
        try {
            FileOperationService.requireSeparateDirectories(selectedSource,
                    FileOperationService.resolveRestoreDirectory(selectedSource, selectedOutput));
            return true;
        } catch (java.io.IOException e) {
            showAlert("Cannot use these folders", e.getMessage());
            return false;
        }
    }

    private void continueRestorationAfterReview() {
        if (!hasSafeDestination()) return;
        boolean signedIn = userService != null && userService.isSignedIn();
        if (!signedIn && GuestQuotaStore.isExhausted()) {
            FxTrustSignInDialog trustDialog = new FxTrustSignInDialog(stage, userService, () -> {
                if (userService != null && userService.isSignedIn()) {
                    executeLiveRestoration();
                }
            });
            trustDialog.showAndWait();
            return;
        }

        java.util.prefs.Preferences prefs = java.util.prefs.Preferences.userNodeForPackage(TakeoutRestoreView.class);
        boolean suppress = prefs.getBoolean("suppress_trust_popup", false);
        if (!signedIn && !suppress) {
            FxTrustSignInDialog trustDialog = new FxTrustSignInDialog(stage, userService, () -> {
                executeLiveRestoration();
            });
            trustDialog.showAndWait();
            return;
        }

        executeLiveRestoration();
    }

    private void executeScanArchive(boolean reviewBeforeRestore) {
        File source = selectedSource;
        File output = selectedOutput;
        isRunning = true;
        isPaused = false;
        updateOutcomeCounts(0, 0, 0, 0);
        progressBar.setProgress(ProgressIndicator.INDETERMINATE_PROGRESS);
        filesRatioLabel.setText("");
        startTimeMs = System.currentTimeMillis();
        updateButtonStates();

        appendLog("INFO", "Starting scan for " + source.getName());
        operationStateLabel.setText("Checking photos and videos…");
        currentFileLabel.setText("Looking for matching JSON files. The scan does not write output.");

        TakeoutScanTask scanTask = new TakeoutScanTask(source, new TakeoutScanTask.ScanListener() {
            @Override
            public void onProgress(int current, int total, int matched, int unmatched, File currentFile) {
                Platform.runLater(() -> {
                    int pct = total > 0 ? (int) (((double) current / total) * 100) : 0;
                    progressBar.setProgress(pct / 100.0);
                    filesRatioLabel.setText(String.format("%,d / %,d files (%d%%)", current, total, pct));
                    currentFileLabel.setText("Scanning: " + currentFile.getName());
                    updateOutcomeCounts(current, 0, unmatched, 0);
                });
            }

            @Override
            public void onComplete(int total, int matched, int unmatched) {
                Platform.runLater(() -> {
                    if (activeScanTask == null || activeScanTask.isCancelled()) return;
                    operationStateLabel.setText("Scan Complete");
                    currentFileLabel.setText(String.format("Scanned %,d files: %,d matched, %,d require review.", total, matched, unmatched));
                    progressBar.setProgress(1);
                    filesRatioLabel.setText(String.format("%,d / %,d files", total, total));
                    updateOutcomeCounts(total, 0, unmatched, 0);
                    appendLog("INFO", String.format("Scan finished: %,d files evaluated, %,d sidecars matched.", total, matched));
                    isRunning = false;
                    isPaused = false;
                    activeScanTask = null;
                    updateButtonStates();
                    if (reviewBeforeRestore) {
                        if (!source.equals(selectedSource) || !output.equals(selectedOutput)) {
                            showAlert("Folders changed", "Choose Start Restoration again to review the selected folders.");
                        } else {
                            showPreRestoreReview(source, output, total, matched, unmatched);
                        }
                    } else {
                        showAlert("Scan complete", String.format(
                                "Photos and videos: %,d\nWith matching JSON: %,d\nWithout matching JSON: %,d",
                                total, matched, unmatched));
                    }
                });
            }

            @Override
            public void onError(Throwable t) {
                Platform.runLater(() -> {
                    appendLog("ERROR", "Scan failed: " + t.getMessage());
                    operationStateLabel.setText("Scan encountered an error.");
                    progressBar.setProgress(0);
                    currentFileLabel.setText("Check the source folder and scan again.");
                    isRunning = false;
                    isPaused = false;
                    activeScanTask = null;
                    updateButtonStates();
                });
            }
        });

        this.activeScanTask = scanTask;
        scanTask.stateProperty().addListener((obs, oldState, newState) -> {
            if (newState == BackgroundTask.TaskState.CANCELLED) {
                Platform.runLater(() -> {
                    isRunning = false;
                    isPaused = false;
                    activeScanTask = null;
                    operationStateLabel.setText("Scan cancelled.");
                    currentFileLabel.setText("Operation stopped.");
                    updateButtonStates();
                });
            }
        });
        TaskManager.getInstance().submitTask(scanTask);
    }

    private void showPreRestoreReview(File source, File output, int total, int matched, int unmatched) {
        if (total == 0) {
            showAlert("No photos or videos found", "Choose a Takeout folder that contains supported media files.");
            return;
        }
        Alert review = new Alert(Alert.AlertType.CONFIRMATION);
        review.initOwner(stage);
        review.setTitle("Review restore");
        review.setHeaderText("Review before writing copies");
        if (stage.getScene() != null) {
            review.getDialogPane().getStylesheets().setAll(stage.getScene().getStylesheets());
        }
        File results = FileOperationService.resolveRestoreDirectory(source, output);
        review.setContentText(String.format(
                "Photos and videos: %,d\nWith matching JSON: %,d\nWithout matching JSON: %,d\n\n"
                        + "Save copies to\n%s\n\nA match means a JSON file was found. Its contents are checked during restoration.",
                total, matched, unmatched, results.getAbsolutePath()));
        ButtonType back = new ButtonType("Go back", ButtonBar.ButtonData.CANCEL_CLOSE);
        ButtonType start = new ButtonType("Write restored copies", ButtonBar.ButtonData.OK_DONE);
        review.getButtonTypes().setAll(back, start);
        ((Button) review.getDialogPane().lookupButton(back)).setDefaultButton(true);
        ((Button) review.getDialogPane().lookupButton(start)).setDefaultButton(false);
        if (review.showAndWait().filter(start::equals).isPresent()) continueRestorationAfterReview();
    }

    private void executeLiveRestoration() {
        isRunning = true;
        isPaused = false;
        guestQuotaBlocked = false;
        updateOutcomeCounts(0, 0, 0, 0);
        updateProcessedBytes(0);
        startTimeMs = System.currentTimeMillis();
        startTelemetryTimeline();
        updateButtonStates();

        boolean shutdownRequested = shutdownAfterCheck.isSelected();
        boolean zipOutput = splitVolumesCheck.isSelected();
        if (keepAwakeCheck.isSelected() || shutdownRequested) {
            powerManager.startKeepAwake();
        }

        appendLog("INFO", "Starting restoration from " + selectedSource.getName() + " to " + selectedOutput.getName());
        operationStateLabel.setText("Initializing restoration engine...");
        currentFileLabel.setText("Extracting archive & parsing sidecars...");

        File resultFolder = FileOperationService.resolveRestoreDirectory(selectedSource, selectedOutput);
        TakeoutRestoreTask restoreTask = restoreTasks.createRestoreTask(selectedSource, selectedOutput,
                shutdownRequested, zipOutput, estimateDatesCheck.isSelected(), organizeMonthCheck.isSelected());

        this.activeRestoreTask = restoreTask;

        restoreTask.stateProperty().addListener((obs, oldState, newState) -> {
            if (newState == BackgroundTask.TaskState.COMPLETED) {
                Platform.runLater(() -> {
                    stopTelemetryTimeline();
                    int restored = Integer.parseInt(kpiRestored.getText().trim());
                    boolean needsReview = Integer.parseInt(kpiNeedsReview.getText().trim()) > 0
                            || Integer.parseInt(kpiFailed.getText().trim()) > 0;
                    long bytes = restoreTask.getBytesProcessed() > 0 ? restoreTask.getBytesProcessed() : (extractionService != null ? extractionService.getProcessedBytes() : 0L);
                    if (bytes > 0) updateProcessedBytes(bytes);
                    restoreTasks.recordCompletion(restored, bytes, needsReview, restoreTask);
                    operationStateLabel.setText(needsReview ? "Restore finished with issues" : "Restore complete");
                    currentFileLabel.setText("Check the output and report before moving your originals.");
                    showRestoreCompletionPopup(resultFolder, shutdownRequested, needsReview);
                    isRunning = false;
                    isPaused = false;
                    activeRestoreTask = null;
                    updateButtonStates();
                    powerManager.stopKeepAwake();

                    if (shutdownRequested) {
                        try {
                            Process shutdown = powerManager.runShutdownCommand(60);
                            appendLog("WARN", "Restoration finished. A system shutdown was requested; timing depends on your operating system.");
                            shutdown.onExit().thenAccept(process -> {
                                if (process.exitValue() != 0) Platform.runLater(() -> {
                                    appendLog("ERROR", "The operating system did not accept the shutdown request.");
                                    showErrorAlert("Shutdown Not Scheduled", "The operating system did not accept the shutdown request. You can shut down manually.");
                                });
                            });
                        } catch (Exception error) {
                            appendLog("ERROR", "Could not request system shutdown: " + error.getMessage());
                            showErrorAlert("Shutdown Not Scheduled", "Could not request system shutdown. You can shut down manually.");
                        }
                    }
                });
            } else if (newState == BackgroundTask.TaskState.FAILED) {
                Platform.runLater(() -> {
                    stopTelemetryTimeline();
                    Throwable ex = restoreTask.getFailureError();
                    String msg = ex != null ? (ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName()) : "Unknown error";
                    appendLog("ERROR", "Restoration failed: " + msg);
                    operationStateLabel.setText("Restoration did not complete.");
                    showErrorAlert("Restoration Failed", msg);
                    isRunning = false;
                    isPaused = false;
                    activeRestoreTask = null;
                    updateButtonStates();
                    powerManager.stopKeepAwake();
                });
            } else if (newState == BackgroundTask.TaskState.CANCELLED) {
                Platform.runLater(() -> {
                    stopTelemetryTimeline();
                    isRunning = false;
                    isPaused = false;
                    activeRestoreTask = null;
                    updateButtonStates();
                    powerManager.stopKeepAwake();
                    appendLog("WARN", zipOutput ? "Restoration cancelled. ZIP output may be incomplete; check it and keep your originals." : "Restoration cancelled by user.");
                    operationStateLabel.setText("Restoration cancelled.");
                    currentFileLabel.setText(zipOutput ? "ZIP output may be incomplete. Keep your originals." : "Operation stopped. Check partial output and keep your originals.");
                });
            } else if (newState == BackgroundTask.TaskState.PAUSED) {
                Platform.runLater(() -> {
                    if (telemetryTimeline != null) telemetryTimeline.pause();
                    isPaused = true;
                    updateButtonStates();
                    operationStateLabel.setText("Restoration paused.");
                    appendLog("WARN", "Restoration paused.");
                });
            } else if (newState == BackgroundTask.TaskState.PROCESSING && isPaused) {
                Platform.runLater(() -> {
                    if (telemetryTimeline != null) telemetryTimeline.play();
                    isPaused = false;
                    updateButtonStates();
                    operationStateLabel.setText("Restoring metadata...");
                    appendLog("INFO", "Restoration resumed.");
                });
            }
        });

        TaskManager.getInstance().submitTask(restoreTask);
    }

    private void handlePause() {
        if (!isRunning) return;
        if (activeRestoreTask != null) {
            if (activeRestoreTask.isPaused()) {
                if ((userService == null || !userService.isSignedIn())
                        && (guestQuotaBlocked || GuestQuotaStore.isExhausted())) {
                    TakeoutRestoreTask pausedTask = activeRestoreTask;
                    new FxTrustSignInDialog(stage, userService, () -> {
                        if (userService != null && userService.isSignedIn() && activeRestoreTask == pausedTask) {
                            guestQuotaBlocked = false;
                            pausedTask.resume();
                        }
                    }, true).showAndWait();
                    return;
                }
                guestQuotaBlocked = false;
                activeRestoreTask.resume();
            } else {
                activeRestoreTask.pause();
            }
        } else if (activeScanTask != null) {
            if (activeScanTask.isPaused()) {
                activeScanTask.resume();
            } else {
                activeScanTask.pause();
            }
        } else {
            isPaused = !isPaused;
            updateButtonStates();
            if (isPaused) {
                if (telemetryTimeline != null) telemetryTimeline.pause();
                extractionService.pause();
            } else {
                if (telemetryTimeline != null) telemetryTimeline.play();
                extractionService.resume();
            }
        }
    }

    private void handleCancel() {
        if (!isRunning) return;
        stopTelemetryTimeline();
        if (activeRestoreTask != null) {
            activeRestoreTask.cancel();
        } else if (activeScanTask != null) {
            activeScanTask.cancel();
        } else {
            extractionService.cancel();
        }
        btnPause.setDisable(true);
        btnCancel.setDisable(true);
        appendLog("WARN", "Stopping the operation. Please wait for active files to finish.");
        operationStateLabel.setText("Stopping...");
        currentFileLabel.setText("Waiting for active work to finish.");
    }

    private void handleOpenOutput() {
        openFolder(selectedOutput);
    }

    private void openFolder(File folder) {
        if (folder != null && folder.isDirectory()) {
            try {
                Desktop.getDesktop().open(folder);
            } catch (Exception ex) {
                showAlert("Cannot Open Folder", "Could not open folder: " + ex.getMessage());
            }
        } else {
            showAlert("Folder Not Found", "Output folder does not exist yet.");
        }
    }

    private void updateButtonStates() {
        if (isRunning) operationStarted.set(true);
        btnStart.setDisable(isRunning || selectedSource == null || selectedOutput == null);
        btnScan.setDisable(isRunning || selectedSource == null);
        btnOpenOutput.setDisable(selectedOutput == null);
        btnPause.setVisible(isRunning);
        btnCancel.setVisible(isRunning);
        btnPause.setDisable(!isRunning);
        btnCancel.setDisable(!isRunning);
        btnPause.setText(isPaused ? "Resume" : "Pause");
        btnPause.setGraphic(UiIcons.createSvgIcon(isPaused ? UiIcons.PLAY : UiIcons.PAUSE, 12, "currentColor"));
        btnCancel.setGraphic(UiIcons.createSvgIcon(UiIcons.STOP, 11, "currentColor"));

    }

    private void setupExtractionListeners() {
        extractionService.addRestorationListener(new ExtractionService.RestorationListener() {
            @Override
            public void onUsageCommitted(long files, long bytes) {
                if (userService != null) userService.recordCommittedOutput(files, bytes);
            }

            @Override
            public void onStopped() {
                if (userService != null) {
                    userService.checkpointCommittedUsage();
                    userService.syncIfOnline();
                }
            }

            @Override
            public void onLog(String level, String message) {
                appendLog(level, message);
            }

            @Override
            public void onProgress(int processed, int total, long processedBytes, String currentAction) {
                Platform.runLater(() -> {
                    int pct = total > 0 ? (int) (((double) processed / total) * 100) : 0;
                    progressBar.setProgress(pct / 100.0);
                    filesRatioLabel.setText(String.format("%,d / %,d files (%d%%)", processed, total, pct));
                    if (currentAction != null && currentAction.contains("Processing:")) {
                        currentFileLabel.setText(currentAction);
                        operationStateLabel.setText("Applying photo metadata...");
                    } else if (currentAction != null) {
                        operationStateLabel.setText(currentAction);
                    }
                    updateProcessedBytes(processedBytes);
                });
            }

            @Override
            public void onProgressTelemetry(int processed, int total, long processedBytes, String currentAction,
                                            long elapsedSec, long etaSec, double filesPerSec, double mbPerSec) {
                Platform.runLater(() -> {
                    int pct = total > 0 ? (int) (((double) processed / total) * 100) : 0;
                    progressBar.setProgress(pct / 100.0);
                    filesRatioLabel.setText(String.format("%,d / %,d files (%d%%)", processed, total, pct));

                    if (currentAction != null && currentAction.contains("Processing:")) {
                        currentFileLabel.setText(currentAction);
                        operationStateLabel.setText("Writing metadata & sidecars...");
                    } else if (currentAction != null) {
                        operationStateLabel.setText(currentAction);
                    }

                    long hours = elapsedSec / 3600;
                    long mins = (elapsedSec % 3600) / 60;
                    long secs = elapsedSec % 60;
                    elapsedValLabel.setText(String.format("%02d:%02d:%02d", hours, mins, secs));

                    speedValLabel.setText(String.format(java.util.Locale.US, "%.1f f/s • %.1f MB/s", filesPerSec, mbPerSec));

                    long etaMins = etaSec / 60;
                    long etaRem = etaSec % 60;
                    etaValLabel.setText(String.format("%02d:%02d", etaMins, etaRem));

                    if (processed >= total && total > 0) {
                        operationStateLabel.setText("Finalizing restoration...");
                        currentFileLabel.setText(String.format("Processed %,d of %,d media files.", processed, total));
                    }
                    updateProcessedBytes(processedBytes);
                });
            }

            @Override
            public void onStats(int scanned, int total, int restored, int unmatched, int errors) {
                Platform.runLater(() -> {
                    updateOutcomeCounts(scanned > 0 ? scanned : total, restored, unmatched, errors);
                    long curBytes = extractionService != null ? extractionService.getProcessedBytes() : 0L;
                    if (curBytes > 0) {
                        updateProcessedBytes(curBytes);
                    }
                });
            }

            @Override
            public void onGuestLimitReached() {
                Platform.runLater(() -> {
                    if (!isRunning || activeRestoreTask == null || !extractionService.isPaused()) return;
                    TakeoutRestoreTask pausedTask = activeRestoreTask;
                    guestQuotaBlocked = true;
                    stopTelemetryTimeline();
                    isPaused = true;
                    updateButtonStates();
                    operationStateLabel.setText("Guest allowance insufficient for next file");
                    currentFileLabel.setText("Sign in to continue restoring for free.");

                    FxTrustSignInDialog trustDialog = new FxTrustSignInDialog(stage, userService, () -> {
                        if (userService != null && userService.isSignedIn() && activeRestoreTask == pausedTask) {
                            guestQuotaBlocked = false;
                            isPaused = false;
                            updateButtonStates();
                            startTelemetryTimeline();
                            pausedTask.resume();
                        }
                    }, true);
                    trustDialog.showAndWait();
                });
            }
        });
    }

    private void updateOutcomeCounts(int scanned, int restored, int needsReview, int failed) {
        updateOutcomeMetric(kpiScanned, scanned, "text-primary");
        updateOutcomeMetric(kpiRestored, restored, "kpi-value-green");
        updateOutcomeMetric(kpiNeedsReview, needsReview, "kpi-value-amber");
        updateOutcomeMetric(kpiFailed, failed, "kpi-value-red");
    }

    private void updateOutcomeMetric(Label label, int count, String colorClass) {
        label.setText(String.valueOf(count));
        label.getStyleClass().setAll("kpi-value", count > 0 ? colorClass : "text-primary");
    }

    private void showRestoreCompletionPopup(File resultFolder, boolean shutdownRequested, boolean needsReview) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.initOwner(stage);
        alert.setTitle("Restoration Finished");
        alert.setHeaderText(needsReview ? "Some files need review" : "Restore complete");
        if (stage.getScene() != null) {
            alert.getDialogPane().getStylesheets().setAll(stage.getScene().getStylesheets());
        }
        String shutdownNote = shutdownRequested
                ? "\n\nSystem shutdown will be requested. Timing depends on your operating system."
                : "";
        String nextStep = needsReview
                ? "Review activity before importing your restored copies."
                : "Check a few restored copies in your photo app before importing the rest.";
        alert.setContentText(String.format(
                "%s Keep your original export.\n\n"
                        + "Scanned: %s\n"
                        + "Restored: %s\n"
                        + "Needs review: %s\n"
                        + "Failed: %s\n\n"
                        + "Results folder\n%s%s",
                nextStep,
                kpiScanned.getText(),
                kpiRestored.getText(),
                kpiNeedsReview.getText(),
                kpiFailed.getText(),
                resultFolder.getAbsolutePath(),
                shutdownNote
        ));
        ButtonType openResults = new ButtonType("Open results folder", ButtonBar.ButtonData.OTHER);
        ButtonType reviewActivity = new ButtonType("Review activity", ButtonBar.ButtonData.OTHER);
        alert.getButtonTypes().setAll(openResults, ButtonType.CLOSE);
        if (needsReview) alert.getButtonTypes().add(1, reviewActivity);
        alert.setOnHidden(event -> {
            if (openResults.equals(alert.getResult())) openFolder(resultFolder);
            if (reviewActivity.equals(alert.getResult())) {
                logPanel.showIssues();
                activityPane.setExpanded(true);
                activityPane.requestFocus();
                Platform.runLater(() -> {
                    workspaceScroll.layout();
                    double scrollableHeight = workspaceScroll.getContent().getLayoutBounds().getHeight()
                            - workspaceScroll.getViewportBounds().getHeight();
                    if (scrollableHeight > 0) {
                        double activityTop = activityPane.getParent().getLayoutY() + activityPane.getLayoutY();
                        workspaceScroll.setVvalue(Math.min(1, activityTop / scrollableHeight));
                    }
                });
            }
        });
        alert.show();
    }

    private void showAlert(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.initOwner(stage);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message);
        alert.show();
    }

    private void showErrorAlert(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.initOwner(stage);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message);
        alert.show();
    }
}

package com.takeoutfix.ui.fx;

import com.takeoutfix.shared.history.OperationHistoryService;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import org.json.JSONObject;

import java.awt.Desktop;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Modern JavaFX workspace for Activity History & Operation Audit Records.
 * Parses session and quarantine logs into human-readable structured operation summaries,
 * with search, category filtering, structured details, and theme-adaptive raw log viewer.
 */
public class HistoryView extends VBox {

    public static class ActivityRecord {
        private final String id;
        private final String category; // RESTORE, DEDUP, METASYNC, VAULT, OTHER
        private final String title;
        private final String status;   // Completed, Needs Review, Failed
        private final String statusColor;
        private final String summary;
        private final String timestamp;
        private final String duration;
        private final String sizeText;
        private final long bytes;
        private final File file;
        private Path restoreReport;
        private final Map<String, String> metrics = new LinkedHashMap<>();
        private String rawContent = "";

        public ActivityRecord(String id, String category, String title, String status, String statusColor,
                              String summary, String timestamp, String duration, String sizeText, File file) {
            this(id, category, title, status, statusColor, summary, timestamp, duration, sizeText, 0L, file);
        }

        public ActivityRecord(String id, String category, String title, String status, String statusColor,
                              String summary, String timestamp, String duration, String sizeText, long bytes, File file) {
            this.id = id;
            this.category = category;
            this.title = title;
            this.status = status;
            this.statusColor = statusColor;
            this.summary = summary;
            this.timestamp = timestamp;
            this.duration = duration;
            this.sizeText = sizeText;
            this.bytes = bytes;
            this.file = file;
        }

        public String getId() { return id; }
        public String getCategory() { return category; }
        public String getTitle() { return title; }
        public String getStatus() { return status; }
        public String getStatusColor() { return statusColor; }
        public String getSummary() { return summary; }
        public String getTimestamp() { return timestamp; }
        public long getBytes() { return bytes; }
        public String getDuration() { return duration; }
        public String getSizeText() { return sizeText; }
        public File getFile() { return file; }
        public Map<String, String> getMetrics() { return metrics; }
        public String getRawContent() { return rawContent; }
        public void setRawContent(String rawContent) { this.rawContent = rawContent; }
    }

    // KPI Labels
    private final Label kpiTotal = new Label("0");
    private final Label kpiDataProcessed = new Label("0 B");
    private final Label kpiSuccess = new Label("0");
    private final Label kpiReview = new Label("0");

    // Filter controls
    private final TextField searchField = new TextField();
    private final FlowPane filterBar = new FlowPane(6, 6);
    private String activeCategory = "ALL";
    private final Label recordsBadge = new Label("0 records");
    private final Label emptyListMessage = new Label();

    // Master-Detail Data
    private final ObservableList<ActivityRecord> masterList = FXCollections.observableArrayList();
    private final FilteredList<ActivityRecord> filteredList = new FilteredList<>(masterList, p -> true);
    private final ListView<ActivityRecord> recordListView = new ListView<>();

    // Detail Panel Components
    private final Label detailTitle = new Label("Select an operation record");
    private final Label detailBadge = new Label();
    private final Label detailMeta = new Label("Select an activity on the left to inspect structured metrics and logs.");
    private final VBox structuredSummaryPane = new VBox(12);
    private final TextArea rawLogArea = new TextArea();
    private final Button btnCopyLog = new Button("Copy Log");
    private final Button btnExportReport = new Button("Export");
    private final ToggleGroup viewModeGroup = new ToggleGroup();
    private final ToggleButton btnStructuredView = new ToggleButton("Overview");
    private final ToggleButton btnRawView = new ToggleButton("Raw Log");

    private ActivityRecord currentSelectedRecord = null;

    public HistoryView() {
        getStyleClass().add("workspace-view");
        setSpacing(16);
        setPadding(new Insets(24));
        VBox.setVgrow(this, Priority.ALWAYS);

        // 1. Header
        getChildren().add(buildHeaderRow());

        // 2. KPI Metrics Deck
        getChildren().add(buildKpiCardsDeck());

        // 3. Resizable Horizontal SplitPane: Operation Records List | Operation Detail Panel
        SplitPane mainSplit = new SplitPane();
        mainSplit.setOrientation(Orientation.HORIZONTAL);
        VBox.setVgrow(mainSplit, Priority.ALWAYS);

        VBox listColumn = buildListColumn();
        listColumn.setPrefWidth(380);
        listColumn.setMinWidth(300);

        VBox detailColumn = buildDetailColumn();

        mainSplit.getItems().addAll(listColumn, detailColumn);
        mainSplit.setDividerPositions(0.36);
        getChildren().add(mainSplit);

        loadActivityHistory();
    }

    private HBox buildHeaderRow() {
        HBox header = new HBox(12);
        header.setAlignment(Pos.CENTER_LEFT);

        StackPane iconTile = new StackPane(UiIcons.createSvgIcon(UiIcons.HISTORY, 16, "currentColor"));
        iconTile.getStyleClass().add("header-icon-tile");

        VBox titleBox = new VBox(2);
        HBox titleRow = new HBox(10);
        titleRow.setAlignment(Pos.CENTER_LEFT);

        Label title = new Label("Activity History");
        title.getStyleClass().addAll("page-title", "header-title");
        title.setStyle("-fx-font-size: 24px; -fx-font-weight: 700;");

        titleRow.getChildren().add(title);

        Label subtitle = new Label("Past runs and logs saved on this computer.");
        subtitle.setWrapText(true);
        subtitle.getStyleClass().addAll("page-description", "header-subtitle");
        titleBox.getChildren().addAll(titleRow, subtitle);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button btnRefresh = new Button("Refresh");
        btnRefresh.getStyleClass().add("btn-secondary");
        btnRefresh.setGraphic(UiIcons.createSvgIcon(UiIcons.RELOAD, 13, "currentColor"));
        btnRefresh.setOnAction(e -> loadActivityHistory());

        Button btnOpenFolder = new Button("Open logs folder");
        btnOpenFolder.getStyleClass().add("btn-secondary");
        btnOpenFolder.setGraphic(UiIcons.createSvgIcon(UiIcons.OUTPUT_FOLDER, 13, "currentColor"));
        btnOpenFolder.setOnAction(e -> openLogsDirectory());

        header.getChildren().addAll(iconTile, titleBox, spacer, btnRefresh, btnOpenFolder);
        return header;
    }

    private HBox buildKpiCardsDeck() {
        HBox deck = new HBox(12);
        deck.setAlignment(Pos.CENTER_LEFT);

        VBox card1 = createNeutralKpiCard("Operations", kpiTotal);
        VBox card2 = createNeutralKpiCard("Data processed", kpiDataProcessed);
        VBox card3 = createNeutralKpiCard("Completed", kpiSuccess);
        VBox card4 = createNeutralKpiCard("Needs review", kpiReview);

        HBox.setHgrow(card1, Priority.ALWAYS);
        HBox.setHgrow(card2, Priority.ALWAYS);
        HBox.setHgrow(card3, Priority.ALWAYS);
        HBox.setHgrow(card4, Priority.ALWAYS);

        deck.getChildren().addAll(card1, card2, card3, card4);
        return deck;
    }

    private VBox createNeutralKpiCard(String labelText, Label valLabel) {
        VBox card = new VBox(4);
        card.getStyleClass().add("inner-container");
        card.setPadding(new Insets(12, 16, 12, 16));
        card.setPrefWidth(180);
        card.setMinWidth(0);

        Label lbl = new Label(labelText);
        lbl.setWrapText(true);
        lbl.getStyleClass().add("text-secondary");

        valLabel.setStyle("-fx-font-size: 24px; -fx-font-weight: 700;");
        valLabel.getStyleClass().add("text-primary");

        card.getChildren().addAll(lbl, valLabel);
        return card;
    }

    private VBox buildListColumn() {
        VBox col = new VBox(10);
        col.getStyleClass().add("glass-card");
        col.setStyle("-fx-border-radius: 8; -fx-background-radius: 8; -fx-padding: 14;");
        VBox.setVgrow(col, Priority.ALWAYS);

        // Header with count badge & search
        HBox topRow = new HBox(8);
        topRow.setAlignment(Pos.CENTER_LEFT);

        Label title = new Label("Operations");
        title.setStyle("-fx-font-size: 15px; -fx-font-weight: 700;");
        title.getStyleClass().add("card-title");

        recordsBadge.setStyle("-fx-font-size: 11px; -fx-font-weight: 600; -fx-padding: 2 8 2 8; -fx-background-radius: 10;");
        recordsBadge.getStyleClass().add("badge-counter");

        searchField.setPromptText("Search operations...");
        searchField.setAccessibleText("Search operations");
        searchField.setStyle("-fx-font-size: 12px;");
        searchField.setMaxWidth(Double.MAX_VALUE);
        searchField.textProperty().addListener((obs, oldVal, newVal) -> applyFilter());

        topRow.getChildren().addAll(title, recordsBadge);

        filterBar.setAlignment(Pos.CENTER_LEFT);
        filterBar.getStyleClass().add("operation-filters");
        filterBar.managedProperty().bind(filterBar.visibleProperty());

        // Record List
        recordListView.setStyle("-fx-border-radius: 6; -fx-background-radius: 6;");
        VBox.setVgrow(recordListView, Priority.ALWAYS);

        VBox emptyListPlaceholder = new VBox(6);
        emptyListPlaceholder.setAlignment(Pos.CENTER);
        emptyListPlaceholder.setPadding(new Insets(20));
        emptyListMessage.setWrapText(true);
        emptyListMessage.getStyleClass().add("text-secondary");
        emptyListPlaceholder.getChildren().add(emptyListMessage);
        recordListView.setPlaceholder(emptyListPlaceholder);

        recordListView.setCellFactory(lv -> new ListCell<>() {
            private final VBox card = new VBox(4);
            private final HBox headerRow = new HBox(8);
            private final Label titleLbl = new Label();
            private final Label statusBadge = new Label();
            private final Label summaryLbl = new Label();
            private final Label metaLbl = new Label();

            {
                // Let the list viewport determine the width, then wrap the row within it.
                setPrefWidth(0);
                setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
                card.setMinWidth(0);
                card.setPadding(new Insets(8, 10, 8, 10));
                headerRow.setAlignment(Pos.CENTER_LEFT);
                HBox.setHgrow(titleLbl, Priority.ALWAYS);

                titleLbl.setMinWidth(0);
                titleLbl.setMaxWidth(Double.MAX_VALUE);
                titleLbl.setStyle("-fx-font-size: 13px; -fx-font-weight: 700;");
                titleLbl.getStyleClass().add("text-primary");
                statusBadge.setMinWidth(Region.USE_PREF_SIZE);
                statusBadge.setStyle("-fx-font-size: 10px; -fx-font-weight: 700; -fx-padding: 2 6 2 6; -fx-background-radius: 4;");
                headerRow.getChildren().addAll(titleLbl, statusBadge);

                summaryLbl.setWrapText(true);
                summaryLbl.setStyle("-fx-font-size: 12px;");
                summaryLbl.getStyleClass().add("text-secondary");
                metaLbl.setWrapText(true);
                metaLbl.setStyle("-fx-font-size: 11px;");

                card.getChildren().addAll(headerRow, summaryLbl, metaLbl);
            }

            @Override
            protected double computePrefHeight(double width) {
                if (isEmpty()) return super.computePrefHeight(width);
                // The base theme's cell size does not account for wrapped labels.
                double contentWidth = width < 0 ? -1 : Math.max(0, width - snappedLeftInset() - snappedRightInset());
                return card.prefHeight(contentWidth) + snappedTopInset() + snappedBottomInset();
            }

            @Override
            protected void updateItem(ActivityRecord item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                    setAccessibleText(null);
                } else {
                    titleLbl.setText(item.getTitle());
                    statusBadge.setText(item.getStatus());
                    statusBadge.setStyle("-fx-font-size: 10px; -fx-font-weight: 700; -fx-padding: 2 6 2 6; -fx-background-radius: 4; "
                            + "-fx-background-color: -color-bg-default; -fx-text-fill: " + item.getStatusColor() + ";");

                    summaryLbl.setText(item.getSummary());
                    metaLbl.setText(item.getTimestamp() + " · " + item.getSizeText() + " · " + item.getDuration());

                    setGraphic(card);
                    setText(null);
                    setAccessibleText(String.join(", ", item.getTitle(), item.getStatus(), item.getSummary(), metaLbl.getText()));
                }
            }
        });

        recordListView.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null) {
                displayRecord(newVal);
            } else {
                clearDetailPanel();
            }
        });

        SortedList<ActivityRecord> sortedList = new SortedList<>(filteredList);
        recordListView.setItems(sortedList);

        col.getChildren().addAll(topRow, searchField, filterBar, recordListView);
        return col;
    }

    private void refreshCategoryFilters() {
        var categories = new LinkedHashMap<String, String>();
        categories.put("RESTORE", "Restore");
        categories.put("DEDUP", "Duplicates");
        categories.put("METASYNC", "Metadata Sync");
        categories.put("VAULT", "Vault");
        var recordedCategories = new HashSet<String>();
        masterList.forEach(record -> recordedCategories.add(record.getCategory()));
        categories.keySet().retainAll(recordedCategories);

        filterBar.getChildren().clear();
        boolean hasFilters = categories.size() > 1;
        filterBar.setVisible(hasFilters);
        if (!hasFilters || !categories.containsKey(activeCategory)) activeCategory = "ALL";
        if (!hasFilters) return;

        var group = new ToggleGroup();
        filterBar.getChildren().add(createCategoryPill("All", "ALL", group));
        categories.forEach((category, label) -> filterBar.getChildren().add(createCategoryPill(label, category, group)));
    }

    private ToggleButton createCategoryPill(String text, String category, ToggleGroup group) {
        ToggleButton btn = new ToggleButton(text);
        btn.setMinWidth(Region.USE_PREF_SIZE);
        btn.setToggleGroup(group);
        btn.setSelected(category.equals(activeCategory));
        btn.setStyle("-fx-font-size: 11px; -fx-padding: 3 8 3 8; -fx-background-radius: 12;");
        btn.setOnAction(e -> {
            if (btn.isSelected()) {
                activeCategory = category;
                applyFilter();
            } else {
                btn.setSelected(true);
            }
        });
        return btn;
    }

    private void applyFilter() {
        String q = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase();
        filteredList.setPredicate(rec -> {
            boolean matchesSearch = q.isEmpty()
                    || rec.getTitle().toLowerCase().contains(q)
                    || rec.getSummary().toLowerCase().contains(q)
                    || rec.getFile().getName().toLowerCase().contains(q);
            if (!matchesSearch) return false;

            if ("ALL".equalsIgnoreCase(activeCategory)) return true;
            return activeCategory.equalsIgnoreCase(rec.getCategory());
        });

        int count = filteredList.size();
        recordsBadge.setText(count + (count == 1 ? " record" : " records"));
        emptyListMessage.setText(masterList.isEmpty() ? "Restoration activity will appear here." : "No operations match your search or filter.");
    }

    private VBox buildDetailColumn() {
        VBox col = new VBox(12);
        col.getStyleClass().add("glass-card");
        col.setStyle("-fx-border-radius: 8; -fx-background-radius: 8; -fx-padding: 16;");
        VBox.setVgrow(col, Priority.ALWAYS);

        // Header
        VBox headerRow = new VBox(8);

        VBox titleBox = new VBox(2);
        HBox titleSub = new HBox(8);
        titleSub.setAlignment(Pos.CENTER_LEFT);
        detailTitle.setStyle("-fx-font-size: 16px; -fx-font-weight: 700;");
        detailTitle.getStyleClass().add("card-title");
        detailBadge.visibleProperty().bind(detailBadge.textProperty().isNotEmpty());
        detailBadge.managedProperty().bind(detailBadge.visibleProperty());
        titleSub.getChildren().addAll(detailTitle, detailBadge);

        detailMeta.setStyle("-fx-font-size: 12px;");
        detailMeta.getStyleClass().add("text-muted");
        detailMeta.setWrapText(true);
        titleBox.getChildren().addAll(titleSub, detailMeta);

        // Segmented View Toggle: Overview vs Raw Log
        btnStructuredView.setToggleGroup(viewModeGroup);
        btnRawView.setToggleGroup(viewModeGroup);
        btnStructuredView.setSelected(true);
        btnStructuredView.setMinWidth(Region.USE_PREF_SIZE);
        btnRawView.setMinWidth(Region.USE_PREF_SIZE);
        btnStructuredView.setStyle("-fx-font-size: 12px; -fx-padding: 4 10 4 10;");
        btnRawView.setStyle("-fx-font-size: 12px; -fx-padding: 4 10 4 10;");

        HBox toggleBox = new HBox(btnStructuredView, btnRawView);

        btnExportReport.getStyleClass().add("btn-secondary");
        btnExportReport.disableProperty().bind(recordListView.getSelectionModel().selectedItemProperty().isNull());
        btnExportReport.setMinWidth(Region.USE_PREF_SIZE);
        btnExportReport.setGraphic(UiIcons.createSvgIcon(UiIcons.DOWNLOAD, 13, "currentColor"));
        btnExportReport.setOnAction(e -> exportCurrentRecord());

        btnCopyLog.getStyleClass().add("btn-secondary");
        btnCopyLog.disableProperty().bind(recordListView.getSelectionModel().selectedItemProperty().isNull());
        btnCopyLog.setMinWidth(Region.USE_PREF_SIZE);
        btnCopyLog.setGraphic(UiIcons.createSvgIcon(UiIcons.COPY, 13, "currentColor"));
        btnCopyLog.setOnAction(e -> copyCurrentLog());

        FlowPane actions = new FlowPane(8, 8);
        actions.getChildren().addAll(toggleBox, btnExportReport, btnCopyLog);
        headerRow.getChildren().addAll(titleBox, actions);

        // Content Area: StackPane switching between Structured and Raw Log
        StackPane contentStack = new StackPane();
        VBox.setVgrow(contentStack, Priority.ALWAYS);

        // Pane 1: Structured Details
        structuredSummaryPane.setSpacing(12);
        VBox.setVgrow(structuredSummaryPane, Priority.ALWAYS);

        // Pane 2: Raw Log Viewer
        rawLogArea.setEditable(false);
        rawLogArea.setWrapText(true);
        rawLogArea.setStyle(
                "-fx-font-family: 'Consolas', 'Courier New', monospace; " +
                "-fx-font-size: 12px; " +
                "-fx-border-color: #30313B; -fx-border-radius: 6; -fx-background-radius: 6;"
        );
        VBox.setVgrow(rawLogArea, Priority.ALWAYS);

        contentStack.getChildren().addAll(structuredSummaryPane, rawLogArea);
        rawLogArea.setVisible(false);

        btnStructuredView.setOnAction(e -> {
            structuredSummaryPane.setVisible(true);
            rawLogArea.setVisible(false);
        });

        btnRawView.setOnAction(e -> {
            structuredSummaryPane.setVisible(false);
            rawLogArea.setVisible(true);
        });

        col.getChildren().addAll(headerRow, new Separator(), contentStack);
        return col;
    }

    private void displayRecord(ActivityRecord rec) {
        this.currentSelectedRecord = rec;

        detailTitle.setText(rec.getTitle());
        detailBadge.setText(rec.getStatus());
        detailBadge.setStyle("-fx-font-size: 11px; -fx-font-weight: 700; -fx-padding: 2 8 2 8; -fx-background-radius: 4; "
                + "-fx-background-color: -color-bg-default; -fx-text-fill: " + rec.getStatusColor() + ";");
        detailMeta.setText(String.format("Executed: %s · Size: %s · Duration: %s", rec.getTimestamp(), rec.getSizeText(), rec.getDuration()));

        // Populate Raw Log
        try {
            if (rec.getRawContent().isEmpty() && rec.getFile().exists()) {
                rec.setRawContent(Files.readString(rec.getFile().toPath()));
            }
            rawLogArea.setText(rec.getRawContent());
        } catch (Exception ex) {
            rawLogArea.setText("Error reading log: " + ex.getMessage());
        }

        // Populate Structured Overview
        structuredSummaryPane.getChildren().clear();

        // Summary Block (no nested card border)
        VBox sumCard = new VBox(8);
        sumCard.setPadding(new Insets(4, 0, 8, 0));
        Label sumTitle = new Label("Operation Outcome & Overview");
        sumTitle.setStyle("-fx-font-size: 13px; -fx-font-weight: 700;");
        sumTitle.getStyleClass().add("card-title");

        Label sumDesc = new Label(rec.getSummary());
        sumDesc.setStyle("-fx-font-size: 13px;");
        sumDesc.getStyleClass().add("text-primary");
        sumDesc.setWrapText(true);

        sumCard.getChildren().addAll(sumTitle, sumDesc);

        // Metrics Deck (clean spacing with 1px divider)
        GridPane grid = new GridPane();
        grid.setHgap(16);
        grid.setVgap(12);

        int colIdx = 0;
        int rowIdx = 0;

        for (Map.Entry<String, String> entry : rec.getMetrics().entrySet()) {
            VBox mBox = new VBox(2);
            mBox.setPadding(new Insets(6, 10, 6, 10));
            Label k = new Label(entry.getKey().toUpperCase());
            k.setStyle("-fx-font-size: 11px; -fx-font-weight: 600; -fx-letter-spacing: 0.5px;");
            k.getStyleClass().add("text-secondary");
            Label v = new Label(entry.getValue());
            v.setStyle("-fx-font-size: 16px; -fx-font-weight: 700;");
            v.getStyleClass().add("text-primary");
            mBox.getChildren().addAll(k, v);

            grid.add(mBox, colIdx, rowIdx);
            GridPane.setHgrow(mBox, Priority.ALWAYS);

            colIdx++;
            if (colIdx >= 3) {
                colIdx = 0;
                rowIdx++;
            }
        }

        // File Location Card (no nested card border)
        VBox fileCard = new VBox(4);
        fileCard.setPadding(new Insets(4, 0, 4, 0));
        Label fileTitle = new Label("AUDIT LOG LOCATION");
        fileTitle.setStyle("-fx-font-size: 11px; -fx-font-weight: 600; -fx-letter-spacing: 0.5px;");
        fileTitle.getStyleClass().add("text-secondary");
        Label filePath = new Label(rec.getFile().getAbsolutePath());
        filePath.setStyle("-fx-font-size: 12px;");
        filePath.getStyleClass().add("text-primary");
        filePath.setWrapText(true);
        fileCard.getChildren().addAll(fileTitle, filePath);

        if (rec.restoreReport != null) {
            var viewReport = new Button("View restore report");
            viewReport.getStyleClass().add("btn-secondary");
            viewReport.setOnAction(event -> showRestoreReport(rec.restoreReport));
            sumCard.getChildren().add(viewReport);
        }
        structuredSummaryPane.getChildren().addAll(sumCard, new Separator(), grid, new Separator(), fileCard);
    }

    private void showRestoreReport(Path report) {
        var dialog = new Dialog<Void>();
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle("Restore report");
        dialog.setResizable(true);
        dialog.getDialogPane().setPrefSize(760, 480);
        dialog.getDialogPane().getStylesheets().setAll(getScene().getStylesheets());
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        var search = new TextField();
        search.setPromptText("Search by filename or message");
        search.setAccessibleText(search.getPromptText());
        HBox.setHgrow(search, Priority.ALWAYS);
        var severity = new ComboBox<>(FXCollections.observableArrayList("All entries", "Successes", "Warnings", "Errors"));
        severity.setAccessibleText("Report severity");
        severity.getSelectionModel().selectFirst();
        var reportLines = FXCollections.<String>observableArrayList();
        var entries = new FilteredList<>(reportLines);
        var results = new ListView<>(entries);
        results.setId("restore-report-entries");
        results.setAccessibleText("Restore report entries");
        results.setPlaceholder(new Label("No matching entries"));
        VBox.setVgrow(results, Priority.ALWAYS);
        var status = new Label("Loading restore report…");
        status.setWrapText(true);
        var location = new Label(report.toString());
        location.setWrapText(true);
        location.setTooltip(new Tooltip(report.toString()));
        var controls = new HBox(8, search, severity);
        controls.setDisable(true);
        dialog.getDialogPane().setContent(new VBox(12, location, controls, results, status));
        Runnable filter = () -> {
            String level = switch (severity.getSelectionModel().getSelectedIndex()) {
                case 1 -> "[SUCCESS] ";
                case 2 -> "[WARN] ";
                case 3 -> "[ERROR] ";
                default -> "";
            };
            String query = search.getText().strip().toLowerCase(Locale.ROOT);
            entries.setPredicate(line -> {
                int timestampEnd = line.indexOf("] [");
                return (level.isEmpty() || (line.startsWith("[") && timestampEnd > 0
                        && line.startsWith(level, timestampEnd + 2)))
                        && line.toLowerCase(Locale.ROOT).contains(query);
            });
        };
        search.textProperty().addListener((observable, oldValue, newValue) -> filter.run());
        severity.valueProperty().addListener((observable, oldValue, newValue) -> filter.run());

        // shortcut: preview the first 4 MiB, use indexed log search if larger reports need in-app filtering.
        int previewLimit = 4 * 1024 * 1024;
        var load = new Task<byte[]>() {
            @Override
            protected byte[] call() throws IOException {
                if (!Files.isRegularFile(report, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Report unavailable");
                try (var stream = Files.newInputStream(report, LinkOption.NOFOLLOW_LINKS)) {
                    return stream.readNBytes(previewLimit + 1);
                }
            }
        };
        load.setOnSucceeded(event -> {
            byte[] bytes = load.getValue();
            boolean truncated = bytes.length > previewLimit;
            String preview = new String(bytes, 0, Math.min(bytes.length, previewLimit), StandardCharsets.UTF_8);
            if (truncated) preview = preview.substring(0, Math.max(0, preview.lastIndexOf('\n')));
            reportLines.setAll(preview.lines().filter(line -> !line.isBlank()).toList());
            controls.setDisable(false);
            status.setText(truncated ? "Showing the first 4 MiB. The full report is saved at the path above." : "");
        });
        load.setOnFailed(event -> status.setText("The report is unavailable. Check whether the output was moved or deleted."));
        dialog.setOnHidden(event -> load.cancel());
        dialog.show();
        Thread.ofVirtual().name("restore-report-reader").start(load);
    }

    private void loadActivityHistory() {
        masterList.clear();

        // 1. Load structured records from persistent OperationHistoryService
        com.takeoutfix.shared.history.OperationHistoryService historyService =
                new com.takeoutfix.shared.history.OperationHistoryService();
        List<com.takeoutfix.shared.history.OperationHistoryService.OperationRecord> opRecords =
                historyService.loadRecords();
        for (var op : opRecords) {
            masterList.add(mapOpRecordToActivity(op, historyService.getHistoryFile()));
        }

        // 2. Discover independent .log and .txt files (excluding .json database files)
        List<File> logFiles = new ArrayList<>();

        Path dotLogs = Paths.get(System.getProperty("user.home"), ".takeoutfix", "logs");
        if (Files.exists(dotLogs)) {
            File[] files = dotLogs.toFile().listFiles((dir, name) ->
                    name.endsWith(".log") || name.endsWith(".txt"));
            if (files != null) logFiles.addAll(List.of(files));
        }

        Path takeoutLogs = Paths.get(System.getProperty("user.home"), "TakeoutFix", "logs");
        if (Files.exists(takeoutLogs)) {
            File[] files = takeoutLogs.toFile().listFiles((dir, name) ->
                    name.endsWith(".log") || name.endsWith(".txt"));
            if (files != null) logFiles.addAll(List.of(files));
        }

        Path qManifest = Paths.get(System.getProperty("user.home"), "TakeoutFix", "quarantine", "quarantine_manifest.json");
        if (Files.exists(qManifest)) {
            logFiles.add(qManifest.toFile());
        }

        logFiles.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (File f : logFiles) {
            masterList.add(parseFileToRecord(f));
        }

        int totalCount = masterList.size();
        int successCount = 0;
        int reviewCount = 0;
        long totalDataBytes = 0;

        for (ActivityRecord rec : masterList) {
            if ("Completed".equalsIgnoreCase(rec.getStatus())) {
                successCount++;
            } else if ("Needs Review".equalsIgnoreCase(rec.getStatus()) || "Failed".equalsIgnoreCase(rec.getStatus())) {
                reviewCount++;
            }
            totalDataBytes += rec.getBytes();
        }

        kpiTotal.setText(String.valueOf(totalCount));
        kpiDataProcessed.setText(formatDataSize(totalDataBytes));
        kpiSuccess.setText(String.valueOf(successCount));
        kpiReview.setText(String.valueOf(reviewCount));

        refreshCategoryFilters();
        applyFilter();

        if (!filteredList.isEmpty()) {
            recordListView.getSelectionModel().select(0);
        } else {
            clearDetailPanel();
        }
    }

    private void clearDetailPanel() {
        this.currentSelectedRecord = null;
        detailTitle.setText("No operation selected");
        detailBadge.setText("");
        detailMeta.setText("Select an activity on the left or run a tool to inspect structured metrics and logs.");
        structuredSummaryPane.getChildren().clear();
        rawLogArea.clear();

        VBox emptyCard = new VBox(8);
        emptyCard.setAlignment(Pos.CENTER);
        emptyCard.getStyleClass().add("inner-container");
        emptyCard.setStyle("-fx-background-radius: 8; -fx-padding: 30; -fx-border-radius: 8;");
        Label emptyTitle = new Label("No activity yet");
        emptyTitle.setStyle("-fx-font-size: 14px; -fx-font-weight: 700;");
        emptyTitle.getStyleClass().add("empty-state-title");
        Label emptyDesc = new Label("Your restoration activity and logs will appear here.");
        emptyDesc.setWrapText(true);
        emptyDesc.setStyle("-fx-font-size: 12px; -fx-text-alignment: center;");
        emptyCard.getChildren().addAll(emptyTitle, emptyDesc);
        structuredSummaryPane.getChildren().add(emptyCard);
    }

    private ActivityRecord mapOpRecordToActivity(com.takeoutfix.shared.history.OperationHistoryService.OperationRecord op, File auditFile) {
        String type = op.operationType() != null ? op.operationType() : "Operation";
        String cat = "RESTORE";
        String lower = type.toLowerCase(Locale.ROOT);
        if (lower.contains("dedup") || lower.contains("duplicate") || lower.contains("quarantine")) {
            cat = "DEDUP";
        } else if (lower.contains("meta") || lower.contains("sync")) {
            cat = "METASYNC";
        } else if (lower.contains("vault") || lower.contains("encrypt")) {
            cat = "VAULT";
        }

        String status = "Completed";
        String statusColor = "-color-success-fg";
        if ("FAILED".equalsIgnoreCase(op.status())) {
            status = "Failed";
            statusColor = "-color-danger-fg";
        } else if ("NEEDS_REVIEW".equalsIgnoreCase(op.status()) || "CANCELLED".equalsIgnoreCase(op.status())) {
            status = "Needs Review";
            statusColor = "-color-warning-fg";
        }

        String summary = (op.summary() != null && !op.summary().isBlank()) ? op.summary() : "No summary was recorded.";
        String timestamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .withZone(ZoneId.systemDefault())
                .format(op.startedAt());

        String durationText = OperationHistoryService.formatDuration(op.startedAt(), op.completedAt());
        long bytes = Math.max(0, op.bytesProcessed());
        String sizeText = bytes == 0 && op.itemsProcessed() > 0 ? "Not recorded" : formatDataSize(bytes);

        ActivityRecord rec = new ActivityRecord(
                op.id(), cat, type, status, statusColor, summary, timestamp, durationText, sizeText, bytes, auditFile
        );
        if (op.restoreLogPath() != null && !op.restoreLogPath().isBlank()) {
            try {
                Path report = Path.of(op.restoreLogPath());
                if (report.isAbsolute() && report.getFileName() != null
                        && report.getFileName().toString().matches("restoration_log-[0-9a-fA-F-]{36}\\.log")) {
                    rec.restoreReport = report;
                }
            } catch (InvalidPathException invalid) {
                System.err.println("Invalid restore report path in activity history");
            }
        }

        rec.getMetrics().put("Items Processed", String.valueOf(op.itemsProcessed()));
        rec.getMetrics().put("Data Processed", sizeText);
        rec.getMetrics().put("Duration", durationText);
        rec.getMetrics().put("Started At", timestamp);
        rec.getMetrics().put("Status", status);

        rec.setRawContent(new JSONObject()
                .put("id", op.id())
                .put("operation", type)
                .put("status", op.status())
                .put("startedAt", op.startedAt().toString())
                .put("completedAt", op.completedAt().toString())
                .put("itemsProcessed", op.itemsProcessed())
                .put("bytesProcessed", op.bytesProcessed())
                .put("summary", summary)
                .toString(2));

        return rec;
    }

    private static String formatDataSize(long bytes) {
        if (bytes <= 0) return "0 B";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024 * 1024 * 1024) return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
        return String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private ActivityRecord parseFileToRecord(File f) {
        String name = f.getName().toLowerCase();
        String cat = "RESTORE";
        String title = "Google Photos Restore";
        String status = "Log only";
        String statusColor = "-color-fg-muted";
        String summary = "This log has no structured restoration result.";
        String duration = "Unknown";
        String sizeText = String.format("%.1f KB", f.length() / 1024.0);
        String dateText = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(f.lastModified()));

        if (name.contains("quarantine") || name.contains("dedup")) {
            cat = "DEDUP";
            title = "Duplicate Scan & Quarantine";
        } else if (name.contains("metasync") || name.contains("sync")) {
            cat = "METASYNC";
            title = "Metadata Synchronization";
        } else if (name.contains("vault") || name.contains("verify") || name.contains("audit")) {
            cat = "VAULT";
            title = "PhotoVault Verification";
        }

        Map<String, String> metrics = new LinkedHashMap<>();
        metrics.put("Log file size", sizeText);
        try (var lines = Files.lines(f.toPath())) {
            long warnings = lines.map(line -> line.toLowerCase(Locale.ROOT))
                    .filter(line -> line.startsWith("error:") || line.startsWith("[error]") || line.startsWith("failed:"))
                    .count();
            if (warnings > 0) {
                status = "Needs Review";
                statusColor = "-color-warning-fg";
                metrics.put("Error lines", String.valueOf(warnings));
            }
        } catch (java.io.IOException | java.io.UncheckedIOException ex) {
            summary = "The log could not be read.";
        }

        ActivityRecord rec = new ActivityRecord(f.getName(), cat, title, status, statusColor,
                summary, dateText, duration, "Not recorded", f);
        rec.getMetrics().putAll(metrics);
        return rec;
    }

    private void copyCurrentLog() {
        String text = rawLogArea.getText();
        if (text != null && !text.isEmpty()) {
            Clipboard clipboard = Clipboard.getSystemClipboard();
            ClipboardContent content = new ClipboardContent();
            content.putString(text);
            clipboard.setContent(content);

            btnCopyLog.setText("Copied!");
            new Thread(() -> {
                try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
                Platform.runLater(() -> btnCopyLog.setText("Copy Log"));
            }).start();
        }
    }

    private void exportCurrentRecord() {
        if (currentSelectedRecord == null) return;
        FileChooser fc = new FileChooser();
        fc.setTitle("Export Operation Report");
        fc.setInitialFileName(currentSelectedRecord.getId() + "_Report.txt");
        File target = fc.showSaveDialog(null);
        if (target != null) {
            try {
                writeReport(target.toPath(), currentSelectedRecord);
                Alert alert = new Alert(Alert.AlertType.INFORMATION, "Report exported successfully to:\n" + target.getAbsolutePath(), ButtonType.OK);
                alert.show();
            } catch (Exception ex) {
                Alert alert = new Alert(Alert.AlertType.ERROR, "Failed to export report: " + ex.getMessage(), ButtonType.OK);
                alert.show();
            }
        }
    }

    private static void writeReport(Path target, ActivityRecord record) throws IOException {
        var report = new StringBuilder("""
                TakeoutFix Operation Report

                """);
        report.append("Title: ").append(record.getTitle()).append('\n');
        report.append("Status: ").append(record.getStatus()).append('\n');
        report.append("Timestamp: ").append(record.getTimestamp()).append('\n');
        report.append("Summary: ").append(record.getSummary()).append('\n');
        report.append("Source log: ").append(record.getFile().getAbsolutePath()).append('\n');
        report.append("\nMetrics\n");
        record.getMetrics().forEach((name, value) -> report.append(name).append(": ").append(value).append('\n'));
        report.append("\nRaw log\n").append(record.getRawContent()).append('\n');
        Files.writeString(target, report);
    }

    private void openLogsDirectory() {
        Path dotLogs = Paths.get(System.getProperty("user.home"), ".takeoutfix", "logs");
        Path takeoutLogs = Paths.get(System.getProperty("user.home"), "TakeoutFix", "logs");

        Path target = Files.exists(takeoutLogs) ? takeoutLogs : (Files.exists(dotLogs) ? dotLogs : Paths.get(System.getProperty("user.home"), "TakeoutFix"));
        try {
            if (!Files.exists(target)) {
                Files.createDirectories(target);
            }
            Desktop.getDesktop().open(target.toFile());
        } catch (Exception ex) {
            Alert alert = new Alert(Alert.AlertType.ERROR, "Unable to open folder: " + ex.getMessage(), ButtonType.OK);
            alert.show();
        }
    }
}

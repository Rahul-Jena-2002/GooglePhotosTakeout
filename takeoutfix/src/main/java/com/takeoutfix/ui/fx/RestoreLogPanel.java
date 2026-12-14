package com.takeoutfix.ui.fx;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyIntegerProperty;
import javafx.beans.property.ReadOnlyIntegerWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import java.io.File;
import java.nio.file.Files;
import java.util.regex.Pattern;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;

final class RestoreLogPanel extends VBox {
    private final Stage stage;
    private final BiConsumer<String, String> showAlert;

    // Logs & Diagnostics Model
    static final class LogEntry {
        private static final Pattern LINE_BREAK = Pattern.compile("\\R");
        final String timestamp;
        final String level;
        final String message;

        LogEntry(String level, String message) {
            this.timestamp = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
            this.level = level;
            this.message = LINE_BREAK.matcher(String.valueOf(message)).replaceAll(" ");
        }

        @Override
        public String toString() {
            return String.format("[%s] [%s] %s", timestamp, level, message);
        }
    }

    private final List<LogEntry> allLogs = new ArrayList<>();
    private final ObservableList<LogEntry> filteredLogs = FXCollections.observableArrayList();
    private final ListView<LogEntry> logListView = new ListView<>(filteredLogs);
    private final VBox logEmptyStateBox = new VBox(8);

    private String currentLogFilter = "ALL";
    private String searchQuery = "";
    private int successCount;
    private final ReadOnlyIntegerWrapper warningCount = new ReadOnlyIntegerWrapper();
    private final ReadOnlyIntegerWrapper errorCount = new ReadOnlyIntegerWrapper();
    private final TextField logSearchField = new TextField();
    private final Button tabAll = new Button("All (0)");
    private final Button tabRestored = new Button("Success (0)");
    private final Button tabNeedsReview = new Button("Warnings (0)");
    private final Button tabFailed = new Button("Errors (0)");
    private final Button tabIssues = new Button("Issues (0)");

    RestoreLogPanel(Stage stage, BiConsumer<String, String> showAlert) {
        super(6);
        this.stage = stage;
        this.showAlert = showAlert;
        getStyleClass().add("glass-card");
        ContinuousCorners.apply(this);
        setStyle("-fx-background-radius: 8; -fx-border-radius: 8; -fx-border-width: 1; -fx-padding: 8 12 8 12;");

        FlowPane topRow = new FlowPane(8, 8);
        topRow.setAlignment(Pos.CENTER_LEFT);

        HBox filterTabs = new HBox(4);
        filterTabs.setAlignment(Pos.CENTER_LEFT);

        tabAll.setOnAction(e -> setLogFilter("ALL"));
        tabRestored.setOnAction(e -> setLogFilter("RESTORED"));
        tabNeedsReview.setOnAction(e -> setLogFilter("NEEDS_REVIEW"));
        tabFailed.setOnAction(e -> setLogFilter("FAILED"));
        tabIssues.setOnAction(e -> setLogFilter("ISSUES"));

        filterTabs.getChildren().addAll(tabAll, tabRestored, tabNeedsReview, tabFailed, tabIssues);

        logSearchField.setPromptText("Filter logs...");
        logSearchField.getStyleClass().add("text-field");
        logSearchField.setStyle("-fx-font-size: 12.5px; -fx-pref-height: 28px; -fx-pref-width: 150px;");
        logSearchField.textProperty().addListener((obs, oldV, newV) -> applyLogFilter());

        Button btnExport = new Button("Export");
        btnExport.getStyleClass().add("btn-ghost");
        btnExport.setGraphic(UiIcons.createSvgIcon(UiIcons.DOWNLOAD, 12, "currentColor"));
        btnExport.setStyle("-fx-font-size: 12.5px; -fx-font-weight: 500; -fx-padding: 4 8 4 8; -fx-cursor: hand;");
        btnExport.setOnAction(e -> exportLogsToFile());

        Button btnCopy = new Button("Copy");
        btnCopy.getStyleClass().add("btn-ghost");
        btnCopy.setGraphic(UiIcons.createSvgIcon(UiIcons.COPY, 12, "currentColor"));
        btnCopy.setStyle("-fx-font-size: 12.5px; -fx-font-weight: 500; -fx-padding: 4 8 4 8; -fx-cursor: hand;");
        btnCopy.setOnAction(e -> copyLogsToClipboard());

        Button btnClear = new Button("Clear");
        btnClear.getStyleClass().add("btn-ghost");
        btnClear.setGraphic(UiIcons.createSvgIcon(UiIcons.TRASH, 12, "currentColor"));
        btnClear.setStyle("-fx-font-size: 12.5px; -fx-font-weight: 500; -fx-padding: 4 8 4 8; -fx-cursor: hand;");
        btnClear.setOnAction(e -> clearLogs());

        topRow.getChildren().addAll(filterTabs, logSearchField, btnExport, btnCopy, btnClear);

        logEmptyStateBox.getStyleClass().add("empty-state-box");
        logEmptyStateBox.setStyle("-fx-background-radius: 6; -fx-border-radius: 6; -fx-border-width: 1; -fx-padding: 18 16 18 16; -fx-alignment: center;");

        Label emptyTitle = new Label("No restoration activity yet");
        emptyTitle.getStyleClass().add("empty-state-title");
        emptyTitle.setStyle("-fx-font-size: 14.5px; -fx-font-weight: 600;");

        Label emptySub = new Label("Run a scan or restore to see activity here.");
        emptySub.getStyleClass().add("empty-state-sub");
        emptySub.setStyle("-fx-font-size: 13px; -fx-text-alignment: center;");

        logEmptyStateBox.getChildren().addAll(emptyTitle, emptySub);

        logListView.getStyleClass().add("list-view");
        logListView.setAccessibleText("Restoration activity");
        logListView.setPlaceholder(new Label("No activity matches these filters."));
        logListView.setStyle("-fx-border-radius: 6; -fx-background-radius: 6;");
        logListView.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(LogEntry item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                    setAccessibleText(null);
                } else {
                    HBox row = new HBox(10);
                    row.setAlignment(Pos.CENTER_LEFT);

                    Label timeLabel = new Label(item.timestamp);
                    timeLabel.getStyleClass().add("timestamp");

                    Label badge = new Label(item.level.toUpperCase());
                    badge.getStyleClass().add("log-badge");
                    if ("SUCCESS".equalsIgnoreCase(item.level)) {
                        badge.getStyleClass().add("log-badge-success");
                    } else if ("ERROR".equalsIgnoreCase(item.level)) {
                        badge.getStyleClass().add("log-badge-error");
                    } else if ("WARN".equalsIgnoreCase(item.level)) {
                        badge.getStyleClass().add("log-badge-warn");
                    } else {
                        badge.getStyleClass().add("log-badge-info");
                    }

                    Label msgLabel = new Label(item.message);
                    msgLabel.getStyleClass().addAll("log-entry", "text-primary");
                    msgLabel.setWrapText(true);
                    HBox.setHgrow(msgLabel, Priority.ALWAYS);

                    row.getChildren().addAll(timeLabel, badge, msgLabel);
                    setGraphic(row);
                    setText(null);
                    setAccessibleText(item.toString());
                }
            }
        });

        VBox.setVgrow(logListView, Priority.ALWAYS);
        VBox.setVgrow(logEmptyStateBox, Priority.ALWAYS);

        StackPane contentStack = new StackPane(logEmptyStateBox, logListView);
        contentStack.setPrefHeight(160);
        contentStack.setMinHeight(80);
        VBox.setVgrow(contentStack, Priority.ALWAYS);

        Label privacy = new Label("Copied and exported logs may include file names and dates. Review them before sharing.");
        privacy.setWrapText(true);
        privacy.getStyleClass().add("empty-state-sub");
        getChildren().addAll(topRow, contentStack, privacy);
        setLogFilter("ALL");
    }

    private void updateLogViewVisibility() {
        boolean hasLogs = !allLogs.isEmpty();
        logEmptyStateBox.setVisible(!hasLogs);
        logEmptyStateBox.setManaged(!hasLogs);
        logListView.setVisible(hasLogs);
        logListView.setManaged(hasLogs);
    }

    private void styleTabButton(Button btn, boolean active) {
        btn.getStyleClass().removeAll("log-tab-btn-active");
        if (!btn.getStyleClass().contains("log-tab-btn")) {
            btn.getStyleClass().add("log-tab-btn");
        }
        if (active) {
            btn.getStyleClass().add("log-tab-btn-active");
        }
        btn.setStyle("");
    }

    void showIssues() {
        logSearchField.clear();
        setLogFilter("ISSUES");
    }

    private void setLogFilter(String filterKey) {
        this.currentLogFilter = filterKey;
        styleTabButton(tabAll, "ALL".equals(filterKey));
        styleTabButton(tabRestored, "RESTORED".equals(filterKey));
        styleTabButton(tabNeedsReview, "NEEDS_REVIEW".equals(filterKey));
        styleTabButton(tabFailed, "FAILED".equals(filterKey));
        styleTabButton(tabIssues, "ISSUES".equals(filterKey));
        applyLogFilter();
    }

    private void applyLogFilter() {
        searchQuery = logSearchField.getText() == null ? "" : logSearchField.getText().trim().toLowerCase(Locale.ROOT);
        filteredLogs.setAll(allLogs.stream().filter(this::matchesFilter).toList());
        updateLogViewVisibility();
    }

    private boolean matchesFilter(LogEntry entry) {
        boolean matchesCategory = switch (currentLogFilter) {
            case "RESTORED" -> "SUCCESS".equals(entry.level);
            case "NEEDS_REVIEW" -> "WARN".equals(entry.level);
            case "FAILED" -> "ERROR".equals(entry.level);
            case "ISSUES" -> "WARN".equals(entry.level) || "ERROR".equals(entry.level);
            default -> true;
        };
        return matchesCategory && (searchQuery.isEmpty() || entry.message.toLowerCase(Locale.ROOT).contains(searchQuery));
    }

    ReadOnlyIntegerProperty warningCountProperty() {
        return warningCount.getReadOnlyProperty();
    }

    ReadOnlyIntegerProperty errorCountProperty() {
        return errorCount.getReadOnlyProperty();
    }

    void appendLog(String level, String message) {
        Platform.runLater(() -> {
            LogEntry entry = new LogEntry(level.toUpperCase(Locale.ROOT), message);
            allLogs.add(entry);
            if (matchesFilter(entry)) {
                filteredLogs.add(entry);
                logListView.scrollTo(filteredLogs.size() - 1);
            }
            switch (entry.level) {
                case "SUCCESS" -> successCount++;
                case "WARN" -> warningCount.set(warningCount.get() + 1);
                case "ERROR" -> errorCount.set(errorCount.get() + 1);
            }
            updateCounts();
            updateLogViewVisibility();
        });
    }

    private void copyLogsToClipboard() {
        StringBuilder sb = new StringBuilder();
        for (LogEntry e : allLogs) {
            sb.append(e.toString()).append("\n");
        }
        Clipboard clipboard = Clipboard.getSystemClipboard();
        ClipboardContent content = new ClipboardContent();
        content.putString(sb.toString());
        if (clipboard.setContent(content)) {
            appendLog("INFO", "Copied " + allLogs.size() + " log entries to the clipboard.");
        } else {
            showAlert.accept("Could not copy logs", "Try again or export the logs to a file.");
        }
    }

    private void exportLogsToFile() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export Diagnostic Logs");
        chooser.setInitialFileName("takeoutfix-restore-log.txt");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Text Log (*.txt)", "*.txt"));
        File file = chooser.showSaveDialog(stage);
        if (file != null) {
            try (var writer = Files.newBufferedWriter(file.toPath())) {
                for (LogEntry entry : allLogs) {
                    writer.write(entry.toString());
                    writer.newLine();
                }
            } catch (Exception ex) {
                showAlert.accept("Could not export logs", "Choose a writable folder and check the available space.");
                return;
            }
            appendLog("INFO", "Exported the restore log.");
        }
    }

    private void clearLogs() {
        allLogs.clear();
        filteredLogs.clear();
        successCount = 0;
        warningCount.set(0);
        errorCount.set(0);
        updateCounts();
        updateLogViewVisibility();
    }

    private void updateCounts() {
        tabAll.setText("All (" + allLogs.size() + ")");
        tabRestored.setText("Success (" + successCount + ")");
        tabNeedsReview.setText("Warnings (" + warningCount.get() + ")");
        tabFailed.setText("Errors (" + errorCount.get() + ")");
        tabIssues.setText("Issues (" + (warningCount.get() + errorCount.get()) + ")");
    }
}

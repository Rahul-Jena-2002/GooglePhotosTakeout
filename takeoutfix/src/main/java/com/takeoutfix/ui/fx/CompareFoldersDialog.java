package com.takeoutfix.ui.fx;

import com.takeoutfix.compare.ArchiveCompareService;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;

final class CompareFoldersDialog extends Stage {
    private record OutcomeFilter(String label, ArchiveCompareService.Outcome outcome) {
        @Override
        public String toString() { return label; }
    }

    private final SimpleObjectProperty<File> original = new SimpleObjectProperty<>();
    private final SimpleObjectProperty<File> backup = new SimpleObjectProperty<>();
    private final SimpleBooleanProperty comparing = new SimpleBooleanProperty();
    private final Label status = new Label();
    private final Label identical = new Label();
    private final Label missing = new Label();
    private final Label extra = new Label();
    private final Label changed = new Label();
    private final FlowPane summary = new FlowPane(16, 8, identical, missing, extra, changed);
    private final ObservableList<ArchiveCompareService.Difference> differences = FXCollections.observableArrayList();
    private final FilteredList<ArchiveCompareService.Difference> visibleDifferences = new FilteredList<>(differences);
    private final ListView<ArchiveCompareService.Difference> results = new ListView<>(visibleDifferences);
    private final ChoiceBox<OutcomeFilter> filter = new ChoiceBox<>(FXCollections.observableArrayList(
            new OutcomeFilter("All differences", null),
            new OutcomeFilter("Missing from backup", ArchiveCompareService.Outcome.ORIGINAL_ONLY),
            new OutcomeFilter("Only in backup", ArchiveCompareService.Outcome.BACKUP_ONLY),
            new OutcomeFilter("Contents differ", ArchiveCompareService.Outcome.DIFFERENT)));
    private Task<ArchiveCompareService.Result> task;

    CompareFoldersDialog(Window owner) {
        initOwner(owner);
        initModality(Modality.WINDOW_MODAL);
        setTitle("Compare folders");
        setMinWidth(460);
        setMinHeight(300);
        if (owner instanceof Stage stage) getIcons().setAll(stage.getIcons());

        var title = new Label("Compare folders");
        title.getStyleClass().add("page-title");
        title.setWrapText(true);
        var description = new Label("Find missing, extra, or changed photos and videos. The comparison leaves both folders untouched.");
        description.getStyleClass().add("page-description");
        description.setWrapText(true);
        status.getStyleClass().add("text-secondary");
        status.setWrapText(true);
        status.visibleProperty().bind(status.textProperty().isNotEmpty());
        status.managedProperty().bind(status.visibleProperty());
        summary.getStyleClass().addAll("inner-container", "comparison-summary");
        summary.setPadding(new Insets(12));
        summary.setVisible(false);
        summary.managedProperty().bind(summary.visibleProperty());
        results.setAccessibleText("Differences between folders");
        results.setPlaceholder(new Label("No files match this filter."));
        results.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(ArchiveCompareService.Difference difference, boolean empty) {
                super.updateItem(difference, empty);
                if (empty || difference == null) {
                    setText(null);
                    setTooltip(null);
                    return;
                }
                String outcome = switch (difference.outcome()) {
                    case ORIGINAL_ONLY -> "Missing from backup";
                    case BACKUP_ONLY -> "Only in backup";
                    case DIFFERENT -> "Contents differ";
                };
                String path = difference.path().toString();
                setText(outcome + ": " + path);
                setTooltip(new Tooltip(path));
            }
        });
        results.setVisible(false);
        results.managedProperty().bind(results.visibleProperty());
        VBox.setVgrow(results, Priority.ALWAYS);

        var filterLabel = new Label("Show");
        filterLabel.setLabelFor(filter);
        filter.setAccessibleText("Filter folder differences");
        filter.getSelectionModel().selectFirst();
        filter.valueProperty().addListener((observable, previous, selected) ->
                visibleDifferences.setPredicate(difference -> selected == null || selected.outcome() == null
                        || difference.outcome() == selected.outcome()));
        var filters = new HBox(8, filterLabel, filter);
        filters.setAlignment(Pos.CENTER_LEFT);
        filters.visibleProperty().bind(results.visibleProperty());
        filters.managedProperty().bind(filters.visibleProperty());

        var compare = new Button();
        compare.textProperty().bind(Bindings.when(comparing).then("Comparing…").otherwise("Compare"));
        compare.getStyleClass().add("btn-primary");
        compare.disableProperty().bind(original.isNull().or(backup.isNull()).or(comparing));
        compare.setOnAction(event -> startComparison());
        var close = new Button("Close");
        close.getStyleClass().add("btn-secondary");
        close.setOnAction(event -> close());
        close.setCancelButton(true);
        var actions = new HBox(8, close, compare);
        actions.setAlignment(Pos.CENTER_RIGHT);

        var content = new VBox(12, new VBox(4, title, description),
                folderRow("Original folder", original), folderRow("Backup folder", backup),
                status, summary, filters, results, actions);
        content.setPadding(new Insets(24));
        var scene = new Scene(content, 640, 340);
        scene.getStylesheets().setAll(owner.getScene().getStylesheets());
        scene.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ESCAPE) close();
        });
        setScene(scene);
        setOnHidden(event -> {
            if (task != null) task.cancel(true);
        });
    }

    private VBox folderRow(String label, SimpleObjectProperty<File> selection) {
        var caption = new Label(label);
        caption.getStyleClass().add("card-title");
        var path = new Label();
        path.textProperty().bind(Bindings.createStringBinding(() -> {
            var folder = selection.get();
            return folder == null ? "No folder selected" : folder.getPath();
        }, selection));
        selection.addListener((observable, previous, folder) ->
                path.setTooltip(folder == null ? null : new Tooltip(folder.getPath())));
        path.getStyleClass().add("text-secondary");
        path.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        path.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(path, Priority.ALWAYS);
        var choose = new Button("Choose folder");
        choose.setAccessibleText("Choose " + label.toLowerCase(java.util.Locale.ROOT));
        choose.getStyleClass().add("btn-secondary");
        choose.setGraphic(UiIcons.createSvgIcon(UiIcons.FOLDER, 14, "currentColor"));
        choose.setMinWidth(Region.USE_PREF_SIZE);
        choose.disableProperty().bind(comparing);
        choose.setOnAction(event -> {
            var chooser = new DirectoryChooser();
            chooser.setTitle("Choose " + label.toLowerCase(java.util.Locale.ROOT));
            File folder = chooser.showDialog(this);
            if (folder == null) return;
            selection.set(folder);
            summary.setVisible(false);
            results.setVisible(false);
            status.setText("");
        });
        var row = new HBox(12, path, choose);
        row.setAlignment(Pos.CENTER_LEFT);
        var field = new VBox(4, caption, row);
        field.getStyleClass().add("inner-container");
        field.setPadding(new Insets(12));
        return field;
    }

    private void startComparison() {
        File source = original.get();
        File copy = backup.get();
        comparing.set(true);
        summary.setVisible(false);
        results.setVisible(false);
        status.setText("Comparing photos and videos…");
        task = new Task<>() {
            @Override
            protected ArchiveCompareService.Result call() throws Exception {
                return new ArchiveCompareService().compare(source, copy);
            }
        };
        task.setOnSucceeded(event -> {
            var result = task.getValue();
            int missingCount = 0;
            int extraCount = 0;
            int changedCount = 0;
            for (var difference : result.differences()) {
                switch (difference.outcome()) {
                    case ORIGINAL_ONLY -> missingCount++;
                    case BACKUP_ONLY -> extraCount++;
                    case DIFFERENT -> changedCount++;
                }
            }
            identical.setText("Identical: " + result.identical());
            missing.setText("Missing: " + missingCount);
            extra.setText("Extra: " + extraCount);
            changed.setText("Changed: " + changedCount);
            boolean hasDifferences = !result.differences().isEmpty();
            boolean hasMedia = result.identical() > 0 || hasDifferences;
            if (!hasMedia) {
                status.setText("No supported photos or videos found in either folder.");
            } else if (hasDifferences) {
                status.setText("Comparison complete. Review the differences below.");
            } else {
                status.setText("All supported photos and videos match.");
            }
            summary.setVisible(hasMedia);
            filter.getSelectionModel().selectFirst();
            differences.setAll(result.differences());
            results.setVisible(hasDifferences);
            if (results.isVisible() && getHeight() < 520) setHeight(520);
            comparing.set(false);
        });
        task.setOnFailed(event -> {
            status.setText("Could not compare these folders. Check that they are readable and contain no linked folders, then try again.");
            comparing.set(false);
        });
        Thread worker = new Thread(task, "takeoutfix-folder-comparison");
        worker.setDaemon(true);
        worker.start();
    }
}

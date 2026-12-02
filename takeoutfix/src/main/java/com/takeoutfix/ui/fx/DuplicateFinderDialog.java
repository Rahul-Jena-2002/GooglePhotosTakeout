package com.takeoutfix.ui.fx;

import com.takeoutfix.restore.infrastructure.MediaScanner;
import com.takeoutfix.duplicates.DuplicateScanService;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only duplicate scan in a separate window. */
public final class DuplicateFinderDialog extends Stage {
    private Task<List<List<Path>>> scan;

    public DuplicateFinderDialog(Window owner) {
        initOwner(owner);
        initModality(Modality.WINDOW_MODAL);
        setTitle("Find duplicates");
        setMinWidth(460);
        setMinHeight(250);
        if (owner instanceof Stage stage) getIcons().setAll(stage.getIcons());

        Label title = new Label("Find exact copies");
        title.getStyleClass().add("page-title");
        Label status = new Label("Choose a folder to find photos and videos with identical contents.");
        status.getStyleClass().add("text-secondary");
        status.setWrapText(true);
        status.setMaxWidth(Double.MAX_VALUE);

        var progress = new ProgressIndicator();
        progress.setAccessibleText("Scanning for duplicates");
        progress.setMaxSize(24, 24);
        progress.setVisible(false);
        var scanStatus = new HBox(12, status, progress);
        scanStatus.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(status, Priority.ALWAYS);
        scanStatus.getStyleClass().add("inner-container");
        scanStatus.setPadding(new Insets(12));

        ListView<String> results = new ListView<>();
        results.setAccessibleText("Duplicate groups");
        results.setVisible(false);
        VBox.setVgrow(results, Priority.ALWAYS);

        Button choose = new Button("Choose folder");
        choose.getStyleClass().add("btn-primary");
        choose.setGraphic(UiIcons.createSvgIcon(UiIcons.FOLDER, 14, "currentColor"));
        Button close = new Button("Close");
        close.getStyleClass().add("btn-secondary");
        close.setCancelButton(true);
        close.setOnAction(event -> close());
        HBox actions = new HBox(8, close, choose);
        actions.setAlignment(Pos.CENTER_RIGHT);

        choose.setOnAction(event -> {
            DirectoryChooser chooser = new DirectoryChooser();
            chooser.setTitle("Choose a folder to scan");
            File folder = chooser.showDialog(this);
            if (folder == null) return;

            results.getItems().clear();
            results.setVisible(false);
            choose.setDisable(true);
            progress.setVisible(!Boolean.getBoolean("takeoutfix.reduceMotion"));
            status.setText("Scanning " + folder.getName() + "…");
            scan = new Task<>() {
                @Override
                protected List<List<Path>> call() throws IOException, InterruptedException {
                    return findDuplicates(folder);
                }
            };
            scan.setOnSucceeded(done -> {
                var groups = scan.getValue();
                status.setText(groups.isEmpty() ? "No exact duplicates found."
                        : groups.size() == 1 ? "1 group of exact duplicates found."
                        : groups.size() + " groups of exact duplicates found.");
                int group = 0;
                for (var paths : groups) {
                    results.getItems().add("Group " + ++group);
                    paths.forEach(path -> results.getItems().add("    " + folder.toPath().relativize(path)));
                }
                results.setVisible(!groups.isEmpty());
                progress.setVisible(false);
                choose.setDisable(false);
            });
            scan.setOnFailed(failed -> {
                status.setText("Could not scan this folder. Check that it and its files are readable, then try again.");
                progress.setVisible(false);
                choose.setDisable(false);
            });
            Thread worker = new Thread(scan, "duplicate-folder-scan");
            worker.setDaemon(true);
            worker.start();
        });

        var subtitle = new Label("The scan leaves your files untouched.");
        subtitle.getStyleClass().add("page-description");
        VBox content = new VBox(16, new VBox(4, title, subtitle), scanStatus, results, actions);
        VBox.setVgrow(content, Priority.ALWAYS);
        VBox root = new VBox(content);
        root.setPadding(new Insets(24));
        Scene scene = new Scene(root, 620, 380);
        scene.getStylesheets().setAll(owner.getScene().getStylesheets());
        scene.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ESCAPE) close();
        });
        setScene(scene);
        setOnShown(event -> choose.requestFocus());
        setOnHidden(event -> {
            if (scan != null) scan.cancel(true);
        });
    }

    static List<List<Path>> findDuplicates(File folder) throws IOException, InterruptedException {
        return DuplicateScanService.findDuplicates(folder);
    }
}

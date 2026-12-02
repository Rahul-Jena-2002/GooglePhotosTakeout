package com.takeoutfix.ui.fx;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/** Launches the tools included with TakeoutFix. */
public final class PluginsView extends VBox {
    public PluginsView(Window owner) {
        setPadding(new Insets(24));
        getStyleClass().add("workspace-view");

        var title = new Label("Plugins");
        title.getStyleClass().addAll("page-title", "plugin-heading");
        var intro = new Label("Review photo and video folders on this computer. Both tools leave your files untouched.");
        intro.getStyleClass().add("page-description");
        intro.setWrapText(true);

        var heading = new VBox(4, title, intro);
        var tools = new VBox(12,
                toolRow(UiIcons.COPY, "Duplicate Finder", "Group photos and videos with identical contents.", "Find duplicates",
                        () -> new DuplicateFinderDialog(owner).show()),
                toolRow(UiIcons.DIFF, "Compare Folders", "Find missing, extra, or changed files in a backup.", "Compare folders",
                        () -> new CompareFoldersDialog(owner).show()));

        var content = new VBox(16, heading, tools);
        content.getStyleClass().add("plugin-content");
        content.setMaxWidth(820);
        var centered = new StackPane(content);
        centered.setAlignment(Pos.TOP_CENTER);
        var scroll = new ScrollPane(centered);
        scroll.getStyleClass().add("plugins-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        getChildren().add(scroll);
    }

    private HBox toolRow(String icon, String title, String summary, String action, Runnable open) {
        var name = new Label(title);
        name.getStyleClass().add("card-title");
        var description = new Label(summary);
        description.getStyleClass().add("text-secondary");
        description.setWrapText(true);
        var details = new VBox(4, name, description);
        details.setMinWidth(0);
        HBox.setHgrow(details, Priority.ALWAYS);

        var button = new Button(action);
        button.setAccessibleText("Open " + title);
        button.getStyleClass().add("btn-secondary");
        button.setMinWidth(Region.USE_PREF_SIZE);
        button.setOnAction(event -> open.run());
        var tile = new StackPane(UiIcons.createSvgIcon(icon, 16, "currentColor"));
        tile.getStyleClass().add("header-icon-tile");
        var row = new HBox(12, tile, details, button);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().addAll("inner-container", "plugin-row");
        row.setPadding(new Insets(16));
        return row;
    }
}

package com.takeoutfix.ui.fx;

import com.takeoutfix.shared.theme.AppTheme;
import com.takeoutfix.shared.theme.ThemeManager;
import com.takeoutfix.shared.util.BrowserUtil;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.ToggleGroup;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;

import java.util.function.Consumer;

public final class AppMenuBar extends MenuBar {
    public AppMenuBar(Stage owner, SidebarNav sidebar, Consumer<WorkspaceType> openWorkspace,
                      Runnable openHelpSettings, Runnable checkForUpdates) {
        getStyleClass().add("app-menu-bar");
        setUseSystemMenuBar(true);

        var restore = item("Restore metadata", () -> openWorkspace.accept(WorkspaceType.TAKEOUT_RESTORE));
        restore.setAccelerator(new KeyCodeCombination(KeyCode.DIGIT1, KeyCombination.SHORTCUT_DOWN));
        var history = item("Activity history", () -> openWorkspace.accept(WorkspaceType.HISTORY));
        history.setAccelerator(new KeyCodeCombination(KeyCode.DIGIT2, KeyCombination.SHORTCUT_DOWN));
        var exit = item("Exit TakeoutFix", () -> owner.fireEvent(new WindowEvent(owner, WindowEvent.WINDOW_CLOSE_REQUEST)));
        var file = new Menu("_File", null, restore, history, new SeparatorMenuItem(), exit);

        var cut = editItem("Cut", TextInputControl::cut);
        var copy = editItem("Copy", TextInputControl::copy);
        var paste = editItem("Paste", TextInputControl::paste);
        var selectAll = editItem("Select all", TextInputControl::selectAll);
        var edit = new Menu("_Edit", null, cut, copy, paste, new SeparatorMenuItem(), selectAll);
        edit.setOnShowing(event -> {
            var text = focusedTextInput();
            boolean hasSelection = text != null && text.getSelection().getLength() > 0;
            cut.setDisable(!hasSelection || !text.isEditable());
            copy.setDisable(!hasSelection);
            paste.setDisable(text == null || !text.isEditable());
            selectAll.setDisable(text == null || text.getLength() == 0);
        });

        var themeGroup = new ToggleGroup();
        var light = themeItem(AppTheme.TAKEOUTFIX_LIGHT, themeGroup);
        var dark = themeItem(AppTheme.TAKEOUTFIX_DARK, themeGroup);
        var view = new Menu("_View", null, light, dark, new SeparatorMenuItem(),
                item("Settings", () -> openWorkspace.accept(WorkspaceType.SETTINGS)));
        view.setOnShowing(event -> themeGroup.selectToggle(ThemeManager.getCurrentTheme().isDark() ? dark : light));

        var tools = new Menu("_Tools", null,
                item("Plugins", () -> openWorkspace.accept(WorkspaceType.PLUGINS)),
                item("Find duplicates", sidebar::openDuplicateFinder),
                item("Compare folders", () -> new CompareFoldersDialog(owner).show()));

        var about = item("Help and about", openHelpSettings);
        about.setAccelerator(new KeyCodeCombination(KeyCode.F1));
        var help = new Menu("_Help", null, about,
                item("Check for updates", checkForUpdates), new SeparatorMenuItem(),
                item("TakeoutFix guides", () -> BrowserUtil.openBrowser("https://takeoutfix.pages.dev/guides")),
                item("Support", () -> BrowserUtil.openBrowser("https://takeoutfix.pages.dev/support")),
                new SeparatorMenuItem(),
                item("Privacy Policy", () -> PolicyLinks.open(PolicyLinks.PRIVACY_URL, owner)),
                item("Terms of Service", () -> PolicyLinks.open(PolicyLinks.TERMS_URL, owner)));
        getMenus().setAll(file, edit, view, tools, help);
    }

    private TextInputControl focusedTextInput() {
        return getScene() != null && getScene().getFocusOwner() instanceof TextInputControl text ? text : null;
    }

    private MenuItem editItem(String label, Consumer<TextInputControl> action) {
        return item(label, () -> {
            var text = focusedTextInput();
            if (text != null) action.accept(text);
        });
    }

    private static MenuItem item(String label, Runnable action) {
        var item = new MenuItem(label);
        item.setOnAction(event -> action.run());
        return item;
    }

    private static RadioMenuItem themeItem(AppTheme theme, ToggleGroup group) {
        var item = new RadioMenuItem(theme.getDisplayName());
        item.setToggleGroup(group);
        item.setOnAction(event -> ThemeManager.setTheme(theme));
        return item;
    }
}

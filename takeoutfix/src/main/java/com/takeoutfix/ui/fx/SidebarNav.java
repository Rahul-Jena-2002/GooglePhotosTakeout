package com.takeoutfix.ui.fx;

import com.takeoutfix.auth.UserSyncBridgeService;
import com.takeoutfix.restore.SessionStatsService;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.*;
import javafx.stage.WindowEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

public class SidebarNav extends VBox {

    private final Consumer<WorkspaceType> onSelect;
    private final SessionStatsService statsService;
    private final UserSyncBridgeService userService;
    private final Runnable onAuthChanged;
    private final Map<WorkspaceType, Button> navButtons = new HashMap<>();
    private final Button duplicates = new Button("Find duplicates");
    private final Button accountBtn = new Button("Sign in");
    private WorkspaceType activeWorkspace = WorkspaceType.TAKEOUT_RESTORE;
    private boolean duplicateFinderOpen;

    public SidebarNav(Consumer<WorkspaceType> onSelect, SessionStatsService statsService) {
        this(onSelect, statsService, null, null);
    }

    public SidebarNav(Consumer<WorkspaceType> onSelect,
                      SessionStatsService statsService,
                      UserSyncBridgeService userService,
                      Runnable onAuthChanged) {
        this.onSelect = onSelect;
        this.statsService = statsService;
        this.userService = userService;
        this.onAuthChanged = onAuthChanged;

        getStyleClass().add("sidebar");
        setPrefWidth(216);
        setMinWidth(200);
        setMaxWidth(232);
        setSpacing(14);
        setPadding(new Insets(14, 10, 14, 10));

        buildBrandHeader();

        buildWorkspacesSection();

        // 2. System Navigation Section (History, Settings)
        buildSystemSection();

        // 3. Compact Links & Account Footer
        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);

        Button websiteBtn = new Button("Website");
        styleNavButton(websiteBtn, UiIcons.GLOBE);
        websiteBtn.setOnAction(e -> com.takeoutfix.shared.util.BrowserUtil.openBrowser("https://takeoutfix.pages.dev"));

        Button sponsorBtn = new Button("Sponsor");
        styleNavButton(sponsorBtn, UiIcons.HEART);
        sponsorBtn.setOnAction(e -> com.takeoutfix.shared.util.BrowserUtil.openBrowser("https://github.com/sponsors/Rahul-Jena-2002"));

        VBox footerBox = new VBox(4, websiteBtn, sponsorBtn);
        if (userService != null) {
            styleNavButton(accountBtn, UiIcons.USER);
            accountBtn.setOnAction(e -> handleAccountClick());
            updateAccountLabel();
            userService.addListener(p -> javafx.application.Platform.runLater(this::updateAccountLabel));
            footerBox.getChildren().add(accountBtn);
        }
        getChildren().addAll(spacer, footerBox);
    }

    private void buildBrandHeader() {
        HBox brand = new HBox(8);
        brand.setAlignment(Pos.CENTER_LEFT);
        brand.setPadding(new Insets(2, 6, 6, 6));

        javafx.scene.Node logoNode = null;
        try {
            var stream = getClass().getResourceAsStream("/icons/icon.png");
            if (stream != null) {
                logoNode = new javafx.scene.image.ImageView(new javafx.scene.image.Image(stream, 22, 22, true, true));
            }
        } catch (Exception ignored) {}
        if (logoNode == null) {
            logoNode = UiIcons.createSvgIcon(UiIcons.RESTORE, 18, "#7C3AED");
        }

        Label brandText = new Label("TakeoutFix");
        brandText.setStyle("-fx-font-size: 15px; -fx-font-weight: 800;");

        Label versionBadge = new Label("v" + com.takeoutfix.shared.util.AppVersion.getVersion());
        versionBadge.getStyleClass().add("version-badge");
        versionBadge.setStyle("-fx-font-size: 10.5px; -fx-font-weight: 600; -fx-padding: 2 6 2 6; -fx-background-radius: 4;");

        brand.getChildren().addAll(logoNode, brandText, versionBadge);
        getChildren().add(brand);
    }

    public void updateAccountLabel() {
        if (userService == null) return;
        if (userService.isSignedIn()) {
            String name = userService.getCurrentName();
            accountBtn.setText(name != null && !name.isBlank() ? name : "Account");
        } else {
            accountBtn.setText("Sign in");
        }
    }

    private void handleAccountClick() {
        if (userService == null || getScene() == null) return;
        var owner = getScene().getWindow() instanceof javafx.stage.Stage st ? st : null;
        if (userService.isSignedIn()) {
            new ProfileDashboardDialog(owner, userService, statsService, () -> {
                userService.signOut();
                updateAccountLabel();
                if (onAuthChanged != null) onAuthChanged.run();
            }).showAndWait();
        } else {
            new FxSignInDialog(owner, userService, ok -> {
                updateAccountLabel();
                if (onAuthChanged != null) onAuthChanged.run();
            }).showAndWait();
        }
    }

    private void buildWorkspacesSection() {
        // Photo Tools / Restoration Section
        VBox toolsSection = new VBox(8);
        Label toolsLabel = new Label("PHOTO TOOLS");
        toolsLabel.getStyleClass().add("nav-section-label");
        toolsSection.getChildren().add(toolsLabel);

        Button btnFixPhotos = createNavButton(WorkspaceType.TAKEOUT_RESTORE, UiIcons.RESTORE, "Restore Metadata");
        styleNavButton(duplicates, UiIcons.COPY);
        duplicates.setOnAction(event -> openDuplicateFinder());
        Button plugins = createNavButton(WorkspaceType.PLUGINS, UiIcons.LAYERS, "Plugins");
        toolsSection.getChildren().addAll(btnFixPhotos, duplicates, plugins);
        getChildren().add(toolsSection);

        select(WorkspaceType.TAKEOUT_RESTORE, false);
    }

    void openDuplicateFinder() {
        if (duplicateFinderOpen || getScene() == null) return;
        var finder = new DuplicateFinderDialog(getScene().getWindow());
        finder.addEventHandler(WindowEvent.WINDOW_SHOWN, shown -> {
            duplicateFinderOpen = true;
            updateSelection();
        });
        finder.addEventHandler(WindowEvent.WINDOW_HIDDEN, hidden -> {
            duplicateFinderOpen = false;
            updateSelection();
        });
        finder.show();
    }

    private void buildSystemSection() {
        VBox section = new VBox(8);

        Label label = new Label("SYSTEM");
        label.getStyleClass().add("nav-section-label");
        section.getChildren().add(label);

        Button btnHistory = createNavButton(WorkspaceType.HISTORY, UiIcons.HISTORY, "Activity History");
        Button btnSettings = createNavButton(WorkspaceType.SETTINGS, UiIcons.SETTINGS, "Settings");

        section.getChildren().addAll(btnHistory, btnSettings);
        getChildren().add(section);
    }

    private Button createNavButton(WorkspaceType type, String iconSvg, String label) {
        Button btn = new Button(label);
        styleNavButton(btn, iconSvg);
        btn.setOnAction(e -> select(type, true));
        navButtons.put(type, btn);
        return btn;
    }

    private void styleNavButton(Button btn, String iconSvg) {
        btn.getStyleClass().add("nav-button");
        btn.setMaxWidth(Double.MAX_VALUE);
        btn.setMinHeight(40);
        btn.setAlignment(Pos.CENTER_LEFT);
        btn.setFocusTraversable(true);

        var icon = UiIcons.createSvgIcon(iconSvg, 16, "currentColor");
        btn.setGraphic(icon);
        btn.setGraphicTextGap(10);
        btn.setStyle("-fx-font-size: 14px; -fx-font-weight: 500; -fx-padding: 8 12 8 12; -fx-background-radius: 8;");

    }

    public void select(WorkspaceType type, boolean notify) {
        this.activeWorkspace = type;
        updateSelection();

        if (notify && onSelect != null) {
            onSelect.accept(type);
        }
    }

    private void updateSelection() {
        navButtons.forEach((type, button) -> setSelected(button, !duplicateFinderOpen && type == activeWorkspace));
        setSelected(duplicates, duplicateFinderOpen);
    }

    private void setSelected(Button button, boolean selected) {
        if (selected && !button.getStyleClass().contains("nav-button-selected")) {
            button.getStyleClass().add("nav-button-selected");
        } else if (!selected) {
            button.getStyleClass().remove("nav-button-selected");
        }
    }

    private void openUrl(String url) {
        try {
            if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
                java.awt.Desktop.getDesktop().browse(new java.net.URI(url));
            }
        } catch (Exception ignored) {}
    }

    public void setSessionRunning(boolean running) {
        // Telemetry hook
    }

    public void updateSessionCounts(int scanned, int restored, int skipped, int errors) {
        // Telemetry hook
    }
}

package com.takeoutfix.ui.fx;

import com.takeoutfix.auth.UserController;
import com.takeoutfix.auth.UserSyncBridgeService;
import com.takeoutfix.network.NetworkMonitorService;
import com.takeoutfix.restore.SessionStatsService;
import com.takeoutfix.shared.theme.AppTheme;
import com.takeoutfix.shared.theme.ThemeManager;
import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.stage.Stage;

import java.awt.Desktop;
import java.net.URI;
import java.util.function.Consumer;

/**
 * Top header bar component for TakeoutFix Studio.
 * Matches the production look of TakeoutFix Operations Center:
 * - Brand icon + TakeoutFix + v2.1.8 badge
 * - Navigation pills: Dashboard, Restore, MetaSync, Website
 * - Light and Dark theme menu
 * - Offline status when connectivity is unavailable
 * - User Profile pill (Hi, <Name> [Avatar]) + Sign In / Sign Out button
 */
public class HeaderBar extends HBox {

    private final Stage parentStage;
    private final UserSyncBridgeService userService;
    private final SessionStatsService statsService;
    private final Runnable onThemeToggled;
    private final Consumer<WorkspaceType> onWorkspaceSelected;

    // Theme dropdown state
    private final MenuButton themeMenuBtn = new MenuButton();
    private final ToggleGroup themeOptions = new ToggleGroup();
    private final Button sponsorBtn = new Button("Sponsor");

    private final SimpleBooleanProperty offline = new SimpleBooleanProperty();
    private final Label offlineLabel = new Label("Offline");

    // Profile & Auth
    private final HBox profileContainer = new HBox(8);
    private final HBox profilePillBox = new HBox(6);
    private final Label userPill = new Label();
    private final Label avatarCircle = new Label();
    private final Button authActionBtn = new Button();

    private final Button versionBtn = new Button();
    private final Button installUpdateBtn = new Button("Install update");
    private final com.takeoutfix.updates.UpdateCheckerService updateCheckerService;
    private com.takeoutfix.updates.UpdateCheckerService.UpdateInfo offeredUpdate;
    private FxOtaUpdateDialog updateDialog;

    // Nav Pills
    private Button btnWebsite;

    public HeaderBar(Stage parentStage,
                     UserSyncBridgeService userService,
                     NetworkMonitorService networkService,
                     SessionStatsService statsService,
                     com.takeoutfix.updates.UpdateCheckerService updateCheckerService,
                     Runnable onThemeToggled,
                     Consumer<WorkspaceType> onWorkspaceSelected) {
        this.parentStage = parentStage;
        this.userService = userService;
        this.statsService = statsService;
        this.updateCheckerService = updateCheckerService;
        this.onThemeToggled = onThemeToggled;
        this.onWorkspaceSelected = onWorkspaceSelected;

        getStyleClass().add("top-header");
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(14);
        setPadding(new Insets(10, 18, 10, 18));

        // 1. Brand Logo + Version Badge
        HBox brandBox = buildBrandBox();

        // 2. Navigation / External Links
        HBox navPillsBox = buildNavPills();

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        // 3. Theme Dropdown Menu & Sponsor Buttons
        setupThemeMenu();
        setupSponsorBtn();

        offlineLabel.getStyleClass().addAll("text-muted", "offline-status");
        offlineLabel.setTooltip(new Tooltip("You can restore photos offline. Sign-in and sync need an internet connection."));
        offlineLabel.visibleProperty().bind(offline.and(widthProperty().greaterThanOrEqualTo(900)));
        offlineLabel.managedProperty().bind(offlineLabel.visibleProperty());

        // 5. User Profile / Sign-In controls
        setupProfileSection();

        installUpdateBtn.getStyleClass().addAll("btn-primary", "install-update-btn");
        installUpdateBtn.setVisible(false);
        installUpdateBtn.managedProperty().bind(installUpdateBtn.visibleProperty());
        installUpdateBtn.setTooltip(new Tooltip("Close TakeoutFix and open the verified installer"));
        installUpdateBtn.setOnAction(event -> {
            updateDialog.show();
            updateDialog.installPreparedUpdate();
        });

        getChildren().addAll(brandBox, navPillsBox, spacer, installUpdateBtn, sponsorBtn, themeMenuBtn, offlineLabel, profileContainer);
        for (Node optional : new Node[] { navPillsBox, sponsorBtn }) {
            optional.visibleProperty().bind(widthProperty().greaterThanOrEqualTo(900));
            optional.managedProperty().bind(optional.visibleProperty());
        }

        // Hook listeners
        if (networkService != null) {
            networkService.addListener(online -> Platform.runLater(() -> offline.set(!online)));
        }
        if (userService != null) {
            userService.addListener(profile -> Platform.runLater(this::updateUserProfile));
        }
        if (updateCheckerService != null) {
            updateCheckerService.addListener(info -> Platform.runLater(() -> offerUpdate(info)));
        }

        ThemeManager.addListener(this::updateThemeMenu);

        updateUserProfile();
        resetVersionBadge();
        if (updateCheckerService != null) offerUpdate(updateCheckerService.getLatestUpdate());
    }

    public HeaderBar(Stage parentStage,
                     UserSyncBridgeService userService,
                     NetworkMonitorService networkService,
                     SessionStatsService statsService,
                     Runnable onThemeToggled,
                     Consumer<WorkspaceType> onWorkspaceSelected) {
        this(parentStage, userService, networkService, statsService, null, onThemeToggled, onWorkspaceSelected);
    }

    private HBox buildBrandBox() {
        HBox brand = new HBox(8);
        brand.setAlignment(Pos.CENTER_LEFT);

        ImageView logoView = null;
        try {
            var stream = getClass().getResourceAsStream("/icons/icon.png");
            if (stream != null) {
                logoView = new ImageView(new Image(stream, 24, 24, true, true));
            }
        } catch (Exception ignored) {}

        Label brandText = new Label("TakeoutFix");
        brandText.setStyle("-fx-font-size: 17px; -fx-font-weight: 800;");

        versionBtn.setOnAction(e -> checkForUpdates());

        if (logoView != null) {
            brand.getChildren().addAll(logoView, brandText, versionBtn);
        } else {
            var fallback = UiIcons.createSvgIcon(UiIcons.RESTORE, 18, "#7C3AED");
            brand.getChildren().addAll(fallback, brandText, versionBtn);
        }
        return brand;
    }

    private void resetVersionBadge() {
        versionBtn.setText("v" + com.takeoutfix.shared.util.AppVersion.getVersion());
        versionBtn.getStyleClass().setAll("button", "version-badge");
        versionBtn.setStyle("-fx-font-size: 11.5px; -fx-font-weight: 600; -fx-padding: 3 8 3 8; -fx-background-radius: 4; -fx-cursor: hand; -fx-border-color: transparent;");
        versionBtn.setTooltip(new Tooltip("Check for updates"));
    }

    private void offerUpdate(com.takeoutfix.updates.UpdateCheckerService.UpdateInfo info) {
        if (info == null || !info.isUpdateAvailable()) return;
        if (offeredUpdate != null && offeredUpdate.versionTag().equals(info.versionTag())
                && java.util.Objects.equals(offeredUpdate.downloadUrl(), info.downloadUrl())
                && java.util.Objects.equals(offeredUpdate.sha256(), info.sha256())) return;
        discardUpdate();
        offeredUpdate = info;
        updateDialog = new FxOtaUpdateDialog(parentStage, info,
                () -> installUpdateBtn.setVisible(updateDialog != null && updateDialog.isReadyToInstall()));
        updateDialog.prepareInBackground();
    }

    public void showUpdate(com.takeoutfix.updates.UpdateCheckerService.UpdateInfo info) {
        offerUpdate(info);
        if (updateDialog != null) updateDialog.show();
    }

    public void discardUpdate() {
        if (updateDialog != null) {
            updateDialog.discardDownload();
            updateDialog.close();
            updateDialog = null;
        }
        offeredUpdate = null;
        installUpdateBtn.setVisible(false);
    }

    public void checkForUpdates() {
        if (updateDialog != null) {
            updateDialog.show();
        } else {
            versionBtn.setText("Checking...");
            if (updateCheckerService != null) {
                new Thread(() -> {
                    updateCheckerService.checkForUpdates();
                    Platform.runLater(() -> {
                        var latest = updateCheckerService.getLatestUpdate();
                        resetVersionBadge();
                        if (latest != null && latest.isUpdateAvailable()) {
                            showUpdate(latest);
                        } else {
                            versionBtn.setText(latest == null ? "Check failed" : "Up to date");
                            var reset = new javafx.animation.PauseTransition(javafx.util.Duration.seconds(2.5));
                            reset.setOnFinished(event -> resetVersionBadge());
                            reset.play();
                        }
                    });
                }).start();
            }
        }
    }

    private HBox buildNavPills() {
        HBox pills = new HBox(6);
        pills.setAlignment(Pos.CENTER_LEFT);

        btnWebsite = createPillButton("Website", () -> openUrl("https://takeoutfix.pages.dev"));
        btnWebsite.setGraphic(UiIcons.createSvgIcon(UiIcons.GLOBE, 13, "currentColor"));
        btnWebsite.setGraphicTextGap(6);

        pills.getChildren().add(btnWebsite);
        return pills;
    }

    private Button createPillButton(String text, Runnable action) {
        Button btn = new Button(text);
        btn.getStyleClass().add("btn-ghost");
        btn.setStyle("-fx-font-size: 12px; -fx-font-weight: 600; -fx-padding: 5 12 5 12; -fx-background-radius: 6;");
        btn.setOnAction(e -> {
            if (action != null) action.run();
        });
        return btn;
    }

    public void setActivePill(WorkspaceType type) {
        // Active workspace is indicated dynamically in the Left Sidebar Navigation
    }

    private void setupThemeMenu() {
        themeMenuBtn.getStyleClass().addAll("btn-ghost", "theme-menu-btn");
        themeMenuBtn.setStyle("-fx-font-size: 13px; -fx-font-weight: 600; -fx-padding: 5 10 5 10; -fx-background-radius: 6; -fx-cursor: hand;");
        themeMenuBtn.setTooltip(new Tooltip("Change appearance"));
        themeMenuBtn.setFocusTraversable(true);
        themeMenuBtn.setGraphicTextGap(6);
        for (AppTheme theme : java.util.List.of(AppTheme.TAKEOUTFIX_DARK, AppTheme.TAKEOUTFIX_LIGHT)) {
            RadioMenuItem item = new RadioMenuItem(theme.getDisplayName());
            item.setGraphic(createThemeIcon(theme, 13));
            item.setUserData(theme);
            item.setToggleGroup(themeOptions);
            item.setOnAction(event -> {
                ThemeManager.setTheme(theme);
                if (onThemeToggled != null) onThemeToggled.run();
            });
            themeMenuBtn.getItems().add(item);
        }
        updateThemeMenu(ThemeManager.getCurrentTheme());
    }

    private void updateThemeMenu(AppTheme theme) {
        themeMenuBtn.setGraphic(createThemeIcon(theme, 13));
        themeMenuBtn.setText(theme.getDisplayName());
        themeMenuBtn.setAccessibleText("Appearance, " + theme.getDisplayName() + " selected");
        themeOptions.getToggles().stream()
                .filter(item -> item.getUserData() == theme)
                .findFirst()
                .ifPresent(themeOptions::selectToggle);
    }

    private Node createThemeIcon(AppTheme theme, double size) {
        if (theme.isDark()) {
            return UiIcons.createSvgIcon(UiIcons.MOON, size, "currentColor");
        } else {
            return UiIcons.createSvgIcon(UiIcons.SUN, size, "#EAB308");
        }
    }

    private void setupSponsorBtn() {
        sponsorBtn.getStyleClass().add("btn-ghost");
        sponsorBtn.setGraphic(UiIcons.createSvgIcon(UiIcons.HEART, 13, "#F43F5E"));
        sponsorBtn.setGraphicTextGap(6);
        sponsorBtn.setStyle("-fx-font-size: 13px; -fx-font-weight: 600; -fx-padding: 6 12 6 12; -fx-background-radius: 6; -fx-cursor: hand;");
        sponsorBtn.setTooltip(new Tooltip("Sponsor TakeoutFix on GitHub (Opens in browser)"));
        sponsorBtn.setOnAction(e -> openUrl("https://github.com/sponsors/Rahul-Jena-2002"));
    }

    private void setupProfileSection() {
        profileContainer.setAlignment(Pos.CENTER_LEFT);

        avatarCircle.setStyle("-fx-font-size: 12px; -fx-font-weight: 600; -fx-text-fill: -color-accent-fg; -fx-background-color: -color-accent-emphasis; -fx-padding: 3 7 3 7; -fx-background-radius: 12;");
        userPill.setStyle("-fx-font-size: 13.5px; -fx-font-weight: 500;");

        profilePillBox.setAlignment(Pos.CENTER_LEFT);
        profilePillBox.setStyle("-fx-cursor: hand; -fx-padding: 3 8 3 8; -fx-background-radius: 6; -fx-background-color: rgba(113, 113, 122, 0.08);");
        profilePillBox.getChildren().addAll(userPill, avatarCircle);
        profilePillBox.setOnMouseClicked(e -> {
            if (userService != null && userService.isSignedIn()) {
                showProfileDashboard();
            } else {
                FxSignInDialog dlg = new FxSignInDialog(parentStage, userService, success -> {
                    updateUserProfile();
                });
                dlg.showAndWait();
            }
        });
        Tooltip.install(profilePillBox, new Tooltip("Account & profile controls (Sign in optional for cloud sync)"));

        authActionBtn.setStyle("-fx-font-size: 12px; -fx-font-weight: 600; -fx-padding: 5 12 5 12; -fx-background-radius: 6;");

        profileContainer.getChildren().addAll(profilePillBox, authActionBtn);
    }

    private void showProfileDashboard() {
        ProfileDashboardDialog dlg = new ProfileDashboardDialog(parentStage, userService, statsService, () -> {
            if (userService != null) {
                FxSignOutDialog.show(parentStage, userService::signOut, this::updateUserProfile);
            }
        });
        dlg.showAndWait();
    }

    public void updateUserProfile() {
        boolean signedIn = userService != null && userService.isSignedIn();

        if (signedIn) {
            String name = userService.getCurrentName();
            if (name == null || name.isEmpty()) {
                name = userService.getCurrentEmail();
            }
            if (name == null || name.isEmpty()) name = "User";

            String firstName = name.contains(" ") ? name.substring(0, name.indexOf(" ")) : name;
            String initial = name.substring(0, 1).toUpperCase();

            userPill.setText("Hi, " + firstName);
            userPill.setStyle("-fx-font-size: 12px; -fx-font-weight: 700; -fx-text-fill: -color-accent-emphasis;");
            profilePillBox.setVisible(true);
            profilePillBox.setManaged(true);

            avatarCircle.setText(initial);
            avatarCircle.setVisible(true);
            avatarCircle.setManaged(true);

            authActionBtn.setText("Dashboard");
            authActionBtn.getStyleClass().clear();
            authActionBtn.getStyleClass().addAll("button", "btn-secondary");
            authActionBtn.setGraphic(UiIcons.createSvgIcon(UiIcons.TERMINAL, 12, "currentColor"));
            authActionBtn.setGraphicTextGap(6);
            authActionBtn.setOnAction(e -> showProfileDashboard());
        } else {
            profilePillBox.setVisible(false);
            profilePillBox.setManaged(false);

            authActionBtn.setText("Sign In");
            authActionBtn.getStyleClass().clear();
            authActionBtn.getStyleClass().addAll("button", "btn-ghost");
            authActionBtn.setGraphic(UiIcons.createGoogleIcon(13));
            authActionBtn.setGraphicTextGap(6);
            authActionBtn.setOnAction(e -> {
                FxSignInDialog dlg = new FxSignInDialog(parentStage, userService, success -> {
                    updateUserProfile();
                });
                dlg.showAndWait();
            });
        }
    }

    public boolean isDark() {
        return ThemeManager.isDark();
    }

    private void openUrl(String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(new URI(url));
            }
        } catch (Exception ignored) {}
    }
}

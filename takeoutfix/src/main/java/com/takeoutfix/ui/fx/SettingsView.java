package com.takeoutfix.ui.fx;

import com.takeoutfix.auth.UserSyncBridgeService;
import com.takeoutfix.restore.infrastructure.NativeExifToolEngine;
import com.takeoutfix.shared.theme.AppTheme;
import com.takeoutfix.shared.theme.ThemeManager;
import com.takeoutfix.updates.UpdateCheckerService;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.io.File;
import java.util.function.Consumer;
import java.util.prefs.Preferences;

/**
 * Settings view for account, appearance, and restore preferences.
 */
public class SettingsView extends VBox {

    private final NativeExifToolEngine engine;
    private final UserSyncBridgeService userService;
    private final Consumer<WorkspaceType> onSwitchWorkspace;
    private final Consumer<UpdateCheckerService.UpdateInfo> showUpdate;
    private final Preferences prefs = Preferences.userNodeForPackage(SettingsView.class);

    private final TabPane categories = new TabPane();

    // Section panels
    private final VBox profilePane = new VBox(14);
    private final VBox licenseCard = createCard();
    private final Label licenseStatus = new Label();
    private final VBox generalPane = new VBox(14);
    private final VBox processingPane = new VBox(14);
    private final VBox updatesPane = new VBox(14);
    private final VBox safetyPane = new VBox(14);
    private final VBox storagePane = new VBox(14);
    private final VBox privacyPane = new VBox(14);
    private final VBox advancedPane = new VBox(14);
    private final VBox supportPane = new VBox(14);
    private final VBox aboutPane = new VBox(14);
    private final VBox generalGroup = new VBox(24);
    private final VBox restoreGroup = new VBox(24);
    private final VBox helpGroup = new VBox(24);

    public SettingsView(NativeExifToolEngine engine) {
        this(engine, null, null);
    }

    public SettingsView(NativeExifToolEngine engine, UserSyncBridgeService userService, Consumer<WorkspaceType> onSwitchWorkspace) {
        this(engine, userService, onSwitchWorkspace, null);
    }

    public SettingsView(NativeExifToolEngine engine, UserSyncBridgeService userService,
                        Consumer<WorkspaceType> onSwitchWorkspace, Consumer<UpdateCheckerService.UpdateInfo> showUpdate) {
        this.engine = engine;
        this.userService = userService;
        this.onSwitchWorkspace = onSwitchWorkspace;
        this.showUpdate = showUpdate;

        getStyleClass().add("settings-workspace");
        setSpacing(16);
        setPadding(new Insets(24));
        VBox.setVgrow(this, Priority.ALWAYS);

        // Initialize Panes
        buildProfilePane();
        buildGeneralPane();
        buildProcessingPane();
        buildUpdatesPane();
        buildSafetyPane();
        buildStoragePane();
        buildPrivacyPane();
        buildAdvancedPane();
        buildSupportPane();
        buildAboutPane();
        generalGroup.getChildren().addAll(generalPane, updatesPane);
        restoreGroup.getChildren().addAll(processingPane, safetyPane, storagePane, advancedPane);
        helpGroup.getChildren().addAll(supportPane, aboutPane);

        visibleProperty().addListener((obs, wasVisible, visible) -> {
            if (visible) buildProfilePane();
        });
        categories.setAccessibleText("Settings categories");
        categories.getStyleClass().add("settings-tabs");
        categories.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        categories.getTabs().addAll(
                createCategory("Account", profilePane), createCategory("General", generalGroup),
                createCategory("Restoration", restoreGroup), createCategory("Privacy", privacyPane),
                createCategory("Help & About", helpGroup));
        VBox.setVgrow(categories, Priority.ALWAYS);

        var workspace = new VBox(16, buildHeaderRow(), categories);
        workspace.getStyleClass().add("settings-content");
        workspace.setMaxWidth(920);
        var centered = new StackPane(workspace);
        centered.setAlignment(Pos.TOP_CENTER);
        VBox.setVgrow(centered, Priority.ALWAYS);
        getChildren().add(centered);
        if (userService != null) {
            userService.addListener(profile -> Platform.runLater(this::refreshLicenseDetails));
        }
    }

    public void selectCategory(String name) {
        name = switch (name.toLowerCase(java.util.Locale.ROOT)) {
            case "user profile" -> "Account";
            case "updates" -> "General";
            case "processing", "file safety", "storage", "advanced" -> "Restoration";
            case "support", "about" -> "Help & About";
            default -> name;
        };
        for (Tab tab : categories.getTabs()) {
            if (tab.getText().equalsIgnoreCase(name)) {
                categories.getSelectionModel().select(tab);
                return;
            }
        }
    }

    private VBox buildHeaderRow() {
        Label title = new Label("Settings");
        title.getStyleClass().addAll("page-title", "settings-heading");
        Label subtitle = new Label("Manage your account, appearance, and restore preferences.");
        subtitle.getStyleClass().add("page-description");
        subtitle.setWrapText(true);
        return new VBox(4, title, subtitle);
    }

    private Tab createCategory(String name, VBox content) {
        var scroll = new ScrollPane(content);
        scroll.getStyleClass().add("settings-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        var tab = new Tab(name, scroll);
        tab.setOnSelectionChanged(event -> {
            if (tab.isSelected()) scroll.setVvalue(0);
        });
        return tab;
    }

    private void buildProfilePane() {
        profilePane.getChildren().clear();
        profilePane.getChildren().add(createSectionHeader("Account", "Manage your sign-in and restoration access."));

        VBox identityCard = createCard();
        identityCard.getStyleClass().add("settings-account-identity");

        boolean signedIn = userService != null && userService.isSignedIn();
        String name = signedIn
                ? userService.getCurrentName() : "Guest";
        if (name == null || name.isBlank()) name = "TakeoutFix account";
        String email = signedIn ? userService.getCurrentEmail() : null;

        HBox userBox = new HBox(16);
        userBox.setAlignment(Pos.CENTER_LEFT);
        userBox.setStyle("-fx-padding: 8 0 8 0;");

        // Avatar circle
        String initial = name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(java.util.Locale.ROOT);
        Label avatar = new Label(initial);
        avatar.getStyleClass().add("header-icon-tile");
        avatar.setAlignment(Pos.CENTER);

        VBox userDetails = new VBox(4);
        userDetails.setMinWidth(0);
        HBox.setHgrow(userDetails, Priority.ALWAYS);
        Label nameLbl = new Label(name);
        nameLbl.getStyleClass().add("card-title");
        nameLbl.setMinWidth(0);
        nameLbl.setTooltip(new Tooltip(name));
        userDetails.getChildren().add(nameLbl);
        if (email != null && !email.isBlank()) {
            Label emailLbl = new Label(email);
            emailLbl.getStyleClass().add("text-muted");
            emailLbl.setMinWidth(0);
            emailLbl.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
            emailLbl.setTooltip(new Tooltip(email));
            userDetails.getChildren().add(emailLbl);
        }

        Button authBtn = new Button(signedIn ? "Sign out" : "Sign in with Google");
        authBtn.getStyleClass().add(signedIn ? "btn-secondary" : "btn-primary");
        authBtn.setMinWidth(Region.USE_PREF_SIZE);
        authBtn.setStyle("-fx-font-size: 13.5px; -fx-font-weight: 600; -fx-pref-height: 38px; -fx-padding: 0 18 0 18; -fx-background-radius: 6; -fx-cursor: hand;");
        if (!signedIn) {
            authBtn.setGraphic(UiIcons.createGoogleIcon(16));
            authBtn.setGraphicTextGap(8);
        }
        authBtn.setOnAction(e -> {
            if (signedIn) {
                if (userService != null) {
                    var owner = getScene() == null ? null : getScene().getWindow();
                    FxSignOutDialog.show(owner, userService::signOut, this::buildProfilePane);
                }
            } else {
                FxSignInDialog dlg = new FxSignInDialog(null, userService, success -> {
                    Platform.runLater(this::buildProfilePane);
                });
                dlg.showAndWait();
            }
        });

        userBox.getChildren().addAll(avatar, userDetails, authBtn);
        identityCard.getChildren().add(userBox);

        // 2. Storage Quota & Entitlements Card
        VBox quotaCard = createCard();
        Label quotaTitle = new Label("Restoration access");
        quotaTitle.setStyle("-fx-font-size: 16px; -fx-font-weight: 700;");
        quotaTitle.getStyleClass().add("card-title");

        VBox quotaContent = new VBox(10);
        if (signedIn) {
            boolean paymentsEnabled = userService != null && userService.isPaymentsEnabled();
            String currentPlan = userService != null ? userService.getCurrentPlan() : "free";
            String planTitle = !paymentsEnabled
                    ? "Guest limit lifted"
                    : (currentPlan.substring(0, 1).toUpperCase() + currentPlan.substring(1).replace("_", " ") + " plan");
            Label unlimitedLbl = new Label(planTitle);
            unlimitedLbl.getStyleClass().add("text-primary");
            unlimitedLbl.setStyle("-fx-font-size: 14.5px; -fx-font-weight: 700;");

            long maxFiles = userService != null ? userService.getMaxFiles() : Long.MAX_VALUE;
            long usedFiles = userService != null ? userService.getUsedFiles() : 0L;
            String subMsg = (maxFiles == Long.MAX_VALUE)
                    ? "Unlimited files. Available storage and memory still affect how much you can restore at once."
                    : String.format("%,d of %,d files used on your %s.", usedFiles, maxFiles, planTitle.toLowerCase());
            Label unlimitedSub = new Label(subMsg);
            unlimitedSub.getStyleClass().add("text-muted");
            unlimitedSub.setWrapText(true);
            quotaContent.getChildren().addAll(unlimitedLbl, unlimitedSub);

            if (paymentsEnabled && userService != null && !userService.isProOrSuper()) {
                Button upgradeBtn = new Button("Upgrade plan");
                upgradeBtn.getStyleClass().add("btn-primary");
                upgradeBtn.setStyle("-fx-font-size: 13px; -fx-font-weight: 600; -fx-pref-height: 34px; -fx-padding: 0 14 0 14; -fx-background-radius: 6; -fx-cursor: hand;");
                upgradeBtn.setOnAction(ev -> com.takeoutfix.shared.util.BrowserUtil.openBrowser("https://takeoutfix.pages.dev/pricing"));
                quotaContent.getChildren().add(upgradeBtn);
            }
        } else {
            int usedFiles = com.takeoutfix.auth.GuestQuotaStore.getRestoredFiles();
            int maxFiles = com.takeoutfix.auth.GuestQuotaStore.MAX_GUEST_FILES;
            int displayedFiles = Math.min(usedFiles, maxFiles);
            double pct = displayedFiles / (double) maxFiles;

            Label qUsedLbl = new Label(String.format("%d of %d files used", displayedFiles, maxFiles));
            qUsedLbl.setStyle("-fx-font-size: 14.5px; -fx-font-weight: 700;");
            qUsedLbl.getStyleClass().add("text-primary");

            ProgressBar qBar = new ProgressBar(pct);
            qBar.setAccessibleText("Guest restoration allowance");
            qBar.setMaxWidth(Double.MAX_VALUE);
            qBar.setStyle("-fx-accent: " + (pct >= 1.0 ? "-color-danger-fg" : "-color-accent-emphasis") + "; -fx-pref-height: 8px;");

            Label qNote = new Label("Sign in for free to lift the guest limit.");
            qNote.setStyle("-fx-font-size: 13.5px;");
            qNote.getStyleClass().add("text-muted");
            qNote.setWrapText(true);

            quotaContent.getChildren().addAll(qUsedLbl, qBar, qNote);
        }
        quotaCard.getChildren().addAll(quotaTitle, quotaContent);

        // 3. Cloud Synchronization Card
        VBox syncCard = createCard();
        syncCard.setVisible(signedIn);
        syncCard.setManaged(signedIn);
        Label syncTitle = new Label("Account sync");
        syncTitle.setStyle("-fx-font-size: 16px; -fx-font-weight: 700;");
        syncTitle.getStyleClass().add("card-title");

        Label syncDesc = new Label("Refresh your account and restore totals when you’re online.");
        syncDesc.setStyle("-fx-font-size: 13.5px;");
        syncDesc.getStyleClass().add("text-muted");
        syncDesc.setWrapText(true);

        FlowPane syncActionRow = new FlowPane(12, 8);
        syncActionRow.setAlignment(Pos.CENTER_LEFT);
        syncActionRow.setStyle("-fx-padding: 4 0 0 0;");

        Button syncNowBtn = new Button("Refresh Account");
        syncNowBtn.getStyleClass().add("btn-secondary");
        syncNowBtn.setGraphic(UiIcons.createSvgIcon(UiIcons.RELOAD, 13, "currentColor"));
        syncNowBtn.setGraphicTextGap(6);
        syncNowBtn.setStyle("-fx-font-size: 13px; -fx-font-weight: 600; -fx-pref-height: 36px; -fx-padding: 0 16 0 16;");
        syncNowBtn.setDisable(!signedIn);

        Label syncStatusMsg = new Label();
        syncStatusMsg.setStyle("-fx-font-size: 13px;");
        syncStatusMsg.getStyleClass().add("text-muted");
        syncStatusMsg.setWrapText(true);

        syncNowBtn.setOnAction(e -> {
            if (userService != null) {
                syncStatusMsg.setText("Syncing...");
                syncNowBtn.setDisable(true);
                userService.triggerCloudSync(success -> Platform.runLater(() -> {
                    syncNowBtn.setDisable(false);
                    syncStatusMsg.setText(Boolean.TRUE.equals(success) ? "Account refreshed" : "Refresh failed. Check your connection and try again.");
                }));
            }
        });

        syncActionRow.getChildren().addAll(syncNowBtn, syncStatusMsg);
        syncCard.getChildren().addAll(syncTitle, syncDesc, syncActionRow);

        // 3. Machine Hardware Keyring Vault Card
        VBox keyringCard = createCard();
        Label keyTitle = new Label("Security & Privacy");
        keyTitle.setStyle("-fx-font-size: 16px; -fx-font-weight: 700;");
        keyTitle.getStyleClass().add("card-title");

        Label keyDesc = new Label("Account features require an internet connection. The app uses your system keyring to remember sign-ins.");
        keyDesc.setStyle("-fx-font-size: 13.5px;");
        keyDesc.getStyleClass().add("text-muted");
        keyDesc.setWrapText(true);

        Label storageNote = new Label(com.sun.jna.Platform.isWindows()
                ? "If Credential Manager is unavailable, new fallback saves use Windows account protection. Older fallback files may use weaker protection until the next successful save."
                : "If the keyring is unavailable, sign-in lasts until you close TakeoutFix.");
        storageNote.getStyleClass().add("text-muted");
        storageNote.setWrapText(true);

        keyringCard.getChildren().addAll(keyTitle, keyDesc, storageNote);

        Label licenseTitle = new Label("License & billing");
        licenseTitle.getStyleClass().add("card-title");
        licenseStatus.getStyleClass().add("text-muted");
        licenseStatus.setWrapText(true);
        Button account = new Button("Open account on website");
        account.getStyleClass().add("btn-secondary");
        account.setOnAction(event -> openUrl("https://takeoutfix.pages.dev/profile"));
        licenseCard.getChildren().setAll(licenseTitle, licenseStatus, account);
        refreshLicenseDetails();
        profilePane.getChildren().addAll(identityCard, quotaCard, licenseCard, syncCard, keyringCard);
    }

    private void refreshLicenseDetails() {
        boolean enabled = userService != null && userService.isPaymentsEnabled();
        licenseCard.setVisible(enabled);
        licenseCard.setManaged(enabled);
        if (enabled) {
            licenseStatus.setText(userService.isSignedIn()
                    ? "Open your TakeoutFix account to check your current plan and purchase access."
                    : "Sign in with the account you used for your purchase.");
        }
    }

    private void buildGeneralPane() {
        generalPane.getChildren().clear();
        generalPane.getChildren().add(createSectionHeader("Appearance", "Choose how TakeoutFix looks."));

        VBox card = createCard();

        FlowPane comboRow = new FlowPane(12, 8);
        comboRow.setAlignment(Pos.CENTER_LEFT);
        Label comboLbl = new Label("Theme");
        comboLbl.setStyle("-fx-font-size: 13px; -fx-font-weight: 600;");
        comboLbl.getStyleClass().add("text-primary");

        ComboBox<AppTheme> themeCombo = new ComboBox<>();
        themeCombo.getItems().addAll(AppTheme.TAKEOUTFIX_DARK, AppTheme.TAKEOUTFIX_LIGHT);
        themeCombo.setValue(ThemeManager.getCurrentTheme());
        themeCombo.setPrefWidth(160);
        themeCombo.setMinHeight(36);
        comboLbl.setLabelFor(themeCombo);

        comboRow.getChildren().addAll(comboLbl, themeCombo);

        themeCombo.setOnAction(e -> {
            AppTheme selected = themeCombo.getValue();
            if (selected != null) {
                ThemeManager.setTheme(selected);
            }
        });

        ThemeManager.addListener(newTheme -> {
            Platform.runLater(() -> {
                if (themeCombo.getValue() != newTheme) {
                    themeCombo.setValue(newTheme);
                }
            });
        });

        card.getChildren().add(comboRow);
        generalPane.getChildren().add(card);
    }

    private void buildProcessingPane() {
        processingPane.getChildren().clear();
        processingPane.getChildren().add(createSectionHeader("Restoration Engine", "Local processing settings for photo and video metadata."));

        VBox card = createCard();

        VBox binBox = new VBox(6);
        Label binTitle = new Label("Photo & Video Engine");
        binTitle.setStyle("-fx-font-size: 16px; -fx-font-weight: 700; ");

        File bin = engine != null ? engine.getExifToolBinary() : null;
        String statusText = (bin != null && bin.exists())
                ? "Engine available"
                : "Engine unavailable";

        Label binStatus = new Label(statusText);
        binStatus.getStyleClass().add("text-muted");

        Label binDesc = new Label("The restore tool processes selected photos and videos on your device. Sign-in, account sync and update checks use an internet connection.");
        binDesc.setWrapText(true);
        binDesc.setStyle("-fx-font-size: 13.5px; ");
        binBox.getChildren().addAll(binTitle, binStatus, binDesc);

        card.getChildren().add(binBox);
        processingPane.getChildren().add(card);
    }

    private void buildUpdatesPane() {
        updatesPane.getChildren().clear();
        updatesPane.getChildren().add(createSectionHeader("Application Updates", "Check the latest release for your device."));

        VBox card = createCard();

        VBox verBox = new VBox(6);
        Label appVer = new Label("Installed version " + com.takeoutfix.shared.util.AppVersion.getVersion());
        appVer.getStyleClass().add("card-title");

        Label updateStatus = new Label("Not checked yet");
        updateStatus.getStyleClass().add("text-muted");
        updateStatus.setWrapText(true);
        verBox.getChildren().addAll(appVer, updateStatus);

        Button btnCheckNow = new Button("Check for Updates");
        btnCheckNow.getStyleClass().add("btn-primary");
        btnCheckNow.setStyle("-fx-font-size: 12px; -fx-font-weight: 700; -fx-padding: 6 16 6 16; -fx-cursor: hand;");
        btnCheckNow.setOnAction(e -> {
            updateStatus.setText("Checking for updates…");
            btnCheckNow.setDisable(true);
            new Thread(() -> {
                UpdateCheckerService ucs = new UpdateCheckerService();
                ucs.checkForUpdates();
                ucs.shutdown();
                Platform.runLater(() -> {
                    btnCheckNow.setDisable(false);
                    var info = ucs.getLatestUpdate();
                    if (info != null && info.isUpdateAvailable()) {
                        updateStatus.setText("Update available: " + info.versionTag());
                        if (showUpdate != null) {
                            showUpdate.accept(info);
                        } else if (getScene() != null) {
                            new FxOtaUpdateDialog((javafx.stage.Stage) getScene().getWindow(), info, null).show();
                        }
                    } else if (info == null) {
                        updateStatus.setText("Could not check for updates. Try again when online.");
                    } else {
                        updateStatus.setText("Up to date");
                    }
                });
            }).start();
        });

        card.getChildren().addAll(verBox, btnCheckNow);
        updatesPane.getChildren().add(card);
    }

    private void buildSafetyPane() {
        safetyPane.getChildren().clear();
        safetyPane.getChildren().add(createSectionHeader("File Safety & Preservation", "Protect your original export while restoring copies."));

        VBox card = createCard();

        VBox backupBox = createInfo("Keep your original export", "Choose a separate output folder and keep a backup of your original files.");
        VBox dryRunBox = createInfo("Preview matches", "Use Scan Archive on the restore screen to check for matching sidecars without restoring files.");
        VBox collisionBox = createInfo("Existing files", "Review the output and any errors after restoration before deleting your backup.");

        card.getChildren().addAll(backupBox, createDivider(), dryRunBox, createDivider(), collisionBox);
        safetyPane.getChildren().add(card);
    }

    private void buildStoragePane() {
        storagePane.getChildren().clear();
        storagePane.getChildren().add(createSectionHeader("Storage Locations", "Choose where restored files are saved."));

        VBox card = createCard();

        card.getChildren().add(createInfo("Output folder", "Select a separate output folder on the restore screen before starting."));
        storagePane.getChildren().add(card);
    }

    private void buildPrivacyPane() {
        privacyPane.getChildren().clear();
        privacyPane.getChildren().add(createSectionHeader("Privacy", "What stays on this computer and what uses the internet."));

        VBox card = createCard();

        VBox localBox = createInfo("Media processing", "TakeoutFix processes selected photos and videos on your computer.");
        VBox logsBox = createInfo("Activity and logs", "Activity History and restore logs are saved on this computer. A restore log can include filenames and folder paths.");
        VBox accountBox = createInfo("Online features", "Sign-in, account and usage sync, and update checks use the internet.");

        card.getChildren().addAll(localBox, createDivider(), logsBox, createDivider(), accountBox,
                createDivider(), PolicyLinks.create());
        privacyPane.getChildren().add(card);
    }

    private void buildAdvancedPane() {
        advancedPane.getChildren().clear();
        advancedPane.getChildren().add(createSectionHeader("Media Formats & Logs", "Review supported inputs and restoration diagnostics."));

        VBox card = createCard();

        VBox formatBox = new VBox(6);
        Label fTitle = new Label("Photos and metadata");
        fTitle.setStyle("-fx-font-size: 13px; -fx-font-weight: 600; ");

        Label fList = new Label("TakeoutFix matches supported photos and videos with their Takeout details. Support varies by format, so check a few restored files before importing them.");
        fList.setWrapText(true);
        fList.setStyle("-fx-font-size: 12px; -fx-padding: 8 12 8 12; -fx-background-radius: 6; -fx-border-color: #30313B; -fx-border-radius: 6;");
        formatBox.getChildren().addAll(fTitle, fList);

        card.getChildren().addAll(formatBox, new Separator(), createInfo("Diagnostics", "Use the restore screen to review and export the operation log."));
        advancedPane.getChildren().add(card);
    }

    private void buildSupportPane() {
        supportPane.getChildren().clear();
        supportPane.getChildren().add(createSectionHeader("Help & Support Center", "Get technical documentation, recovery assistance, and FAQ answers."));

        VBox card = createCard();

        VBox infoBox = new VBox(10);
        Label title = new Label("Need help?");
        title.setStyle("-fx-font-size: 15px; -fx-font-weight: 600; ");

        Label desc = new Label("Find step-by-step instructions and help with common restore problems.");
        desc.setWrapText(true);
        desc.setStyle("-fx-font-size: 13px; ");

        FlowPane actions = new FlowPane(10, 8);
        actions.setAlignment(Pos.CENTER_LEFT);

        Button btnSupportPage = new Button("Open Support & FAQ");
        btnSupportPage.setMinWidth(Region.USE_PREF_SIZE);
        btnSupportPage.getStyleClass().add("btn-primary");
        btnSupportPage.setGraphic(UiIcons.createSvgIcon(UiIcons.EXTERNAL_LINK, 13, "currentColor"));
        btnSupportPage.setStyle("-fx-font-size: 12px; -fx-padding: 8 16;");
        btnSupportPage.setOnAction(e -> openUrl("https://takeoutfix.pages.dev/support"));

        Button btnGuides = new Button("Browse Guides");
        btnGuides.setMinWidth(Region.USE_PREF_SIZE);
        btnGuides.getStyleClass().add("btn-secondary");
        btnGuides.setGraphic(UiIcons.createSvgIcon(UiIcons.GLOBE, 13, "currentColor"));
        btnGuides.setStyle("-fx-font-size: 12px; -fx-padding: 8 16;");
        btnGuides.setOnAction(e -> openUrl("https://takeoutfix.pages.dev/guides"));

        actions.getChildren().addAll(btnSupportPage, btnGuides);
        infoBox.getChildren().addAll(title, desc, actions);
        card.getChildren().add(infoBox);

        supportPane.getChildren().add(card);
    }

    private void buildAboutPane() {
        aboutPane.getChildren().clear();
        aboutPane.getChildren().add(createSectionHeader("About Google Takeout Restorer", "Open-source photography suite engineered for Google Takeout recovery."));

        VBox card = createCard();

        VBox brandBox = new VBox(6);
        Label appName = new Label("Google Takeout Restorer v" + com.takeoutfix.shared.util.AppVersion.getVersion());
        appName.setStyle("-fx-font-size: 16px; -fx-font-weight: 800; ");

        Label appSub = new Label("Restore available details to copies of your Takeout photos.");
        appSub.setStyle("-fx-font-size: 12px; ");

        FlowPane btnRow = new FlowPane(10, 8);
        btnRow.setAlignment(Pos.CENTER_LEFT);

        Button btnGithub = new Button("GitHub Repository");
        btnGithub.setMinWidth(Region.USE_PREF_SIZE);
        btnGithub.getStyleClass().add("btn-secondary");
        btnGithub.setGraphic(UiIcons.createSvgIcon(UiIcons.HISTORY, 13, "currentColor"));
        btnGithub.setStyle("-fx-font-size: 12px;");
        btnGithub.setOnAction(e -> openUrl("https://github.com/Rahul-Jena-2002/GooglePhotosTakeout"));

        Button btnSupport = new Button("Support & FAQ");
        btnSupport.setMinWidth(Region.USE_PREF_SIZE);
        btnSupport.getStyleClass().add("btn-secondary");
        btnSupport.setGraphic(UiIcons.createSvgIcon(UiIcons.EXTERNAL_LINK, 13, "currentColor"));
        btnSupport.setStyle("-fx-font-size: 12px;");
        btnSupport.setOnAction(e -> openUrl("https://takeoutfix.pages.dev/support"));

        Button btnSponsor = new Button("Sponsor Project");
        btnSponsor.setMinWidth(Region.USE_PREF_SIZE);
        btnSponsor.getStyleClass().add("btn-primary");
        btnSponsor.setGraphic(UiIcons.createSvgIcon(UiIcons.HEART, 13, "currentColor"));
        btnSponsor.setStyle("-fx-font-size: 12px;");
        btnSponsor.setOnAction(e -> openUrl("https://github.com/sponsors/Rahul-Jena-2002"));

        btnRow.getChildren().addAll(btnGithub, btnSupport, btnSponsor);
        brandBox.getChildren().addAll(appName, appSub, btnRow);

        card.getChildren().add(brandBox);
        aboutPane.getChildren().add(card);
    }

    private VBox createSectionHeader(String titleText, String subtitleText) {
        VBox box = new VBox(4);
        Label title = new Label(titleText);
        title.setWrapText(true);
        title.setStyle("-fx-font-size: 18px; -fx-font-weight: 700; ");
        title.getStyleClass().add("card-title");

        Label sub = new Label(subtitleText);
        sub.setWrapText(true);
        sub.setStyle("-fx-font-size: 13.5px; ");
        sub.getStyleClass().add("text-muted");

        box.getChildren().addAll(title, sub);
        return box;
    }

    private VBox createCard() {
        VBox card = new VBox(12);
        card.getStyleClass().add("inner-container");
        card.setPadding(new Insets(16));
        return card;
    }

    private Separator createDivider() {
        Separator sep = new Separator();
        sep.setStyle("-fx-opacity: 0.3;");
        return sep;
    }

    private VBox createInfo(String titleText, String descText) {
        VBox box = new VBox(5);
        Label title = new Label(titleText);
        title.setStyle("-fx-font-size: 14px; -fx-font-weight: 600; ");

        Label desc = new Label(descText);
        desc.setStyle("-fx-font-size: 13px; ");
        desc.getStyleClass().add("text-muted");
        desc.setWrapText(true);

        box.getChildren().addAll(title, desc);
        return box;
    }

    private void openUrl(String url) {
        try {
            java.awt.Desktop.getDesktop().browse(java.net.URI.create(url));
        } catch (Exception ignored) {}
    }
}

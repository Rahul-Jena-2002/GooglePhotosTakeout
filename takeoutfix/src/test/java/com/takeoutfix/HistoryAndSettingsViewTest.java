package com.takeoutfix;

import com.sun.net.httpserver.HttpServer;
import com.takeoutfix.restore.infrastructure.NativeExifToolEngine;
import com.takeoutfix.restore.infrastructure.ExtractionService;
import com.takeoutfix.shared.history.OperationHistoryService.OperationRecord;
import com.takeoutfix.shared.theme.AppTheme;
import com.takeoutfix.shared.theme.ThemeManager;
import com.takeoutfix.task.PersistentTaskFooter;
import com.takeoutfix.task.BackgroundTask;
import com.takeoutfix.task.TaskManager;
import com.takeoutfix.ui.fx.HistoryView;
import com.takeoutfix.ui.fx.AppMenuBar;
import com.takeoutfix.ui.fx.HeaderBar;
import com.takeoutfix.ui.fx.FxOtaUpdateDialog;
import com.takeoutfix.ui.fx.ProfileDashboardDialog;
import com.takeoutfix.ui.fx.PluginsView;
import com.takeoutfix.ui.fx.SettingsView;
import com.takeoutfix.ui.fx.SidebarNav;
import com.takeoutfix.ui.fx.TakeoutRestoreView;
import com.takeoutfix.ui.fx.WorkspaceType;
import com.takeoutfix.updates.UpdateCheckerService;
import com.takeoutfix.updates.UpdateVerifier;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.DatePicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ListView;
import javafx.scene.control.Label;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.MenuButton;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.effect.DropShadow;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@EnabledOnOs(OS.WINDOWS)
public class HistoryAndSettingsViewTest {

    @BeforeAll
    public static void initJfx() throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(() -> {
                Platform.setImplicitExit(false);
                latch.countDown();
            });
        } catch (IllegalStateException alreadyStarted) {
            try {
                Platform.setImplicitExit(false);
            } catch (Throwable ignored) {}
            latch.countDown();
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS));
    }

    @Test
    void optionalThemesUseSolidSurfacesAndSubtleCalendarShadows() throws Exception {
        var test = new java.util.concurrent.FutureTask<Void>(() -> {
            var stage = new Stage();
            try {
                for (AppTheme theme : List.of(AppTheme.INTELLIJ_LIGHT, AppTheme.INTELLIJ_DARK, AppTheme.CATPPUCCIN_FOREST)) {
                    var card = new StackPane(new Label("Activity history"));
                    card.getStyleClass().add("glass-card");
                    var datePicker = new DatePicker();
                    var root = new VBox(card, datePicker);
                    var scene = new Scene(root, 420, 280);
                    scene.getStylesheets().add(getClass().getResource(theme.getCssPath()).toExternalForm());
                    stage.setScene(scene);
                    stage.show();
                    root.applyCss();
                    if (theme == AppTheme.INTELLIJ_LIGHT) {
                        assertEquals(Color.web("#FCFCFD"), card.getBackground().getFills().getFirst().getFill());
                        assertNull(card.getEffect());
                    }
                    datePicker.show();
                    try {
                        var popup = Window.getWindows().stream()
                                .filter(window -> window instanceof javafx.stage.PopupWindow candidate
                                        && candidate.getOwnerWindow() == stage && window.isShowing())
                                .findFirst().orElseThrow();
                        popup.getScene().getRoot().applyCss();
                        var content = popup.getScene().getRoot().lookup(".date-picker-popup");
                        assertNotNull(content);
                        var shadow = (DropShadow) content.getEffect();
                        assertNotNull(shadow);
                        assertEquals(6.0, shadow.getRadius(), 0.01);
                        assertEquals(2.0, shadow.getOffsetY(), 0.01);
                    } finally {
                        datePicker.hide();
                    }
                }
            } finally {
                stage.hide();
            }
            return null;
        });
        Platform.runLater(test);
        test.get(10, TimeUnit.SECONDS);
    }

    @Test
    void topMenuRoutesToDesktopActionsAndHonorsCloseConfirmation() throws Exception {
        var test = new java.util.concurrent.FutureTask<Void>(() -> {
            var stage = new Stage();
            var workspace = new AtomicReference<WorkspaceType>();
            var helpAction = new java.util.concurrent.atomic.AtomicInteger();
            var updateAction = new java.util.concurrent.atomic.AtomicInteger();
            var closeRequest = new java.util.concurrent.atomic.AtomicInteger();
            var sidebar = new SidebarNav(workspace::set);
            var menu = new AppMenuBar(stage, sidebar, workspace::set, helpAction::incrementAndGet,
                    updateAction::incrementAndGet);
            stage.setScene(new Scene(new VBox(menu, sidebar), 480, 480));
            stage.setOnCloseRequest(event -> {
                closeRequest.incrementAndGet();
                event.consume();
            });
            stage.show();
            try {
                assertEquals(java.util.List.of("_File", "_Edit", "_View", "_Tools", "_Help"),
                        menu.getMenus().stream().map(javafx.scene.control.Menu::getText).toList());
                assertTrue(menu.getHeight() > 0);
                menu.getMenus().getFirst().getItems().get(1).fire();
                assertEquals(WorkspaceType.HISTORY, workspace.get());
                menu.getMenus().get(3).getItems().getFirst().fire();
                assertEquals(WorkspaceType.PLUGINS, workspace.get());
                assertNotNull(menu.getMenus().getLast().getItems().getFirst().getAccelerator());
                menu.getMenus().getLast().getItems().getFirst().fire();
                menu.getMenus().getLast().getItems().get(1).fire();
                assertEquals(java.util.List.of("Privacy Policy", "Terms of Service"),
                        menu.getMenus().getLast().getItems().stream().skip(6).map(javafx.scene.control.MenuItem::getText).toList());
                assertEquals(1, helpAction.get());
                assertEquals(1, updateAction.get());
                menu.getMenus().getFirst().getItems().getLast().fire();
                assertEquals(1, closeRequest.get());
                assertTrue(stage.isShowing());
            } finally {
                stage.hide();
            }
            return null;
        });
        Platform.runLater(test);
        test.get(10, TimeUnit.SECONDS);
    }

    @Test
    void headerShowsInstallOnlyAfterBackgroundVerification(@TempDir Path tempDir) throws Exception {
        byte[] payload = "Synthetic installer for the update test".getBytes(StandardCharsets.UTF_8);
        Path fixture = Files.write(tempDir.resolve("fixture.msi"), payload);
        var downloadStarted = new CountDownLatch(1);
        var allowDownload = new CountDownLatch(1);
        var updateReady = new CountDownLatch(1);
        var header = new AtomicReference<HeaderBar>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/fixture.msi", exchange -> {
            try (exchange) {
                downloadStarted.countDown();
                if (!allowDownload.await(10, TimeUnit.SECONDS)) return;
                exchange.sendResponseHeaders(200, payload.length);
                exchange.getResponseBody().write(payload);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();

        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/fixture.msi";
        var info = new UpdateCheckerService.UpdateInfo("v999.0.0", "Test release", "", "", url, true,
                UpdateVerifier.computeSha256(fixture.toFile()), payload.length, null);
        var setup = new java.util.concurrent.FutureTask<Void>(() -> {
            var checker = new UpdateCheckerService() {
                @Override public UpdateInfo getLatestUpdate() { return info; }
            };
            header.set(new HeaderBar(new Stage(), null, null, checker, null, null));
            var install = (Button) header.get().lookup(".install-update-btn");
            assertNotNull(install);
            assertTrue(!install.isVisible() && !install.isManaged());
            install.visibleProperty().addListener((observable, previous, visible) -> {
                if (visible) updateReady.countDown();
            });
            return null;
        });
        try {
            Platform.runLater(setup);
            setup.get(10, TimeUnit.SECONDS);
            assertTrue(downloadStarted.await(10, TimeUnit.SECONDS));
            allowDownload.countDown();
            assertTrue(updateReady.await(10, TimeUnit.SECONDS));
        } finally {
            allowDownload.countDown();
            server.stop(0);
            var cleanup = new java.util.concurrent.FutureTask<Void>(() -> {
                if (header.get() != null) header.get().discardUpdate();
                return null;
            });
            Platform.runLater(cleanup);
            cleanup.get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void updateDialogKeepsReleaseNotesAndManualActionReadable() throws Exception {
        var test = new java.util.concurrent.FutureTask<Void>(() -> {
            var owner = new Stage();
            owner.setScene(new Scene(new StackPane(), 800, 600));
            try {
                String paragraph = "This release improves metadata restoration and preserves the original export. ".repeat(20).trim();
                var info = new UpdateCheckerService.UpdateInfo("v999.0.0", "Test release", "https://github.com/", "## Changes\n" + paragraph,
                        null, true, null, 0L, null);
                for (String theme : java.util.List.of("light", "dark")) {
                    owner.getScene().getStylesheets().setAll(getClass().getResource("/css/takeoutfix-" + theme + ".css").toExternalForm());
                    var dialog = new FxOtaUpdateDialog(owner, info, null);
                    try {
                        dialog.show();
                        dialog.setWidth(480);
                        var root = dialog.getScene().getRoot();
                        root.applyCss();
                        root.layout();
                        var notes = (ScrollPane) root.lookup(".update-notes-scroll");
                        var paragraphs = ((VBox) notes.getContent()).getChildren();
                        assertEquals("Changes", ((Label) paragraphs.getFirst()).getText());
                        var body = (Label) paragraphs.getLast();
                        assertEquals(paragraph, body.getText());
                        assertTrue(body.isWrapText());
                        assertTrue(notes.isFitToWidth() && notes.getHbarPolicy() == ScrollPane.ScrollBarPolicy.NEVER);
                        var actions = root.lookupAll(".button").stream().map(Button.class::cast).toList();
                        var open = actions.stream().filter(button -> "Open release page".equals(button.getText())).findFirst().orElseThrow();
                        assertTrue(!open.isDisabled() && open.localToScene(open.getBoundsInLocal()).getMaxX() <= root.getScene().getWidth());
                        assertTrue(actions.stream().anyMatch(Button::isCancelButton));
                    } finally {
                        dialog.close();
                    }
                }
            } finally {
                owner.close();
            }
            return null;
        });
        Platform.runLater(test);
        test.get(10, TimeUnit.SECONDS);
    }

    @Test
    public void headerThemeMenuKeepsNativeSelectionInSync() throws InterruptedException {
        var failure = new AtomicReference<Throwable>();
        var finished = new CountDownLatch(1);
        Platform.runLater(() -> {
            var original = ThemeManager.getCurrentTheme();
            try {
                var header = new HeaderBar(null, null, null, null, null);
                var menu = (MenuButton) header.lookup(".theme-menu-btn");
                assertNotNull(menu);
                assertTrue(menu.isFocusTraversable());
                assertEquals(2, menu.getItems().size());
                var dark = (RadioMenuItem) menu.getItems().get(0);
                var light = (RadioMenuItem) menu.getItems().get(1);
                assertEquals("Dark", dark.getText());
                assertEquals("Light", light.getText());
                ThemeManager.setTheme(AppTheme.TAKEOUTFIX_DARK);
                assertTrue(dark.isSelected() && !light.isSelected());
                light.fire();
                assertEquals(AppTheme.TAKEOUTFIX_LIGHT, ThemeManager.getCurrentTheme());
                assertTrue(light.isSelected() && !dark.isSelected());
                assertEquals("Appearance, Light selected", menu.getAccessibleText());
                var scene = new Scene(header, 1200, 64);
                var offlineLabel = (Label) header.lookup(".offline-status");
                assertNotNull(offlineLabel);
                assertTrue(!offlineLabel.isVisible() && !offlineLabel.isManaged());
                var offlineField = HeaderBar.class.getDeclaredField("offline");
                offlineField.setAccessible(true);
                var offline = (javafx.beans.property.BooleanProperty) offlineField.get(header);
                offline.set(true);
                assertTrue(offlineLabel.isVisible() && offlineLabel.isManaged());
                assertEquals("Offline", offlineLabel.getText());
                offline.set(false);
                assertTrue(!offlineLabel.isVisible() && !offlineLabel.isManaged());

                var keyboardFocus = PseudoClass.getPseudoClass("focus-visible");
                for (String stylesheet : new String[]{"/css/takeoutfix-light.css", "/css/takeoutfix-dark.css"}) {
                    scene.getStylesheets().setAll(getClass().getResource(stylesheet).toExternalForm());
                    header.applyCss();
                    var idle = menu.getBorder().getStrokes().getFirst();
                    assertEquals(javafx.scene.paint.Color.TRANSPARENT, idle.getTopStroke());
                    menu.pseudoClassStateChanged(keyboardFocus, true);
                    header.applyCss();
                    var focused = menu.getBorder().getStrokes().getFirst();
                    assertTrue(!javafx.scene.paint.Color.TRANSPARENT.equals(focused.getTopStroke()));
                    assertEquals(6, focused.getRadii().getTopLeftHorizontalRadius());
                    assertEquals(idle.getWidths(), focused.getWidths());
                    menu.pseudoClassStateChanged(keyboardFocus, false);
                }
            } catch (Throwable error) {
                failure.set(error);
            } finally {
                ThemeManager.setTheme(original);
                finished.countDown();
            }
        });
        assertTrue(finished.await(10, TimeUnit.SECONDS));
        if (failure.get() != null) fail(failure.get());
    }

    @Test
    public void desktopFooterKeepsTasksAndTelemetryAvailableAtNarrowWidth() throws InterruptedException {
        var failure = new AtomicReference<Throwable>();
        var finished = new CountDownLatch(1);
        Platform.runLater(() -> {
            var manager = new TaskManager();
            try {
                var footer = new PersistentTaskFooter(manager, ignored -> {});
                var root = new StackPane(footer);
                var scene = new Scene(root, 360, 280);
                for (String stylesheet : new String[]{"/css/takeoutfix-light.css", "/css/takeoutfix-dark.css"}) {
                    scene.getStylesheets().setAll(getClass().getResource(stylesheet).toExternalForm());
                    root.applyCss();
                    root.layout();
                    var tasks = footer.lookupAll(".button").stream().filter(Button.class::isInstance)
                            .map(Button.class::cast).filter(button -> "Tasks".equals(button.getText())).findFirst().orElseThrow();
                    assertEquals("Show background tasks", tasks.getAccessibleText());
                    assertTrue(tasks.getWidth() > 0);
                    assertTrue(tasks.localToScene(tasks.getBoundsInLocal()).getMaxX() <= scene.getWidth());
                    assertNotNull(tasks.getGraphic());
                    var telemetry = (Label) footer.lookup(".task-footer-telemetry");
                    assertTrue(telemetry.getTooltip().getText().contains("JVM heap"));
                    tasks.fire();
                    assertEquals("Hide background tasks", tasks.getAccessibleText());
                    assertTrue(footer.lookupAll(".label").stream().filter(Label.class::isInstance)
                            .map(Label.class::cast).anyMatch(label -> "Background Tasks".equals(label.getText())));
                    tasks.fire();
                }
                var task = new BackgroundTask("Restore", "Restore sample", BackgroundTask.WorkloadType.IO_BOUND) {
                    @Override
                    protected void execute() {}
                };
                task.setProgress(0.42);
                manager.getActiveTasks().add(task);
                footer.refreshUi();
                footer.lookupAll(".button").stream().map(Button.class::cast)
                        .filter(button -> "Tasks".equals(button.getText())).findFirst().orElseThrow().fire();
                root.applyCss();
                root.layout();
                var labels = footer.lookupAll(".label").stream().filter(Label.class::isInstance).map(Label.class::cast).toList();
                assertTrue(labels.stream().anyMatch(label -> "42%".equals(label.getText())));
                assertTrue(labels.stream().anyMatch(label -> "1 active".equals(label.getText())));
                var pause = footer.lookupAll(".button").stream().map(Button.class::cast)
                        .filter(button -> "Pause".equals(button.getText())).findFirst().orElseThrow();
                assertTrue(pause.isDisabled());
                task.setState(BackgroundTask.TaskState.RUNNING);
                assertTrue(!pause.isDisabled());
                task.setState(BackgroundTask.TaskState.PAUSING);
                assertTrue(pause.isDisabled());
                task.setState(BackgroundTask.TaskState.PAUSED);
                assertEquals("Resume", pause.getText());
                assertTrue(!pause.isDisabled());
                task.setState(BackgroundTask.TaskState.CANCELLING);
                assertTrue(pause.isDisabled());
                assertTrue(labels.stream().anyMatch(label -> "Cancelling…".equals(label.getText())));
                root.getChildren().clear();
            } catch (Throwable error) {
                failure.set(error);
            } finally {
                manager.shutdown();
                finished.countDown();
            }
        });
        assertTrue(finished.await(10, TimeUnit.SECONDS));
        if (failure.get() != null) fail(failure.get());
    }

    @Test
    public void restoreViewRoutesEntriesToTheFilterableLogPanel() throws InterruptedException {
        var failure = new AtomicReference<Throwable>();
        var finished = new CountDownLatch(1);
        Platform.runLater(() -> {
            Stage stage = new Stage();
            try {
                var view = new TakeoutRestoreView(stage, new ExtractionService(), null, ignored -> {});
                Scene scene = new Scene(view, 900, 640);
                stage.setScene(scene);
                for (String stylesheet : new String[]{"/css/takeoutfix-light.css", "/css/takeoutfix-dark.css"}) {
                    scene.getStylesheets().setAll(getClass().getResource(stylesheet).toExternalForm());
                    view.applyCss();
                    view.layout();
                    Button start = (Button) view.lookup(".btn-primary");
                    assertNotNull(start);
                    assertEquals("Start Restoration", start.getText());
                    assertTrue(start.getWidth() > 0);
                    assertTrue(start.localToScene(start.getBoundsInLocal()).getMaxX() <= scene.getWidth());
                    assertEquals(900, scene.snapshot(null).getWidth());
                    var setup = (VBox) view.lookup(".restore-setup");
                    assertNotNull(setup);
                    var actionBar = view.lookup(".restore-action-bar");
                    assertNotNull(actionBar);
                    assertSame(start, actionBar.lookup(".btn-primary"));
                    var restoreScroll = (javafx.scene.control.ScrollPane) view.lookup(".restore-workspace-scroll");
                    var activity = (TitledPane) view.lookup(".restore-activity");
                    var options = (TitledPane) view.lookup(".restore-options");
                    assertTrue(!options.isExpanded() && options.isFocusTraversable());
                    assertTrue(!view.lookup(".restore-outcomes").isManaged());
                    assertTrue(view.lookup(".restore-drop-intro").isManaged());
                    var sample = (javafx.scene.control.Hyperlink) view.lookup(".restore-drop-intro .hyperlink");
                    assertEquals("Save sample ZIP…", sample.getText());
                    assertTrue(sample.isFocusTraversable() && sample.isVisible());
                    assertNotNull(sample.getOnAction());
                    for (int width : new int[]{560, 720, 1600, 900}) {
                        view.resize(width, 640);
                        view.layout();
                        assertTrue(setup.getWidth() <= 820);
                        assertTrue(start.localToScene(start.getBoundsInLocal()).getMaxX() <= width);
                        assertEquals(16, activity.getLayoutY() - (setup.getLayoutY() + setup.getHeight()), 0.5);
                        if (width == 1600) {
                            assertEquals(820, setup.getWidth(), 0.5);
                            var viewport = view.lookup(".restore-workspace-scroll").lookup(".viewport");
                            assertEquals(viewport.localToScene(viewport.getBoundsInLocal()).getCenterX(),
                                    setup.localToScene(setup.getBoundsInLocal()).getCenterX(), 1);
                        }
                    }
                    view.resize(560, 400);
                    view.layout();
                    restoreScroll.setVvalue(0);
                    var startBeforeScrolling = start.localToScene(start.getBoundsInLocal());
                    restoreScroll.setVvalue(1);
                    view.layout();
                    var startAfterScrolling = start.localToScene(start.getBoundsInLocal());
                    assertEquals(startBeforeScrolling.getMinY(), startAfterScrolling.getMinY(), 0.5);
                    assertTrue(startAfterScrolling.getMaxY() <= 400);
                    assertTrue(actionBar.getBoundsInParent().getMinY() >= restoreScroll.getBoundsInParent().getMaxY());
                    var folderCards = view.lookupAll(".inner-container").stream()
                            .filter(VBox.class::isInstance).map(VBox.class::cast)
                            .filter(card -> card.lookup(".path-display-box") != null).toList();
                    assertEquals(2, folderCards.size());
                    for (VBox card : folderCards) {
                        var normalBorder = card.getBorder();
                        var normalPadding = card.getPadding();
                        var dropTarget = PseudoClass.getPseudoClass("drop-target");
                        card.pseudoClassStateChanged(dropTarget, true);
                        view.applyCss();
                        assertEquals(javafx.scene.layout.BorderStrokeStyle.DASHED,
                                card.getBorder().getStrokes().getFirst().getTopStyle());
                        assertEquals(normalPadding, card.getPadding());
                        card.pseudoClassStateChanged(dropTarget, false);
                        view.applyCss();
                        assertEquals(normalBorder, card.getBorder());
                    }
                }
                var restoreButtons = view.lookupAll(".button").stream()
                        .filter(Button.class::isInstance).map(Button.class::cast).toList();
                for (String text : new String[]{"Pause", "Stop"}) {
                    Button button = restoreButtons.stream().filter(item -> text.equals(item.getText())).findFirst().orElseThrow();
                    assertTrue(!button.isVisible() && !button.isManaged());
                }
                for (String text : new String[]{"Scan Archive", "Open Output Folder"}) {
                    Button button = restoreButtons.stream().filter(item -> text.equals(item.getText())).findFirst().orElseThrow();
                    assertTrue(button.isDisabled());
                }
                var activityPane = (TitledPane) view.lookup(".restore-activity");
                assertEquals("Activity & logs", activityPane.getText());
                var logPanel = (VBox) activityPane.getContent();
                var toolbar = (FlowPane) logPanel.getChildren().get(0);
                var categories = (HBox) toolbar.getChildren().get(0);
                var items = (ListView<?>) ((StackPane) logPanel.getChildren().get(1)).getChildren().get(1);
                view.appendLog("SUCCESS", "Restored a photo");
                view.appendLog("warn", "Date estimated from nearby media.");
                view.appendLog("ERROR", "A file needs attention");
                Platform.runLater(() -> {
                    try {
                        assertEquals(3, items.getItems().size());
                        assertEquals("Activity & logs · 1 warning · 1 error", activityPane.getText());
                        var warnings = (Button) categories.getChildren().get(2);
                        assertEquals("Warnings (1)", warnings.getText());
                        warnings.fire();
                        assertEquals(1, items.getItems().size());
                        assertTrue(items.getItems().getFirst().toString().contains("Date estimated"));
                        Button failed = (Button) categories.getChildren().get(3);
                        assertEquals("Errors (1)", failed.getText());
                        failed.fire();
                        assertEquals(1, items.getItems().size());
                        assertTrue(items.getItems().getFirst().toString().contains("A file needs attention"));
                        TextField search = (TextField) toolbar.getChildren().get(1);
                        search.setText("does not match");
                        assertTrue(items.getItems().isEmpty());
                        var showResults = TakeoutRestoreView.class.getDeclaredMethod("showRestoreCompletionPopup",
                                java.io.File.class, boolean.class, boolean.class);
                        showResults.setAccessible(true);
                        showResults.invoke(view, new java.io.File("test-results"), false, true);
                        Stage summary = Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                                .filter(window -> window.getOwner() == stage).findFirst().orElseThrow();
                        var popup = (javafx.scene.control.DialogPane) summary.getScene().getRoot();
                        var review = popup.getButtonTypes().stream().filter(button -> "Review activity".equals(button.getText()))
                                .findFirst().orElseThrow();
                        ((Button) popup.lookupButton(review)).fire();
                        assertTrue(activityPane.isExpanded());
                        assertTrue(search.getText().isEmpty());
                        Button issues = (Button) categories.getChildren().get(4);
                        assertEquals("Issues (2)", issues.getText());
                        assertTrue(issues.getStyleClass().contains("log-tab-btn-active"));
                        assertEquals(2, items.getItems().size());
                        assertTrue(items.getItems().get(0).toString().contains("Date estimated"));
                        assertTrue(items.getItems().get(1).toString().contains("A file needs attention"));
                        ((Button) categories.getChildren().getFirst()).fire();
                        assertEquals(3, items.getItems().size());
                    } catch (Throwable error) {
                        failure.set(error);
                    } finally {
                        stage.close();
                        finished.countDown();
                    }
                });
            } catch (Throwable error) {
                failure.set(error);
                stage.close();
                finished.countDown();
            }
        });
        assertTrue(finished.await(15, TimeUnit.SECONDS));
        if (failure.get() != null) fail("Restore log panel failed", failure.get());
    }

    @Test
    void exportsTheBundledSampleWithoutReplacingAnExistingFile(@TempDir Path folder) throws Exception {
        var copy = TakeoutRestoreView.class.getDeclaredMethod("copySampleArchive", Path.class);
        copy.setAccessible(true);
        var sample = (Path) copy.invoke(null, folder);
        assertEquals(folder.resolve("takeout-sample.zip"), sample);
        try (var zip = new java.util.zip.ZipFile(sample.toFile())) {
            assertEquals(2, zip.stream().filter(entry -> entry.getName().endsWith(".jpg")).count());
            assertEquals(1, zip.stream().filter(entry -> entry.getName().endsWith(".json")).count());
        }
        Files.writeString(sample, "Existing file");
        var failure = assertThrows(java.lang.reflect.InvocationTargetException.class, () -> copy.invoke(null, folder));
        assertTrue(failure.getCause() instanceof java.nio.file.FileAlreadyExistsException);
        assertEquals("Existing file", Files.readString(sample));
        try (var files = Files.list(folder)) {
            assertEquals(1, files.count());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void startRestorationReviewsRealScanBeforeWriting(boolean dark, @TempDir Path fixture) throws Exception {
        Path source = Files.createDirectory(fixture.resolve("Takeout"));
        Path output = Files.createDirectory(fixture.resolve("Output"));
        Files.writeString(source.resolve("matched.jpg"), "sample media");
        Files.writeString(source.resolve("matched.jpg.json"), "{\"title\":\"matched.jpg\"}");
        Files.writeString(source.resolve("unmatched.jpg"), "untouched sample");
        var failure = new AtomicReference<Throwable>();
        var finished = new CountDownLatch(1);

        Platform.runLater(() -> {
            Stage owner = new Stage();
            var manager = new TaskManager();
            try {
                var view = new TakeoutRestoreView(owner, new ExtractionService(), null, ignored -> {});
                var scene = new Scene(view, 560, 640);
                var theme = dark ? AppTheme.TAKEOUTFIX_DARK : AppTheme.TAKEOUTFIX_LIGHT;
                scene.getStylesheets().add(getClass().getResource(theme.getCssPath()).toExternalForm());
                owner.setScene(scene);
                owner.show();
                var selectSource = TakeoutRestoreView.class.getDeclaredMethod("setSourceFile", java.io.File.class);
                var selectOutput = TakeoutRestoreView.class.getDeclaredMethod("setDestinationFile", java.io.File.class);
                selectSource.setAccessible(true);
                selectOutput.setAccessible(true);
                selectSource.invoke(view, source.toFile());
                var sourceCard = view.lookup(".restore-source-card");
                assertTrue(!sourceCard.lookup(".restore-drop-intro").isManaged());
                assertTrue(sourceCard.lookup(".path-display-box").isManaged());
                selectOutput.invoke(view, output.toFile());
                Button start = (Button) view.lookup(".btn-primary");
                assertTrue(!start.isDisabled(), "Start must be enabled after selecting both folders");
                var telemetry = (FlowPane) view.lookup(".restore-telemetry");
                assertNotNull(telemetry);
                assertTrue(!telemetry.isManaged());
                start.fire();

                var waitForReview = new javafx.animation.Timeline();
                waitForReview.getKeyFrames().add(new javafx.animation.KeyFrame(javafx.util.Duration.millis(50), event -> {
                    var window = Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                            .filter(candidate -> candidate.getOwner() == owner && "Review restore".equals(candidate.getTitle()))
                            .findFirst();
                    if (window.isEmpty()) return;
                    waitForReview.stop();
                    Stage summary = window.orElseThrow();
                    try {
                        var popup = (javafx.scene.control.DialogPane) summary.getScene().getRoot();
                        assertTrue(popup.getContentText().contains("Photos and videos: 2"));
                        assertTrue(popup.getContentText().contains("With matching JSON: 1"));
                        assertTrue(popup.getContentText().contains("Without matching JSON: 1"));
                        var outcomes = view.lookup(".restore-outcomes");
                        assertTrue(outcomes.isVisible());
                        view.applyCss();
                        view.layout();
                        assertTrue(telemetry.isVisible() && telemetry.isManaged());
                        assertEquals("Restore progress", view.lookup(".restore-setup .progress-bar").getAccessibleText());
                        assertEquals(List.of("Elapsed time", "Processing speed", "Estimated time left", "Media processed"),
                                telemetry.getChildren().stream().map(VBox.class::cast)
                                        .map(metric -> ((Label) metric.getChildren().getFirst()).getText()).toList());
                        for (var child : telemetry.getChildren()) {
                            var metric = (VBox) child;
                            var name = (Label) metric.getChildren().getFirst();
                            var value = (Label) name.getLabelFor();
                            assertSame(metric.getChildren().getLast(), value);
                            assertEquals(14, value.getFont().getSize(), 0.01);
                            assertTrue(metric.getBoundsInParent().getMaxX() <= telemetry.getWidth() + 0.5);
                        }
                        var reviewed = outcomes.lookupAll(".label").stream().map(Label.class::cast)
                                .filter(label -> "Needs review".equals(label.getText())).findFirst().orElseThrow();
                        assertEquals("1", ((Label) reviewed.getLabelFor()).getText());
                        assertEquals("2", outcomes.lookupAll(".label").stream().map(Label.class::cast)
                                .filter(label -> "Scanned".equals(label.getText())).map(Label::getLabelFor)
                                .map(Label.class::cast).findFirst().orElseThrow().getText());
                        assertTrue(popup.getContentText().contains(output.resolve("TakeoutFix Restore/Takeout").toString()));
                        var back = popup.getButtonTypes().stream().filter(button -> "Go back".equals(button.getText()))
                                .findFirst().orElseThrow();
                        ((Button) popup.lookupButton(back)).fire();
                        try (var results = Files.list(output)) {
                            assertEquals(0, results.count());
                        }
                    } catch (Throwable problem) {
                        failure.set(problem);
                    } finally {
                        summary.hide();
                        owner.close();
                        manager.shutdown();
                        finished.countDown();
                    }
                }));
                waitForReview.setCycleCount(100);
                waitForReview.setOnFinished(event -> {
                    failure.set(new AssertionError("The review did not open after scanning."));
                    owner.close();
                    manager.shutdown();
                    finished.countDown();
                });
                waitForReview.play();
            } catch (Throwable problem) {
                failure.set(problem);
                owner.close();
                manager.shutdown();
                finished.countDown();
            }
        });

        assertTrue(finished.await(10, TimeUnit.SECONDS));
        if (failure.get() != null) fail("Desktop restore review failed", failure.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void accountDialogUsesThemeColorsAndShowsHardwareLabelsForGuest(boolean dark) throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            Stage owner = new Stage();
            ProfileDashboardDialog dialog = null;
            try {
                Scene ownerScene = new Scene(new StackPane());
                AppTheme theme = dark ? AppTheme.TAKEOUTFIX_DARK : AppTheme.TAKEOUTFIX_LIGHT;
                ownerScene.getStylesheets().add(getClass().getResource(theme.getCssPath()).toExternalForm());
                owner.setScene(ownerScene);
                dialog = new ProfileDashboardDialog(owner, null, null);
                VBox root = (VBox) dialog.getScene().getRoot();
                root.applyCss();
                var avatar = (Label) ((HBox) root.getChildren().getFirst()).getChildren().getFirst();
                assertEquals(Color.web(dark ? "#3B344A" : "#EAE3F8"), avatar.getBackground().getFills().getFirst().getFill());
                var stats = root.getChildren().stream().filter(GridPane.class::isInstance).map(GridPane.class::cast).findFirst().orElseThrow();
                for (var child : stats.getChildren()) {
                    var tile = (VBox) child;
                    assertEquals(Color.web(dark ? "#222629" : "#F1F3F2"), tile.getBackground().getFills().getFirst().getFill());
                    var label = (Label) tile.getChildren().getFirst();
                    assertEquals(Color.web(dark ? "#B4BDC3" : "#4E6268"), label.getTextFill());
                }
                VBox system = (VBox) root.getChildren().stream()
                        .filter(node -> node instanceof VBox box && box.getChildren().stream()
                                .anyMatch(child -> child instanceof Label label && label.getText().startsWith("Processor:")))
                        .findFirst().orElseThrow();
                assertTrue(system.getChildren().stream().anyMatch(node -> node instanceof Label label && label.getText().startsWith("System RAM:")));
                assertTrue(system.getChildren().stream().anyMatch(node -> node instanceof Label label && label.getText().startsWith("Memory modules:")));
            } catch (Throwable t) {
                error.set(t);
            } finally {
                if (dialog != null) dialog.close();
                owner.close();
                latch.countDown();
            }
        });
        assertTrue(latch.await(15, TimeUnit.SECONDS));
        if (error.get() != null) fail("Account dialog failed: " + error.get());
    }

    @Test
    public void historyRendersAndDistinguishesLogsFromRestoreResults(@TempDir Path home) throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Path logs = Files.createDirectories(home.resolve(".takeoutfix/activity/guest"));
        Path legacyLogs = Files.createDirectories(home.resolve("TakeoutFix/logs"));
        Files.writeString(legacyLogs.resolve("legacy-account-data.log"), "Unowned fixture\n");
        Files.writeString(logs.resolve("history-test-info.log"), "Errors: 0\n");
        Files.writeString(logs.resolve("history-test-error.log"), "[ERROR] could not write a copy\n");
        Path duplicateLog = Files.writeString(logs.resolve("dedup-fixture.log"), "Scan finished\n");

        Platform.runLater(() -> {
            String previousHome = System.getProperty("user.home");
            try {
                System.setProperty("user.home", home.toString());
                HistoryView view = new HistoryView();
                Scene scene = new Scene(view, 760, 540);
                scene.setUserAgentStylesheet(new atlantafx.base.theme.PrimerLight().getUserAgentStylesheet());
                scene.getStylesheets().add(getClass().getResource("/css/takeoutfix-light.css").toExternalForm());
                view.applyCss();
                view.layout();
                var filters = (FlowPane) view.lookup(".operation-filters");
                assertTrue(filters.isVisible() && filters.isManaged());
                var buttons = filters.getChildren().stream().map(ToggleButton.class::cast).toList();
                assertEquals(java.util.List.of("All", "Restore", "Duplicates"), buttons.stream().map(ToggleButton::getText).toList());
                buttons.getLast().fire();
                var records = (ListView<?>) view.lookup(".list-view");
                assertEquals(1, records.getItems().size());
                assertEquals("dedup-fixture.log", ((HistoryView.ActivityRecord) records.getItems().getFirst()).getId());
                var refresh = view.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                        .filter(button -> "Refresh".equals(button.getText())).findFirst().orElseThrow();
                refresh.fire();
                assertTrue(((ToggleButton) filters.getChildren().getLast()).isSelected());
                Files.delete(duplicateLog);
                refresh.fire();
                assertTrue(!filters.isVisible() && !filters.isManaged());

                for (String stylesheet : new String[]{"/css/takeoutfix-light.css", "/css/takeoutfix-dark.css"}) {
                    scene.getStylesheets().setAll(getClass().getResource(stylesheet).toExternalForm());
                    view.applyCss();
                    view.layout();
                    TextField search = (TextField) view.lookup(".text-field");
                    var historyPanel = (javafx.scene.layout.Region) view.lookup(".glass-card");
                    assertNotNull(historyPanel);
                    assertNull(historyPanel.getEffect());
                    String expectedFill = stylesheet.endsWith("light.css") ? "#F6F8F7" : "#272B2E";
                    assertEquals(javafx.scene.paint.Color.web(expectedFill), historyPanel.getBackground().getFills().getFirst().getFill());
                    search.setText("history-test");
                    var entries = records.getItems().stream().map(HistoryView.ActivityRecord.class::cast).toList();
                    assertEquals(2, entries.size());
                    assertEquals("Log only", entries.stream().filter(item -> item.getId().endsWith("info.log")).findFirst().orElseThrow().getStatus());
                    assertEquals("Needs Review", entries.stream().filter(item -> item.getId().endsWith("error.log")).findFirst().orElseThrow().getStatus());
                    assertTrue(entries.stream().allMatch(item -> item.getBytes() == 0));
                    search.setText("no-such-test-entry");
                    assertTrue(records.getItems().isEmpty());
                    assertEquals("No operations match your search or filter.",
                            ((Label) ((VBox) records.getPlaceholder()).getChildren().getFirst()).getText());
                    assertEquals(760, scene.snapshot(null).getWidth());
                }

                String title = "Restore \"C:\\Photos\"";
                String summary = "Restored café.jpg\nReview:\tC:\\Photos\\東京.jpg";
                Instant time = Instant.parse("2026-01-01T00:00:00Z");
                var operation = new OperationRecord("report-fixture", title, "SUCCESS", time, time, 2, 123, summary);
                var map = HistoryView.class.getDeclaredMethod("mapOpRecordToActivity", OperationRecord.class, java.io.File.class);
                map.setAccessible(true);
                var entry = (HistoryView.ActivityRecord) map.invoke(view, operation, logs.resolve("history-test-info.log").toFile());
                var export = HistoryView.class.getDeclaredMethod("writeReport", Path.class, HistoryView.ActivityRecord.class);
                export.setAccessible(true);
                Path reportPath = home.resolve("report.txt");
                export.invoke(null, reportPath, entry);
                String report = Files.readString(reportPath);
                assertTrue(report.contains("Summary: " + summary));
                var rawLog = new org.json.JSONObject(report.substring(report.indexOf("\nRaw log\n") + "\nRaw log\n".length()));
                assertEquals(title, rawLog.getString("operation"));
                assertEquals(summary, rawLog.getString("summary"));
                assertEquals(2, rawLog.getLong("itemsProcessed"));
                var writeFailure = assertThrows(java.lang.reflect.InvocationTargetException.class, () -> export.invoke(null, home, entry));
                assertTrue(writeFailure.getCause() instanceof java.io.IOException);

                ((TextField) view.lookup(".text-field")).clear();
                assertEquals(2, records.getItems().size());
                com.takeoutfix.auth.UserController.syncUser(java.util.Map.of(
                        "uid", "history-fixture", "email", "history@example.invalid", "idToken", "fixture"));
                Path owner = com.takeoutfix.auth.UserController.activityDirectory();
                var accountHistory = new com.takeoutfix.shared.history.OperationHistoryService(
                        owner.resolve("operations_history.json").toFile());
                accountHistory.recordOperation("Account fixture", "SUCCESS", time, time, 1, 1, "Saved run");
                view.refreshActivityOwner();
                assertEquals(1, records.getItems().size());
                assertEquals("Account fixture", ((HistoryView.ActivityRecord) records.getItems().getFirst()).getTitle());
                com.takeoutfix.auth.UserController.logout();
                view.refreshActivityOwner();
                assertEquals(2, records.getItems().size());
                assertTrue(Files.exists(legacyLogs.resolve("legacy-account-data.log")));
            } catch (Throwable t) {
                error.set(t);
            } finally {
                com.takeoutfix.auth.UserController.logout();
                System.setProperty("user.home", previousHome);
                latch.countDown();
            }
        });

        assertTrue(latch.await(15, TimeUnit.SECONDS));
        if (error.get() != null) {
            error.get().printStackTrace();
            fail("HistoryView instantiation failed: " + error.get().getMessage());
        }
    }

    @Test
    void historyFitsLongRowsInsideTheListViewport(@TempDir Path folder) throws Exception {
        var auditFile = Files.writeString(folder.resolve("activity.log"), "Test restore report").toFile();
        String title = "Restore a Takeout export with a long title that reaches the status badge";
        String summary = "Review the files with missing dates before importing restored copies into your photo library.";
        var test = new java.util.concurrent.FutureTask<Void>(() -> {
            for (String theme : java.util.List.of("light", "dark")) {
                var view = new HistoryView();
                var scene = new Scene(view, 760, 540);
                scene.setUserAgentStylesheet("dark".equals(theme)
                        ? new atlantafx.base.theme.PrimerDark().getUserAgentStylesheet()
                        : new atlantafx.base.theme.PrimerLight().getUserAgentStylesheet());
                scene.getStylesheets().add(getClass().getResource("/css/takeoutfix-" + theme + ".css").toExternalForm());
                view.applyCss();
                view.layout();

                @SuppressWarnings("unchecked")
                var records = (ListView<HistoryView.ActivityRecord>) view.lookup(".list-view");
                assertNotNull(records);
                var rows = javafx.collections.FXCollections.<HistoryView.ActivityRecord>observableArrayList();
                for (int i = 0; i < 28; i++) {
                    rows.add(new HistoryView.ActivityRecord("restore-" + i, "RESTORE", title, "Needs Review", "-color-warning-fg",
                            summary, "2026-11-26 09:33", "45s", "120.6 MB", auditFile));
                }
                records.setItems(rows);
                scene.snapshot(null);
                var cell = records.lookupAll(".list-cell").stream()
                        .map(node -> (javafx.scene.control.ListCell<?>) node)
                        .filter(row -> row.getItem() == rows.getFirst()).findFirst().orElseThrow();
                var graphic = (VBox) cell.getGraphic();
                var heading = (HBox) graphic.getChildren().getFirst();
                var badge = (Label) heading.getChildren().getLast();
                var wrappedSummary = (Label) graphic.getChildren().get(1);
                assertTrue(badge.getWidth() + 1 >= badge.prefWidth(-1), theme);
                var warningColor = javafx.scene.paint.Color.web("dark".equals(theme) ? "#D7BC84" : "#8A4C16");
                assertEquals(warningColor, badge.getTextFill());
                records.getSelectionModel().selectFirst();
                view.applyCss();
                var detailTitle = view.lookupAll(".card-title").stream()
                        .filter(node -> node instanceof Label label && title.equals(label.getText()))
                        .findFirst().orElseThrow();
                var detailBadge = (Label) ((HBox) detailTitle.getParent()).getChildren().getLast();
                assertEquals("Needs Review", detailBadge.getText());
                assertEquals(warningColor, detailBadge.getTextFill());
                var completed = new HistoryView.ActivityRecord("complete", "RESTORE", title, "Completed", "-color-success-fg",
                        summary, "2026-11-26 09:34", "45s", "120.6 MB", auditFile);
                rows.set(1, completed);
                records.getSelectionModel().select(1);
                view.applyCss();
                assertEquals("Completed", detailBadge.getText());
                assertEquals(javafx.scene.paint.Color.web("dark".equals(theme) ? "#8CC4A0" : "#276939"), detailBadge.getTextFill());
                assertTrue(graphic.getWidth() <= cell.getWidth(), theme);
                assertTrue(wrappedSummary.getHeight() > wrappedSummary.prefHeight(2000), theme);
                assertTrue(wrappedSummary.getHeight() + 1 >= wrappedSummary.prefHeight(wrappedSummary.getWidth()), theme);
                assertTrue(cell.getAccessibleText().contains(summary), theme);
                assertTrue(records.lookupAll(".scroll-bar").stream()
                        .map(node -> (javafx.scene.control.ScrollBar) node)
                        .noneMatch(bar -> bar.isVisible()
                                && bar.getOrientation() == javafx.geometry.Orientation.HORIZONTAL), theme);
                records.getSelectionModel().clearSelection();
                assertTrue(!detailBadge.isVisible() && !detailBadge.isManaged(), theme);
            }
            return null;
        });
        Platform.runLater(test);
        test.get(15, TimeUnit.SECONDS);
    }

    @Test
    void historyOpensExactRestoreReportAndFiltersEntries(@TempDir Path folder) throws Exception {
        Path report = Files.writeString(folder.resolve("restoration_log-" + java.util.UUID.randomUUID() + ".log"),
                """
                [2026-11-26 10:00:01] [SUCCESS] Restored beach.jpg
                [2026-11-26 10:00:02] [WARN] No sidecar for beach.jpg
                [2026-11-26 10:00:03] [ERROR] Failed to copy lake.mp4
                """);
        var checked = new java.util.concurrent.CompletableFuture<Void>();
        var setup = new java.util.concurrent.FutureTask<Void>(() -> {
            var stage = new Stage();
            var view = new HistoryView();
            var scene = new Scene(view, 920, 620);
            scene.setUserAgentStylesheet(new atlantafx.base.theme.PrimerLight().getUserAgentStylesheet());
            scene.getStylesheets().add(getClass().getResource("/css/takeoutfix-light.css").toExternalForm());
            stage.setScene(scene);
            stage.show();
            try {
                var time = Instant.now();
                var operation = new OperationRecord("report-fixture", "Fix Google Photos", "NEEDS_REVIEW",
                        time, time, 1, 123, "One file needs review.", report.toString());
                var map = HistoryView.class.getDeclaredMethod("mapOpRecordToActivity", OperationRecord.class, java.io.File.class);
                map.setAccessible(true);
                var entry = (HistoryView.ActivityRecord) map.invoke(view, operation, report.toFile());
                var display = HistoryView.class.getDeclaredMethod("displayRecord", HistoryView.ActivityRecord.class);
                display.setAccessible(true);
                display.invoke(view, entry);
                stage.getScene().getRoot().applyCss();
                view.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                        .filter(button -> "View restore report".equals(button.getText())).findFirst().orElseThrow().fire();
                var dialog = Window.getWindows().stream().filter(window -> window instanceof Stage popup
                        && "Restore report".equals(popup.getTitle())).findFirst().orElseThrow();
                var search = (TextField) dialog.getScene().lookup(".text-field");
                var levels = (ComboBox<?>) dialog.getScene().lookup(".combo-box");
                var entries = (ListView<?>) dialog.getScene().lookup("#restore-report-entries");
                search.disabledProperty().addListener((obs, wasDisabled, disabled) -> {
                    if (disabled) return;
                    try {
                        assertEquals(3, entries.getItems().size());
                        search.setText("BEACH.JPG");
                        assertEquals(2, entries.getItems().size());
                        levels.getSelectionModel().select(2);
                        assertEquals(1, entries.getItems().size());
                        assertTrue(entries.getItems().getFirst().toString().contains("[WARN]"));
                        levels.getSelectionModel().select(3);
                        assertTrue(entries.getItems().isEmpty());
                        checked.complete(null);
                    } catch (Throwable failure) {
                        checked.completeExceptionally(failure);
                    } finally {
                        Platform.runLater(() -> {
                            dialog.hide();
                            stage.hide();
                        });
                    }
                });
            } catch (Throwable failure) {
                stage.hide();
                checked.completeExceptionally(failure);
            }
            return null;
        });
        Platform.runLater(setup);
        setup.get(10, TimeUnit.SECONDS);
        checked.get(10, TimeUnit.SECONDS);
    }

    @Test
    public void duplicatesOpensFromSidebarWithoutChangingWorkspace() throws InterruptedException {
        var failure = new AtomicReference<Throwable>();
        var finished = new CountDownLatch(1);
        Platform.runLater(() -> {
            Stage owner = new Stage();
            Stage dialog = null;
            try {
                var workspaceChanges = new java.util.ArrayList<>();
                var sidebar = new SidebarNav(workspaceChanges::add);
                owner.setScene(new Scene(sidebar));
                owner.show();
                var navButtons = sidebar.lookupAll(".nav-button").stream()
                        .filter(Button.class::isInstance).map(Button.class::cast).toList();
                Button duplicates = navButtons.stream()
                        .filter(button -> "Find duplicates".equals(button.getText())).findFirst().orElseThrow();
                Button restore = navButtons.stream()
                        .filter(button -> "Restore Metadata".equals(button.getText())).findFirst().orElseThrow();
                assertTrue(restore.getStyleClass().contains("nav-button-selected"));
                duplicates.fire();
                dialog = Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                        .filter(window -> window.getOwner() == owner).findFirst().orElseThrow();
                assertEquals("Find duplicates", dialog.getTitle());
                assertTrue(dialog.isShowing());
                assertEquals(java.util.Set.of(duplicates), sidebar.lookupAll(".nav-button-selected"));
                var scene = dialog.getScene();
                var content = ((VBox) scene.getRoot()).getChildren().getFirst();
                var results = scene.lookup(".list-view");
                var progress = scene.lookup(".progress-indicator");
                assertTrue(results.isManaged() && !results.isVisible());
                assertTrue(progress.isManaged() && !progress.isVisible());
                assertEquals(0.0, content.getTranslateY(), 0.01);
                var choose = scene.getFocusOwner();
                assertTrue(choose instanceof Button button && "Choose folder".equals(button.getText()));
                scene.getRoot().layout();
                double chooseY = choose.localToScene(0, 0).getY();
                results.setVisible(true);
                progress.setVisible(true);
                scene.getRoot().layout();
                assertEquals(chooseY, choose.localToScene(0, 0).getY(), 0.01);
                assertTrue(workspaceChanges.isEmpty());
                dialog.close();
                assertEquals(java.util.Set.of(restore), sidebar.lookupAll(".nav-button-selected"));

                sidebar.select(WorkspaceType.HISTORY, false);
                duplicates.fire();
                dialog = Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                        .filter(window -> window.getOwner() == owner).findFirst().orElseThrow();
                assertEquals(java.util.Set.of(duplicates), sidebar.lookupAll(".nav-button-selected"));
                dialog.close();
                var selected = (Button) sidebar.lookup(".nav-button-selected");
                assertEquals("Activity History", selected.getText());
                assertTrue(workspaceChanges.isEmpty());
            } catch (Throwable problem) {
                failure.set(problem);
            } finally {
                if (dialog != null) dialog.close();
                owner.close();
                finished.countDown();
            }
        });
        assertTrue(finished.await(10, TimeUnit.SECONDS));
        if (failure.get() != null) fail("Could not open the duplicate scan dialog", failure.get());
    }

    @Test
    public void pluginsCanOpenTheFolderComparison() throws InterruptedException {
        var failure = new AtomicReference<Throwable>();
        var finished = new CountDownLatch(1);
        Platform.runLater(() -> {
            Stage owner = new Stage();
            try {
                var routes = new java.util.ArrayList<WorkspaceType>();
                var sidebar = new SidebarNav(routes::add);
                var plugins = new PluginsView(owner);
                var root = new javafx.scene.layout.BorderPane(plugins, null, null, null, sidebar);
                var scene = new Scene(root, 1000, 640);
                owner.setScene(scene);
                owner.show();
                var nav = sidebar.lookupAll(".nav-button").stream().map(Button.class::cast)
                        .filter(button -> "Plugins".equals(button.getText())).findFirst().orElseThrow();
                nav.fire();
                assertEquals(java.util.List.of(WorkspaceType.PLUGINS), routes);
                for (String stylesheet : new String[]{"/css/takeoutfix-light.css", "/css/takeoutfix-dark.css"}) {
                    scene.getStylesheets().setAll(getClass().getResource(stylesheet).toExternalForm());
                    root.applyCss();
                    root.layout();
                    assertEquals(1000, scene.snapshot(null).getWidth());
                    var content = (VBox) plugins.lookup(".plugin-content");
                    assertTrue(content.getWidth() <= 820);
                    assertEquals(2, plugins.lookupAll(".plugin-row").size());
                    var find = plugins.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                            .filter(button -> "Open Duplicate Finder".equals(button.getAccessibleText())).findFirst().orElseThrow();
                    assertEquals("Find duplicates", find.getText());
                    find.fire();
                    Stage finder = Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                            .filter(window -> window.getOwner() == owner).findFirst().orElseThrow();
                    try {
                        assertEquals("Find duplicates", finder.getTitle());
                        assertEquals(java.util.Set.of(nav), sidebar.lookupAll(".nav-button-selected"));
                    } finally {
                        finder.close();
                    }
                    var open = plugins.lookupAll(".button").stream().map(Button.class::cast)
                            .filter(button -> "Open Compare Folders".equals(button.getAccessibleText())).findFirst().orElseThrow();
                    open.fire();
                    Stage comparison = Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                            .filter(window -> window.getOwner() == owner).findFirst().orElseThrow();
                    try {
                        assertEquals("Compare folders", comparison.getTitle());
                        var compare = comparison.getScene().getRoot().lookupAll(".button").stream().map(Button.class::cast)
                                .filter(button -> "Compare".equals(button.getText())).findFirst().orElseThrow();
                        assertTrue(compare.isDisabled());
                        assertEquals(java.util.Set.of(nav), sidebar.lookupAll(".nav-button-selected"));
                    } finally {
                        comparison.close();
                    }
                }
            } catch (Throwable problem) {
                failure.set(problem);
            } finally {
                owner.close();
                finished.countDown();
            }
        });
        assertTrue(finished.await(15, TimeUnit.SECONDS));
        if (failure.get() != null) fail("Could not launch Compare Folders", failure.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"differences", "matching", "empty"})
    void folderComparisonShowsEachOutcome(String outcome, @TempDir Path fixture) throws Exception {
        Path original = Files.createDirectory(fixture.resolve("original"));
        Path backup = Files.createDirectory(fixture.resolve("backup"));
        if (!outcome.equals("empty")) {
            for (Path folder : new Path[]{original, backup}) {
                Files.writeString(folder.resolve("same.jpg"), "same");
            }
        }
        if (outcome.equals("differences")) {
            Files.writeString(original.resolve("changed.jpg"), "original");
            Files.writeString(backup.resolve("changed.jpg"), "backup");
            Files.writeString(original.resolve("missing.jpg"), "only in original");
            Files.writeString(backup.resolve("extra.jpg"), "only in backup");
        }
        var completion = new java.util.concurrent.CompletableFuture<Void>();
        Platform.runLater(() -> {
            Stage owner = new Stage();
            try {
                var plugins = new PluginsView(owner);
                var scene = new Scene(plugins, 900, 640);
                scene.getStylesheets().add(getClass().getResource("/css/takeoutfix-light.css").toExternalForm());
                owner.setScene(scene);
                owner.show();
                var open = plugins.lookupAll(".button").stream().map(Button.class::cast)
                        .filter(button -> "Open Compare Folders".equals(button.getAccessibleText())).findFirst().orElseThrow();
                open.fire();
                var dialog = Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                        .filter(window -> window.getOwner() == owner).findFirst().orElseThrow();
                for (var entry : java.util.Map.of("original", original, "backup", backup).entrySet()) {
                    var field = dialog.getClass().getDeclaredField(entry.getKey());
                    field.setAccessible(true);
                    @SuppressWarnings("unchecked")
                    var selected = (javafx.beans.property.ObjectProperty<java.io.File>) field.get(dialog);
                    selected.set(entry.getValue().toFile());
                }
                var compare = dialog.getScene().getRoot().lookupAll(".button").stream().map(Button.class::cast)
                        .filter(button -> "Compare".equals(button.getText())).findFirst().orElseThrow();
                compare.fire();
                assertTrue(compare.isDisabled());
                assertEquals("Comparing…", compare.getText());
                compare.disabledProperty().addListener((observable, previous, disabled) -> {
                    if (disabled) return;
                    try {
                        var summary = dialog.getScene().lookup(".comparison-summary");
                        var paths = dialog.getScene().getRoot().lookupAll(".label").stream()
                                .map(Label.class::cast).map(Label::getText).toList();
                        var differences = (ListView<?>) dialog.getScene().lookup(".list-view");
                        var filter = (javafx.scene.control.ChoiceBox<?>) dialog.getScene().lookup(".choice-box");
                        assertTrue(paths.containsAll(java.util.List.of(original.toString(), backup.toString())));
                        assertEquals(!outcome.equals("empty"), summary.isVisible());
                        if (!outcome.equals("differences")) {
                            assertTrue(paths.contains(outcome.equals("empty")
                                    ? "No supported photos or videos found in either folder."
                                    : "All supported photos and videos match."));
                            assertFalse(differences.isVisible());
                            assertFalse(filter.getParent().isVisible());
                            completion.complete(null);
                            return;
                        }
                        assertTrue(paths.contains("Comparison complete. Review the differences below."));
                        var labels = summary.lookupAll(".label").stream().map(Label.class::cast).map(Label::getText).toList();
                        assertEquals(java.util.Set.of("Identical: 1", "Missing: 1", "Extra: 1", "Changed: 1"), java.util.Set.copyOf(labels));
                        assertEquals(3, differences.getItems().size());
                        assertTrue(filter.getParent().isVisible() && filter.isFocusTraversable());
                        var expectedPaths = java.util.List.of("missing.jpg", "extra.jpg", "changed.jpg");
                        for (int index = 0; index < expectedPaths.size(); index++) {
                            filter.getSelectionModel().select(index + 1);
                            assertEquals(1, differences.getItems().size());
                            var row = (com.takeoutfix.compare.ArchiveCompareService.Difference) differences.getItems().getFirst();
                            assertEquals(expectedPaths.get(index), row.path().toString());
                        }
                        filter.getSelectionModel().selectFirst();
                        assertEquals(3, differences.getItems().size());
                        completion.complete(null);
                    } catch (Throwable error) {
                        completion.completeExceptionally(error);
                    } finally {
                        dialog.close();
                        owner.close();
                    }
                });
            } catch (Throwable error) {
                owner.close();
                completion.completeExceptionally(error);
            }
        });
        completion.get(10, TimeUnit.SECONDS);
    }

    @Test
    public void testSettingsViewInstantiation() throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);

        Platform.runLater(() -> {
            try {
                NativeExifToolEngine engine = new NativeExifToolEngine();
                SettingsView view = new SettingsView(engine);
                assertNotNull(view);
                var content = (VBox) view.lookup(".settings-content");
                var categories = (javafx.scene.control.TabPane) content.getChildren().get(1);
                assertEquals(5, categories.getTabs().size());
                assertTrue(categories.isFocusTraversable());
                var accountScroll = (ScrollPane) categories.getTabs().getFirst().getContent();
                VBox account = (VBox) accountScroll.getContent();
                assertTrue(account.getChildren().stream().filter(node -> node instanceof VBox)
                        .map(VBox.class::cast).anyMatch(card -> card.isVisible() && card.isManaged()
                                && card.getChildren().getFirst() instanceof Label label
                                && "Restoration access".equals(label.getText())));
                assertTrue(account.lookupAll(".label").stream().filter(Label.class::isInstance)
                        .map(Label.class::cast).noneMatch(label -> "License & billing".equals(label.getText())));
                String[][] categoriesToCheck = {
                        {"User Profile", "Account"}, {"Updates", "General"},
                        {"File Safety", "Restoration"}, {"Privacy", "Privacy"}, {"About", "Help & About"}
                };
                for (String[] category : categoriesToCheck) {
                    var requested = categories.getTabs().stream()
                            .filter(tab -> category[1].equals(tab.getText())).findFirst().orElseThrow();
                    var scroll = (ScrollPane) requested.getContent();
                    if (!requested.isSelected()) scroll.setVvalue(1);
                    view.selectCategory(category[0]);
                    assertEquals(requested, categories.getSelectionModel().getSelectedItem());
                    assertEquals(0, scroll.getVvalue());
                }
                Scene scene = new Scene(view, 660, 520);
                for (String stylesheet : new String[]{"/css/takeoutfix-light.css", "/css/takeoutfix-dark.css"}) {
                    scene.getStylesheets().setAll(getClass().getResource(stylesheet).toExternalForm());
                    view.selectCategory("Account");
                    view.applyCss();
                    view.layout();
                    var identity = view.lookup(".settings-account-identity");
                    var signIn = (Button) identity.lookup(".btn-primary");
                    assertEquals("Sign in with Google", signIn.getText());
                    assertTrue(signIn.isFocusTraversable());
                    assertTrue(signIn.localToScene(signIn.getBoundsInLocal()).getMaxX() <= scene.getWidth());
                    assertTrue(account.lookupAll(".label").stream().map(Label.class::cast)
                            .filter(label -> "Account sync".equals(label.getText()))
                            .noneMatch(label -> label.getParent().isManaged()));
                    view.resize(1600, 760);
                    view.layout();
                    assertEquals(920, content.getWidth(), 0.5);
                    view.resize(660, 520);
                    view.selectCategory("General");
                    view.applyCss();
                    view.layout();
                    ComboBox<?> theme = (ComboBox<?>) view.lookup(".combo-box");
                    assertNotNull(theme);
                    assertEquals(2, theme.getItems().size());
                    assertTrue(theme.getBoundsInParent().getWidth() > 0);
                    assertTrue(theme.localToScene(theme.getBoundsInLocal()).getMaxX() <= scene.getWidth());
                    assertTrue(view.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                            .anyMatch(button -> "Check for Updates".equals(button.getText())));
                    view.selectCategory("About");
                    view.applyCss();
                    view.layout();
                    var support = view.lookupAll(".btn-primary").stream().filter(Button.class::isInstance)
                            .map(Button.class::cast).filter(button -> "Open Support & FAQ".equals(button.getText()))
                            .findFirst().orElseThrow();
                    boolean dark = stylesheet.endsWith("dark.css");
                    var foreground = javafx.scene.paint.Color.web(dark ? "#222629" : "#FFFFFF");
                    assertEquals(foreground, support.getTextFill());
                    var supportIcon = (javafx.scene.layout.Region) support.getGraphic();
                    assertEquals(foreground, supportIcon.getBackground().getFills().getFirst().getFill());
                    assertEquals(javafx.scene.paint.Color.web(dark ? "#BEA7F5" : "#6942B8"),
                            support.getBackground().getFills().getFirst().getFill());
                    var hover = PseudoClass.getPseudoClass("hover");
                    support.pseudoClassStateChanged(hover, true);
                    view.applyCss();
                    assertEquals(javafx.scene.paint.Color.web(dark ? "#CEBCFA" : "#59369F"),
                            support.getBackground().getFills().getFirst().getFill());
                    support.pseudoClassStateChanged(hover, false);
                    view.selectCategory("Privacy");
                    view.applyCss();
                    view.layout();
                    assertPolicyLinks(view);
                    assertEquals(660, scene.snapshot(null).getWidth());
                }

                var signInDialog = new com.takeoutfix.ui.fx.FxSignInDialog(null, null, null);
                try {
                    var form = signInDialog.getScene().getRoot();
                    form.applyCss();
                    assertPolicyLinks(form);
                    assertTrue(form.lookupAll(".text-field").isEmpty());
                    assertTrue(form.lookupAll(".hyperlink").stream().filter(Hyperlink.class::isInstance)
                            .map(Hyperlink.class::cast).noneMatch(link -> link.getText().contains("ID token")));
                    assertTrue(form.lookupAll(".button").stream().filter(Button.class::isInstance)
                            .map(Button.class::cast).anyMatch(button -> "Continue with Google".equals(button.getText()) && button.getOnAction() != null));
                } finally {
                    signInDialog.close();
                }
            } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });

        assertTrue(latch.await(15, TimeUnit.SECONDS));
        if (error.get() != null) {
            error.get().printStackTrace();
            fail("SettingsView instantiation failed: " + error.get().getMessage());
        }
    }

    private static void assertPolicyLinks(javafx.scene.Parent root) {
        var links = root.lookupAll(".hyperlink").stream().map(javafx.scene.control.Hyperlink.class::cast)
                .filter(link -> java.util.Set.of("Privacy Policy", "Terms of Service").contains(link.getText())).toList();
        assertEquals(2, links.size());
        assertTrue(links.stream().allMatch(link -> link.isFocusTraversable() && link.getOnAction() != null));
    }
}

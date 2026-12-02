package com.takeoutfix.ui.fx;

import com.takeoutfix.auth.FirebaseConfig;
import com.takeoutfix.shared.util.BrowserUtil;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.util.Duration;
import org.json.JSONObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Optional;

public final class DesktopPromotionBanner extends HBox {
    private static final String WEBSITE = "https://takeoutfix.pages.dev";
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(5)).build();
    private final Label message = new Label();
    private final Hyperlink details = new Hyperlink("View offer");
    private final PauseTransition expiry = new PauseTransition();
    private final Timeline refresh = new Timeline(new KeyFrame(Duration.minutes(5), event -> fetch()));
    private Promotion dismissed;

    public DesktopPromotionBanner() {
        super(12);
        getStyleClass().add("inner-container");
        setPadding(new Insets(8, 16, 8, 16));
        setAlignment(Pos.CENTER_LEFT);
        message.setWrapText(true);
        message.getStyleClass().add("text-primary");
        HBox.setHgrow(message, Priority.ALWAYS);
        message.setMaxWidth(Double.MAX_VALUE);
        Button close = new Button("Dismiss");
        close.getStyleClass().add("btn-secondary");
        getChildren().addAll(message, details, close);
        managedProperty().bind(visibleProperty());
        setVisible(false);
        expiry.setOnFinished(event -> setVisible(false));
        close.setOnAction(event -> {
            dismissed = shown;
            setVisible(false);
        });
        refresh.setCycleCount(Animation.INDEFINITE);
        refresh.play();
        fetch();
    }

    private Promotion shown;
    private volatile boolean suppressed;

    public void setSuppressed(boolean suppressed) {
        this.suppressed = suppressed;
        if (suppressed) {
            expiry.stop();
            setVisible(false);
        } else if (shown != null) {
            showPromotion(shown);
        }
    }

    private void fetch() {
        String project = FirebaseConfig.getProjectId();
        if (!project.matches("[a-z0-9-]+")) return;
        var request = HttpRequest.newBuilder(URI.create(
                "https://firestore.googleapis.com/v1/projects/" + project
                        + "/databases/(default)/documents/settings/global"
                        + "?mask.fieldPaths=enablePricingAndPayments&mask.fieldPaths=desktopPromotion"))
                .timeout(java.time.Duration.ofSeconds(8))
                .build();
        client.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .whenComplete((response, error) -> Platform.runLater(() -> {
                    if (error != null || response.statusCode() != 200) return;
                    showPromotion(parse(response.body(), System.currentTimeMillis()).orElse(null));
                }));
    }

    private void showPromotion(Promotion promotion) {
        shown = promotion;
        expiry.stop();
        if (suppressed || promotion == null || promotion.equals(dismissed)) {
            setVisible(false);
            return;
        }
        message.setText(promotion.message());
        details.setOnAction(event -> BrowserUtil.openBrowser(WEBSITE + promotion.path()));
        long remaining = promotion.endsAt() - System.currentTimeMillis();
        setVisible(remaining > 0);
        if (remaining > 0) {
            expiry.setDuration(Duration.millis(remaining));
            expiry.playFromStart();
        }
    }

    public void stop() {
        refresh.stop();
        expiry.stop();
        client.shutdownNow();
    }

    record Promotion(String message, String path, long endsAt) {}

    static Optional<Promotion> parse(String document, long now) {
        return com.takeoutfix.updates.PromotionService.parse(document, now)
                .map(p -> new Promotion(p.message(), p.path(), p.endsAt()));
    }
}

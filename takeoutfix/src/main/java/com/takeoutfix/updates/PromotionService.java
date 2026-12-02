package com.takeoutfix.updates;

import com.takeoutfix.auth.FirebaseConfig;
import org.json.JSONException;
import org.json.JSONObject;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Pure-Java promotion fetcher reading active desktop offers from Firestore settings/global.
 */
@Service
public class PromotionService {

    public static final String WEBSITE_URL = "https://takeoutfix.pages.dev";

    public record Promotion(String message, String path, long endsAt) {
        public String fullUrl() {
            String p = (path == null || path.isBlank()) ? "/" : (path.startsWith("/") ? path : "/" + path);
            return WEBSITE_URL + p;
        }
    }

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final List<Consumer<Optional<Promotion>>> listeners = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "TakeoutFix-PromotionChecker");
        t.setDaemon(true);
        return t;
    });
    private volatile Promotion latestPromotion;

    public void addListener(Consumer<Optional<Promotion>> listener) {
        if (listener == null) return;
        listeners.add(listener);
        if (latestPromotion != null) {
            listener.accept(Optional.of(latestPromotion));
        }
    }

    public void removeListener(Consumer<Optional<Promotion>> listener) {
        listeners.remove(listener);
    }

    public Optional<Promotion> getLatestPromotion() {
        Promotion p = latestPromotion;
        if (p == null || p.endsAt() <= System.currentTimeMillis()) return Optional.empty();
        return Optional.of(p);
    }

    public void startPeriodicRefresh() {
        scheduler.scheduleWithFixedDelay(this::fetchAsync, 1, 600, TimeUnit.SECONDS);
    }

    public void fetchAsync() {
        String project = FirebaseConfig.getProjectId();
        if (project == null || !project.matches("[a-z0-9-]+")) return;
        URI uri = URI.create("https://firestore.googleapis.com/v1/projects/" + project
                + "/databases/(default)/documents/settings/global"
                + "?mask.fieldPaths=enablePricingAndPayments&mask.fieldPaths=desktopPromotion");
        HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8)).GET().build();
        client.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                .whenComplete((resp, err) -> {
                    if (err != null || resp == null || resp.statusCode() != 200) return;
                    Optional<Promotion> parsed = parse(resp.body(), System.currentTimeMillis());
                    latestPromotion = parsed.orElse(null);
                    for (Consumer<Optional<Promotion>> l : listeners) {
                        try { l.accept(parsed); } catch (Exception ignored) {}
                    }
                });
    }

    public static Optional<Promotion> parse(String document, long now) {
        try {
            JSONObject fields = new JSONObject(document).getJSONObject("fields");
            if (!Boolean.TRUE.equals(fields.getJSONObject("enablePricingAndPayments").opt("booleanValue"))) {
                return Optional.empty();
            }
            JSONObject config = fields.getJSONObject("desktopPromotion")
                    .getJSONObject("mapValue")
                    .getJSONObject("fields");
            String message = config.getJSONObject("message").getString("stringValue").strip();
            String path = config.getJSONObject("path").getString("stringValue");
            long endsAt = config.getJSONObject("endsAt").getLong("integerValue");
            if (message.isEmpty() || message.length() > 120 || endsAt <= now
                    || !path.matches("/[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*/?|/") || path.length() > 120) {
                return Optional.empty();
            }
            return Optional.of(new Promotion(message, path, endsAt));
        } catch (JSONException invalidDocument) {
            return Optional.empty();
        }
    }
}

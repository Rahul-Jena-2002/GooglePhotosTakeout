package com.takeoutfix.updates;

import com.takeoutfix.shared.Website;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Fetches curated non-AdSense partner recommendations and guides from takeoutfix.pages.dev.
 * Validates HTTPS destinations strictly and degrades silently when offline.
 */
@Service
public class DesktopSponsorService {

    public static final String SPONSORS_URL = Website.ORIGIN + "/api/desktop-sponsors";
    public static final int MAX_TEXT_LENGTH = 160;
    private static final int MAX_URL_LENGTH = 2048;
    private static final int MAX_SPONSORS = 3;

    public record Sponsor(
            String id,
            String title,
            String description,
            String ctaText,
            String destinationUrl,
            String tag
    ) {}

    public record GuideLink(String title, String url) {}

    public record DesktopSponsorFeed(
            boolean enabled,
            List<Sponsor> sponsors,
            List<GuideLink> guides,
            long syncedAt
    ) {
        public static DesktopSponsorFeed empty() {
            return new DesktopSponsorFeed(false, List.of(), List.of(), 0L);
        }
    }

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final List<Consumer<DesktopSponsorFeed>> listeners = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "TakeoutFix-DesktopSponsors");
        t.setDaemon(true);
        return t;
    });
    private volatile DesktopSponsorFeed latestFeed = DesktopSponsorFeed.empty();

    public void addListener(Consumer<DesktopSponsorFeed> listener) {
        if (listener == null) return;
        listeners.add(listener);
        DesktopSponsorFeed current = latestFeed;
        if (!current.sponsors().isEmpty() || !current.guides().isEmpty()) {
            listener.accept(current);
        }
    }

    public void removeListener(Consumer<DesktopSponsorFeed> listener) {
        listeners.remove(listener);
    }

    public DesktopSponsorFeed getLatestFeed() {
        return latestFeed;
    }

    public void startPeriodicRefresh() {
        scheduler.scheduleWithFixedDelay(this::fetchAsync, 1, 900, TimeUnit.SECONDS);
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }

    public void fetchAsync() {
        try {
            URI uri = URI.create(System.getProperty("takeoutfix.sponsors.url", SPONSORS_URL));
            if (!isSafeHttpsUrl(uri.toString())) return;
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(8))
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            client.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                    .whenComplete((resp, err) -> {
                        if (err != null || resp == null || resp.statusCode() != 200) return;
                        DesktopSponsorFeed parsed = parse(resp.body());
                        latestFeed = parsed;
                        for (Consumer<DesktopSponsorFeed> listener : listeners) {
                            try {
                                listener.accept(parsed);
                            } catch (Exception ignored) {}
                        }
                    });
        } catch (Exception ignored) {
            // Silent offline/invalid URI degradation
        }
    }

    public static DesktopSponsorFeed parse(String json) {
        if (json == null || json.isBlank()) {
            return DesktopSponsorFeed.empty();
        }
        try {
            JSONObject root = new JSONObject(json);
            boolean enabled = root.optBoolean("enabled", false);
            long syncedAt = root.optLong("syncedAt", 0L);

            List<GuideLink> guides = new ArrayList<>();
            JSONArray guidesArr = root.optJSONArray("guides");
            if (guidesArr != null) {
                for (int i = 0; i < guidesArr.length(); i++) {
                    JSONObject obj = guidesArr.optJSONObject(i);
                    if (obj == null) continue;
                    String title = boundText(obj.optString("title", ""));
                    String url = obj.optString("url", "").strip();
                    if (title.isEmpty() || !isSafeHttpsUrl(url)) continue;
                    guides.add(new GuideLink(title, url));
                }
            }

            List<Sponsor> sponsors = new ArrayList<>();
            if (enabled) {
                JSONArray sponsorsArr = root.optJSONArray("sponsors");
                if (sponsorsArr != null) {
                    for (int i = 0; i < sponsorsArr.length() && sponsors.size() < MAX_SPONSORS; i++) {
                        JSONObject obj = sponsorsArr.optJSONObject(i);
                        if (obj == null) continue;
                        String title = boundText(obj.optString("title", ""));
                        String destinationUrl = obj.optString("destinationUrl", "").strip();
                        if (title.isEmpty() || !isSafeHttpsUrl(destinationUrl)) continue;

                        String id = boundText(obj.optString("id", ""));
                        if (id.isEmpty()) id = "sponsor_" + sponsors.size();
                        String description = boundText(obj.optString("description", ""));
                        String ctaText = boundText(obj.optString("ctaText", ""));
                        if (ctaText.isEmpty()) ctaText = "Learn more";
                        String tag = boundText(obj.optString("tag", ""));
                        if (tag.isEmpty()) tag = "Partner Recommendation";

                        sponsors.add(new Sponsor(id, title, description, ctaText, destinationUrl, tag));
                    }
                }
            }

            return new DesktopSponsorFeed(
                    enabled && !sponsors.isEmpty(),
                    List.copyOf(sponsors),
                    List.copyOf(guides),
                    syncedAt
            );
        } catch (JSONException | IllegalArgumentException invalid) {
            return DesktopSponsorFeed.empty();
        }
    }

    private static String boundText(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replaceAll("[\\u0000-\\u001f\\u007f]", " ").strip();
        if (cleaned.length() <= MAX_TEXT_LENGTH) return cleaned;
        return cleaned.substring(0, MAX_TEXT_LENGTH).strip();
    }

    private static boolean isSafeHttpsUrl(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > MAX_URL_LENGTH) return false;
        String trimmed = raw.strip();
        if (!trimmed.equals(raw)) return false;
        try {
            URI uri = URI.create(trimmed);
            return "https".equalsIgnoreCase(uri.getScheme())
                    && uri.getHost() != null
                    && !uri.getHost().isBlank()
                    && uri.getUserInfo() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}

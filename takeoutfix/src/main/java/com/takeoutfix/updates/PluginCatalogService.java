package com.takeoutfix.updates;

import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.prefs.Preferences;

/**
 * Fetches the online plugin marketplace manifest (with offline fallback) and manages
 * installed/enabled extension states and verified optional downloads.
 */
@Service
public class PluginCatalogService {

    public static final String DEFAULT_CATALOG_URL = "https://takeoutfix.pages.dev/plugins.json";
    private static final Path PLUGINS_DIR = Path.of(System.getProperty("user.home"), ".takeoutfix", "plugins");

    public record PluginDescriptor(
            String id,
            String name,
            String tagline,
            String description,
            String version,
            String badge,
            boolean core,
            boolean builtIn,
            String routeKey,
            String learnMoreUrl,
            String downloadUrl,
            String sha256,
            boolean installed,
            boolean enabled
    ) {}

    private final Preferences prefs = Preferences.userNodeForPackage(PluginCatalogService.class);
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();

    public List<PluginDescriptor> fetchCatalog() {
        String catalogUrl = System.getProperty("takeoutfix.plugins.url", DEFAULT_CATALOG_URL);
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(catalogUrl))
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                List<PluginDescriptor> parsed = parseCatalogJson(resp.body());
                if (!parsed.isEmpty()) return parsed;
            }
        } catch (Exception ignored) {
            // Offline or catalog endpoint not published yet; serve verified built-in tools seamlessly.
        }
        return applyLocalState(builtInDefaults());
    }

    public List<PluginDescriptor> getCachedOrDefaultCatalog() {
        return applyLocalState(builtInDefaults());
    }

    public List<PluginDescriptor> parseCatalogJson(String json) {
        JSONObject root = new JSONObject(json);
        JSONArray arr = root.optJSONArray("plugins");
        if (arr == null) return List.of();
        List<PluginDescriptor> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            String id = o.optString("id", "").trim();
            if (id.isEmpty()) continue;
            list.add(new PluginDescriptor(
                    id,
                    o.optString("name", id),
                    o.optString("tagline", ""),
                    o.optString("description", ""),
                    o.optString("version", "1.0.0"),
                    o.optString("badge", "Extension"),
                    o.optBoolean("core", false),
                    o.optBoolean("builtIn", false),
                    o.optString("routeKey", ""),
                    o.optString("learnMoreUrl", PromotionService.WEBSITE_URL + "/docs"),
                    o.optString("downloadUrl", ""),
                    o.optString("sha256", ""),
                    false,
                    false
            ));
        }
        return applyLocalState(list);
    }

    public boolean isInstalled(String pluginId, boolean defaultInstalled) {
        return prefs.getBoolean("plugin.installed." + pluginId, defaultInstalled);
    }

    public boolean isEnabled(String pluginId) {
        return prefs.getBoolean("plugin.enabled." + pluginId, true);
    }

    public void setInstalled(String pluginId, boolean installed) {
        prefs.putBoolean("plugin.installed." + pluginId, installed);
        if (installed) {
            prefs.putBoolean("plugin.enabled." + pluginId, true);
        }
    }

    public void setEnabled(String pluginId, boolean enabled) {
        prefs.putBoolean("plugin.enabled." + pluginId, enabled);
    }

    /**
     * Installs an external plugin package when downloadUrl + valid SHA-256 are supplied,
     * or activates a built-in extension immediately.
     */
    public void installPlugin(PluginDescriptor plugin, IntConsumer onProgressPercent) throws IOException, InterruptedException {
        if (plugin == null) return;
        if (plugin.builtIn() || plugin.downloadUrl() == null || plugin.downloadUrl().isBlank()) {
            setInstalled(plugin.id(), true);
            if (onProgressPercent != null) onProgressPercent.accept(100);
            return;
        }
        if (!UpdateVerifier.hasValidSha256(plugin.sha256())) {
            throw new IOException("Plugin package is missing a valid SHA-256 signature.");
        }
        Files.createDirectories(PLUGINS_DIR);
        Path target = pluginPackagePath(plugin.id());
        Path part = PLUGINS_DIR.resolve(target.getFileName() + ".partial");
        HttpRequest req = HttpRequest.newBuilder(URI.create(plugin.downloadUrl()))
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
        HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("Plugin download returned HTTP " + resp.statusCode());
        }
        long total = resp.headers().firstValueAsLong("Content-Length").orElse(-1L);
        try (InputStream in = resp.body(); var out = Files.newOutputStream(part)) {
            byte[] buf = new byte[32 * 1024];
            long readSoFar = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                out.write(buf, 0, n);
                readSoFar += n;
                if (onProgressPercent != null && total > 0) {
                    onProgressPercent.accept((int) Math.min(99, (readSoFar * 100L) / total));
                }
            }
        }
        if (!UpdateVerifier.verifyFile(part.toFile(), plugin.sha256())) {
            Files.deleteIfExists(part);
            throw new IOException("Downloaded plugin checksum verification failed.");
        }
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        setInstalled(plugin.id(), true);
        if (onProgressPercent != null) onProgressPercent.accept(100);
    }

    private static Path pluginPackagePath(String pluginId) {
        return PLUGINS_DIR.resolve(pluginId.replaceAll("[^a-zA-Z0-9._-]", "_") + ".jar");
    }

    public void uninstallPlugin(String pluginId) {
        setInstalled(pluginId, false);
        try { Files.deleteIfExists(pluginPackagePath(pluginId)); } catch (IOException ignored) {}
    }

    private List<PluginDescriptor> applyLocalState(List<PluginDescriptor> items) {
        List<PluginDescriptor> out = new ArrayList<>(items.size());
        for (PluginDescriptor p : items) {
            boolean packagePresent = p.builtIn() || Files.exists(pluginPackagePath(p.id()));
            boolean inst = p.core() || (isInstalled(p.id(), false) && packagePresent);
            boolean en = p.core() || (inst && isEnabled(p.id()));
            out.add(new PluginDescriptor(
                    p.id(), p.name(), p.tagline(), p.description(), p.version(), p.badge(),
                    p.core(), p.builtIn(), p.routeKey(), p.learnMoreUrl(), p.downloadUrl(), p.sha256(),
                    inst, en
            ));
        }
        return List.copyOf(out);
    }

    private static List<PluginDescriptor> builtInDefaults() {
        return List.of(
                new PluginDescriptor(
                        "takeout-restore",
                        "Google Takeout Metadata Engine",
                        "Core EXIF, XMP & QuickTime restoration",
                        "Matches JSON sidecars, restores capture dates & GPS coordinates, pairs Live Photos, and organizes archives.",
                        "3.0.0", "Core", true, true, "restore",
                        PromotionService.WEBSITE_URL + "/guides/restore-photo-metadata",
                        "", "", true, true
                ),
                new PluginDescriptor(
                        "image-fixer",
                        "Image Fixer",
                        "Repair corrupted or truncated images",
                        "Automatically detects malformed JPEG/PNG headers that fail metadata writes and rebuilds clean image containers.",
                        "3.2.0", "Extension", false, false, "image-fixer",
                        PromotionService.WEBSITE_URL + "/docs",
                        PromotionService.WEBSITE_URL + "/plugins/image-fixer.jar",
                        "4543435cff6bd6b79650f46b2afe34e857700cd06f97a1f2c499a216a51ccd8d",
                        false, false
                ),
                new PluginDescriptor(
                        "duplicate-finder",
                        "Duplicate Finder",
                        "Exact SHA-256 & visually similar photos",
                        "Finds exact byte-identical and visually similar duplicate photos in any folder with safe reversible quarantine.",
                        "3.2.0", "Extension", false, false, "duplicates",
                        PromotionService.WEBSITE_URL + "/guides/verify-restored-photo-metadata",
                        PromotionService.WEBSITE_URL + "/plugins/duplicate-finder.jar",
                        "ecf44c07f1f04a73c2374fb26390996530c219999acd3929638e66847d1e2621",
                        false, false
                ),
                new PluginDescriptor(
                        "video-encoder",
                        "Video Encoder",
                        "Repair containers & convert legacy videos",
                        "Repairs broken video containers and converts legacy formats (.avi, .3gp, .wmv, .mov) to MP4 using FFmpeg.",
                        "3.2.0", "Extension", false, false, "video-encoder",
                        PromotionService.WEBSITE_URL + "/docs",
                        PromotionService.WEBSITE_URL + "/plugins/video-encoder.jar",
                        "9bffe7bc747af336223195b0fa7addd6370128b9b7d653b714f53817a789a4fb",
                        false, false
                ),
                new PluginDescriptor(
                        "metadata-editor",
                        "Solo & Batch Metadata Editor",
                        "Edit tags, shift time zones & strip GPS",
                        "Inspect and update capture dates, camera tags, captions, time-zone offsets, and privacy GPS stripping in Solo or Batch mode.",
                        "3.1.0", "Extension", false, false, "metadata-editor",
                        PromotionService.WEBSITE_URL + "/docs",
                        PromotionService.WEBSITE_URL + "/plugins/metadata-editor.jar",
                        "29c9aed5424fd6940275c28924e492f542aca8f98e8b59a983c1c270aaa5ee0c",
                        false, false
                ),
                new PluginDescriptor(
                        "folder-compare",
                        "Folder Comparison Engine",
                        "Verify backups against original exports",
                        "Audits restored folders against original Takeout archives to catch missing or altered files before cleaning up.",
                        "3.0.0", "Extension", false, false, "compare",
                        PromotionService.WEBSITE_URL + "/guides/verify-restored-photo-metadata",
                        PromotionService.WEBSITE_URL + "/plugins/folder-compare.jar",
                        "2d9cc21da53a719cd4caabd451812fe107ec97b453e268df24be669e5cfd7b31",
                        false, false
                )
        );
    }
}

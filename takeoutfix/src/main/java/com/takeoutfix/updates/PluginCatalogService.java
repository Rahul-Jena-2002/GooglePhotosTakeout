package com.takeoutfix.updates;

import com.takeoutfix.shared.Website;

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
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.prefs.Preferences;
import java.util.regex.Pattern;

/**
 * Fetches the online plugin marketplace manifest (with offline fallback) and manages
 * installed/enabled extension states and verified optional downloads.
 */
@Service
public class PluginCatalogService {

    public static final String DEFAULT_CATALOG_URL = "https://takeoutfix.pages.dev/plugins.json";
    private static final Path PLUGINS_DIR = Path.of(System.getProperty("user.home"), ".takeoutfix", "plugins");
    private static final long MAX_PLUGIN_BYTES = 25L * 1024 * 1024;
    private static final int MAX_CATALOG_BYTES = 1024 * 1024;
    private static final Pattern PLUGIN_ID = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");
    private static final Map<String, String> LEGACY_PLUGIN_SHA256 = Map.of(
            "image-fixer", "4543435cff6bd6b79650f46b2afe34e857700cd06f97a1f2c499a216a51ccd8d",
            "video-encoder", "9bffe7bc747af336223195b0fa7addd6370128b9b7d653b714f53817a789a4fb"
    );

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

    private final Path pluginsDir;
    private final Preferences prefs;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();
    private volatile List<PluginDescriptor> cachedCatalog = List.of();

    public PluginCatalogService() {
        this(PLUGINS_DIR, Preferences.userNodeForPackage(PluginCatalogService.class));
    }

    PluginCatalogService(Path pluginsDir, Preferences prefs) {
        this.pluginsDir = pluginsDir;
        this.prefs = prefs;
    }

    public List<PluginDescriptor> fetchCatalog() {
        try {
            HttpRequest req = HttpRequest.newBuilder(catalogUri())
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = resp.body()) {
                if (resp.statusCode() == 200) {
                    byte[] bytes = body.readNBytes(MAX_CATALOG_BYTES + 1);
                    if (bytes.length > MAX_CATALOG_BYTES) throw new IOException("Plugin catalog is too large.");
                    cachedCatalog = parseCatalogJson(new String(bytes, StandardCharsets.UTF_8));
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // Keep the last successful catalog when the marketplace is unavailable.
        }
        return getCachedOrDefaultCatalog();
    }

    public List<PluginDescriptor> getCachedOrDefaultCatalog() {
        List<PluginDescriptor> available = applyLocalState(cachedCatalog);
        List<PluginDescriptor> combined = new ArrayList<>(available);
        applyLocalState(builtInDefaults()).stream()
                .filter(PluginDescriptor::installed)
                .filter(local -> available.stream().noneMatch(remote -> remote.id().equals(local.id())))
                .forEach(combined::add);
        return List.copyOf(combined);
    }

    private List<PluginDescriptor> parseCatalogJson(String json) {
        JSONObject root = new JSONObject(json);
        JSONArray arr = root.getJSONArray("plugins");
        List<PluginDescriptor> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            String id = o.optString("id", "").trim();
            if (id.length() > 60 || !PLUGIN_ID.matcher(id).matches()) continue;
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
                    o.optString("learnMoreUrl", Website.ORIGIN + "/docs"),
                    o.optString("downloadUrl", ""),
                    o.optString("sha256", ""),
                    false,
                    false
            ));
        }
        return List.copyOf(list);
    }

    public boolean isInstalled(String pluginId, boolean defaultInstalled) {
        return prefs.getBoolean("plugin.installed." + pluginId, defaultInstalled);
    }

    public boolean isEnabled(String pluginId) {
        return prefs.getBoolean("plugin.enabled." + pluginId, true);
    }

    public boolean hasDownload(String pluginId) {
        return cachedCatalog.stream().anyMatch(plugin -> plugin.id().equals(pluginId)
                && !plugin.downloadUrl().isBlank() && UpdateVerifier.hasValidSha256(plugin.sha256()));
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
        if (plugin.builtIn() && builtInDefaults().stream().anyMatch(item -> item.builtIn() && item.id().equals(plugin.id()))) {
            setInstalled(plugin.id(), true);
            if (onProgressPercent != null) onProgressPercent.accept(100);
            return;
        }
        if (!UpdateVerifier.hasValidSha256(plugin.sha256())) {
            throw new IOException("Plugin package is missing a valid SHA-256 checksum.");
        }
        if (plugin.id() == null || plugin.id().length() > 60 || !PLUGIN_ID.matcher(plugin.id()).matches()) {
            throw new IOException("Plugin package has an invalid ID.");
        }
        URI packageUri = catalogUri().resolve("/plugins/" + plugin.id() + ".jar");
        if (!packageUri.toString().equals(plugin.downloadUrl())) {
            throw new IOException("Plugin package is hosted outside the configured catalog location.");
        }
        HttpRequest req = HttpRequest.newBuilder(packageUri)
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
        Files.createDirectories(pluginsDir);
        Path part = Files.createTempFile(pluginsDir, "plugin-", ".partial");
        try {
            downloadPlugin(req, part, onProgressPercent);
            if (!UpdateVerifier.verifyFile(part.toFile(), plugin.sha256())) {
                throw new IOException("Downloaded plugin checksum verification failed.");
            }
            Files.move(part, pluginPackagePath(plugin.id()), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(part);
        }
        prefs.put("plugin.sha256." + plugin.id(), plugin.sha256().trim());
        if (!isInstalled(plugin.id(), false)) setInstalled(plugin.id(), true);
        if (onProgressPercent != null) onProgressPercent.accept(100);
    }

    private void downloadPlugin(HttpRequest request, Path part, IntConsumer progress) throws IOException, InterruptedException {
        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = response.body()) {
            if (response.statusCode() != 200) {
                throw new IOException("Plugin download returned HTTP " + response.statusCode());
            }
            long total = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
            if (total == 0 || total > MAX_PLUGIN_BYTES) throw new IOException("Plugin package has an invalid size.");
            try (var out = Files.newOutputStream(part)) {
                byte[] buffer = new byte[32 * 1024];
                long received = 0;
                int count;
                while ((count = in.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    received += count;
                    if (received > MAX_PLUGIN_BYTES || (total >= 0 && received > total)) {
                        throw new IOException("Plugin download exceeded its allowed size.");
                    }
                    out.write(buffer, 0, count);
                    if (progress != null && total > 0) progress.accept((int) Math.min(99, received * 100 / total));
                }
                if (received == 0 || (total >= 0 && received != total)) throw new IOException("Plugin download is incomplete.");
            }
        }
    }

    private static URI catalogUri() {
        return URI.create(System.getProperty("takeoutfix.plugins.url", DEFAULT_CATALOG_URL));
    }

    private Path pluginPackagePath(String pluginId) {
        return pluginsDir.resolve(pluginId.replaceAll("[^a-zA-Z0-9._-]", "_") + ".jar");
    }

    public Path verifiedPluginPackage(String pluginId) {
        if (pluginId == null || pluginId.length() > 60 || !PLUGIN_ID.matcher(pluginId).matches()
                || !isInstalled(pluginId, false) || !isEnabled(pluginId)) return null;

        Path path = pluginPackagePath(pluginId);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || path.toFile().length() > MAX_PLUGIN_BYTES) return null;
        String recorded = prefs.get("plugin.sha256." + pluginId, null);
        if (recorded != null) return UpdateVerifier.verifyFile(path.toFile(), recorded) ? path : null;

        // Older installs did not record their digest. Accept only known packages during migration.
        String bundled = builtInDefaults().stream().filter(plugin -> plugin.id().equals(pluginId))
                .map(PluginDescriptor::sha256).findFirst().orElse(null);
        if (UpdateVerifier.verifyFile(path.toFile(), bundled)) return path;
        return UpdateVerifier.verifyFile(path.toFile(), LEGACY_PLUGIN_SHA256.get(pluginId)) ? path : null;
    }

    public void uninstallPlugin(String pluginId) {
        setInstalled(pluginId, false);
        prefs.remove("plugin.sha256." + pluginId);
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
                        Website.ORIGIN + "/guides/restore-photo-metadata",
                        "", "", true, true
                ),
                new PluginDescriptor(
                        "image-fixer",
                        "Image Fixer",
                        "Save copies of recoverable JPEGs",
                        "Checks images and saves repaired copies of readable, truncated JPEGs. Copies may lose embedded metadata.",
                        "3.2.1", "Extension", false, false, "image-fixer",
                        Website.ORIGIN + "/docs",
                        Website.ORIGIN + "/plugins/image-fixer.jar",
                        "d9c1676a5ff088b5edc4aac2bf33e2fa3c07ae93cbb2fb3cd1869e221d490a24",
                        false, false
                ),
                new PluginDescriptor(
                        "duplicate-finder",
                        "Duplicate Finder",
                        "Exact SHA-256 & visually similar photos",
                        "Finds exact byte-identical and visually similar duplicate photos in any folder with safe reversible quarantine.",
                        "3.2.0", "Extension", false, false, "duplicates",
                        Website.ORIGIN + "/guides/verify-restored-photo-metadata",
                        Website.ORIGIN + "/plugins/duplicate-finder.jar",
                        "ecf44c07f1f04a73c2374fb26390996530c219999acd3929638e66847d1e2621",
                        false, false
                ),
                new PluginDescriptor(
                        "video-encoder",
                        "Video Encoder",
                        "Repair containers & convert legacy videos",
                        "Repairs broken video containers and converts legacy formats (.avi, .3gp, .wmv, .mov) to MP4 using FFmpeg.",
                        "3.2.1", "Extension", false, false, "video-encoder",
                        Website.ORIGIN + "/docs",
                        Website.ORIGIN + "/plugins/video-encoder.jar",
                        "88d75a4a99bd1fc313b4d255b756aea2301ffd1436009816370c7a46579df3fc",
                        false, false
                ),
                new PluginDescriptor(
                        "metadata-editor",
                        "Solo & Batch Metadata Editor",
                        "Edit tags, shift time zones & strip GPS",
                        "Inspect and update capture dates, camera tags, captions, time-zone offsets, and privacy GPS stripping in Solo or Batch mode.",
                        "3.1.0", "Extension", false, false, "metadata-editor",
                        Website.ORIGIN + "/docs",
                        Website.ORIGIN + "/plugins/metadata-editor.jar",
                        "29c9aed5424fd6940275c28924e492f542aca8f98e8b59a983c1c270aaa5ee0c",
                        false, false
                ),
                new PluginDescriptor(
                        "folder-compare",
                        "Folder Comparison Engine",
                        "Verify backups against original exports",
                        "Compares supported photos and videos in two folders by relative path and file contents.",
                        "3.0.0", "Extension", false, false, "compare",
                        Website.ORIGIN + "/guides/verify-restored-photo-metadata",
                        Website.ORIGIN + "/plugins/folder-compare.jar",
                        "2d9cc21da53a719cd4caabd451812fe107ec97b453e268df24be669e5cfd7b31",
                        false, false
                )
        );
    }
}

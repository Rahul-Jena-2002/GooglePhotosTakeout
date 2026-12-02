package com.takeoutfix.updates;

import com.takeoutfix.shared.util.AppVersion;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Checks GitHub Releases and reports available updates to the desktop UI.
 */
@Service
public class UpdateCheckerService {

    private static final String CDN_UPDATE_MANIFEST_URL = "https://takeoutfix-download.takeoutfix.workers.dev/update.json";
    private static final String REPO_RELEASES_API = "https://api.github.com/repos/Rahul-Jena-2002/GooglePhotosTakeout/releases/latest";
    private static final String RELEASES_PAGE = "https://github.com/Rahul-Jena-2002/GooglePhotosTakeout/releases/latest";

    public record UpdateInfo(
            String versionTag,
            String releaseName,
            String htmlUrl,
            String releaseNotes,
            String downloadUrl,
            boolean isUpdateAvailable,
            String sha256,
            long sizeBytes,
            UpdateManifest manifest
    ) {
        public UpdateInfo(String versionTag, String releaseName, String htmlUrl, String releaseNotes, String downloadUrl, boolean isUpdateAvailable) {
            this(versionTag, releaseName, htmlUrl, releaseNotes, downloadUrl, isUpdateAvailable, "", 0L, null);
        }
    }

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "TakeoutFix-UpdateChecker");
        t.setDaemon(true);
        return t;
    });

    private final List<Consumer<UpdateInfo>> listeners = new CopyOnWriteArrayList<>();
    private volatile UpdateInfo latestUpdate = null;

    public void addListener(Consumer<UpdateInfo> listener) {
        listeners.add(listener);
        UpdateInfo update = latestUpdate;
        if (update != null && update.isUpdateAvailable()) {
            listener.accept(update);
        }
    }

    public UpdateInfo getLatestUpdate() {
        return latestUpdate;
    }

    /**
     * Checks for updates once on startup.
     */
    public void start() {
        scheduler.schedule(this::checkForUpdates, 2, TimeUnit.SECONDS);
    }

    /**
     * Gracefully shuts down the background update scheduler.
     */
    public void shutdown() {
        scheduler.shutdownNow();
    }

    public void checkForUpdates() {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(6))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();

            // 1. Try Cloudflare Worker CDN manifest first (avoids GitHub 60 req/hr unauthenticated IP limit)
            if (tryCheckCdnManifest(client)) {
                return;
            }

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(REPO_RELEASES_API))
                    .timeout(Duration.ofSeconds(8))
                    .header("Accept", "application/vnd.github.v3+json")
                    .header("User-Agent", "TakeoutFix-Desktop/" + AppVersion.getVersion())
                    .GET()
                    .build();

            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() == 200) {
                JSONObject json = new JSONObject(response.body());
                String tagName = json.optString("tag_name", "");
                String releaseName = json.optString("name", tagName);
                String htmlUrl = json.optString("html_url", RELEASES_PAGE);
                String body = json.optString("body", "");

                String downloadUrl = "";
                long assetSize = 0L;
                String sha256 = "";
                UpdateManifest manifest = null;

                JSONArray assets = json.optJSONArray("assets");
                if (assets != null) {
                    // First check if an update.json manifest asset exists
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject asset = assets.optJSONObject(i);
                        if (asset != null && "update.json".equalsIgnoreCase(asset.optString("name"))) {
                            String manifestUrl = asset.optString("browser_download_url", "");
                            try {
                                HttpRequest mReq = HttpRequest.newBuilder()
                                        .uri(URI.create(manifestUrl))
                                        .timeout(Duration.ofSeconds(8))
                                        .GET()
                                        .build();
                                HttpResponse<String> mResp = client.send(mReq, HttpResponse.BodyHandlers.ofString());
                                if (mResp.statusCode() == 200) {
                                    manifest = UpdateManifest.fromJson(mResp.body());
                                    UpdateManifest.PlatformAsset pa = manifest.resolveCurrentPlatformAsset();
                                    if (pa != null && matchesReleaseAsset(tagName, manifest.getVersion(), pa, assets)) {
                                        downloadUrl = pa.getDownloadUrl();
                                        sha256 = pa.getSha256();
                                        assetSize = pa.getSizeBytes();
                                    }
                                }
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                return;
                            } catch (java.io.IOException | RuntimeException invalidManifest) {
                                System.err.println("[UpdateChecker] Could not read the update manifest. Use the release page to update.");
                            }
                            break;
                        }
                    }
                }

                // Without a checksum, the dialog opens the release page for a manual update.
                if (!UpdateVerifier.hasValidSha256(sha256)) {
                    downloadUrl = "";
                    assetSize = 0;
                }

                boolean isNewer = AppVersion.isNewerThanCurrent(tagName);
                UpdateInfo info = new UpdateInfo(tagName, releaseName, htmlUrl, body, downloadUrl, isNewer, sha256, assetSize, manifest);
                this.latestUpdate = info;

                if (isNewer) {
                    System.out.println("[UpdateChecker] Newer version found: " + tagName + " (Current: " + AppVersion.getVersion() + ")");
                    for (Consumer<UpdateInfo> listener : listeners) {
                        try {
                            listener.accept(info);
                        } catch (RuntimeException e) {
                            System.err.println("[UpdateChecker] Could not notify the update listener: " + e.getClass().getSimpleName());
                        }
                    }
                } else {
                    System.out.println("[UpdateChecker] TakeoutFix is up to date (" + AppVersion.getFullVersionString() + ").");
                }
            }
        } catch (Exception e) {
            System.err.println("[UpdateChecker] Failed to check for updates: " + e.getClass().getSimpleName());
        }
    }

    private boolean tryCheckCdnManifest(HttpClient client) {
        try {
            HttpRequest mReq = HttpRequest.newBuilder()
                    .uri(URI.create(CDN_UPDATE_MANIFEST_URL))
                    .timeout(Duration.ofSeconds(6))
                    .header("User-Agent", "TakeoutFix-Desktop/" + AppVersion.getVersion())
                    .GET()
                    .build();
            HttpResponse<String> mResp = client.send(mReq, HttpResponse.BodyHandlers.ofString());
            if (mResp.statusCode() != 200) {
                return false;
            }
            UpdateManifest manifest = UpdateManifest.fromJson(mResp.body());
            String version = manifest.getVersion();
            if (version == null || version.isBlank()) {
                return false;
            }
            String tagName = version.startsWith("v") ? version : "v" + version;
            UpdateManifest.PlatformAsset pa = manifest.resolveCurrentPlatformAsset();
            String downloadUrl = "";
            String sha256 = "";
            long assetSize = 0L;
            if (pa != null && UpdateVerifier.hasValidSha256(pa.getSha256()) && pa.getSizeBytes() > 0
                    && pa.getDownloadUrl() != null && pa.getDownloadUrl().startsWith("https://")) {
                downloadUrl = pa.getDownloadUrl();
                sha256 = pa.getSha256();
                assetSize = pa.getSizeBytes();
            }
            if (downloadUrl.isBlank()) {
                return false; // Fall back to GitHub Releases API when CDN manifest has no verified checksum
            }
            boolean isNewer = AppVersion.isNewerThanCurrent(tagName);
            UpdateInfo info = new UpdateInfo(tagName, "TakeoutFix " + tagName, RELEASES_PAGE,
                    manifest.getReleaseNotes() != null ? manifest.getReleaseNotes() : "",
                    downloadUrl, isNewer, sha256, assetSize, manifest);
            this.latestUpdate = info;
            if (isNewer) {
                for (Consumer<UpdateInfo> listener : listeners) {
                    try {
                        listener.accept(info);
                    } catch (RuntimeException ignored) {}
                }
            }
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean matchesReleaseAsset(String releaseTag, String manifestVersion,
                                       UpdateManifest.PlatformAsset platformAsset, JSONArray assets) {
        String version = releaseTag.startsWith("v") ? releaseTag.substring(1) : releaseTag;
        String declaredVersion = manifestVersion.startsWith("v") ? manifestVersion.substring(1) : manifestVersion;
        String url = platformAsset.getDownloadUrl();
        long size = platformAsset.getSizeBytes();
        if (version.isBlank() || !version.equals(declaredVersion) || url.isBlank() || size <= 0) {
            return false;
        }

        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset != null && url.equals(asset.optString("browser_download_url"))
                    && !"update.json".equalsIgnoreCase(asset.optString("name"))) {
                String digest = asset.optString("digest");
                return asset.optLong("size", -1) == size
                        && (digest.isEmpty() || digest.equalsIgnoreCase("sha256:" + platformAsset.getSha256()));
            }
        }
        return false;
    }
}

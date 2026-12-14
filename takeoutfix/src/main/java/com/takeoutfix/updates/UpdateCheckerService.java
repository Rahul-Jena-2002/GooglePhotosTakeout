package com.takeoutfix.updates;

import com.takeoutfix.shared.Website;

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

    private static final String CDN_UPDATE_MANIFEST_URL = "https://takeoutfix.pages.dev/api/download?target=update";
    private static final String REPO_RELEASES_API = "https://api.github.com/repos/Rahul-Jena-2002/GooglePhotosTakeout/releases/latest";
    private static final String RELEASES_PAGE = Website.ORIGIN + "/download";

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
        scheduler.schedule(() -> { checkForUpdates(); }, 2, TimeUnit.SECONDS);
    }

    /**
     * Gracefully shuts down the background update scheduler.
     */
    public void shutdown() {
        scheduler.shutdownNow();
    }

    public UpdateInfo checkForUpdates() {
        return checkForUpdates(URI.create(CDN_UPDATE_MANIFEST_URL), URI.create(REPO_RELEASES_API));
    }

    UpdateInfo checkForUpdates(URI manifestEndpoint, URI releaseEndpoint) {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(6))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();

            // The CDN manifest must be cross-checked against the GitHub release before use.
            UpdateInfo cdnResult = tryCheckCdnManifest(client, manifestEndpoint);
            if (Thread.currentThread().isInterrupted()) return null;

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(releaseEndpoint)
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
                String htmlUrl = RELEASES_PAGE;
                String body = json.optString("body", "");

                String downloadUrl = "";
                long assetSize = 0L;
                String sha256 = "";
                UpdateManifest manifest = null;

                JSONArray assets = json.optJSONArray("assets");
                if (cdnResult != null && cdnResult.manifest() != null && assets != null) {
                    UpdateManifest.PlatformAsset cdnAsset = cdnResult.manifest().resolveCurrentPlatformAsset();
                    if (cdnAsset != null && matchesReleaseAsset(tagName, cdnResult.manifest().getVersion(), cdnAsset, assets)) {
                        this.latestUpdate = cdnResult;
                        if (cdnResult.isUpdateAvailable()) {
                            for (Consumer<UpdateInfo> listener : listeners) {
                                try { listener.accept(cdnResult); } catch (RuntimeException ignored) {}
                            }
                        }
                        return cdnResult;
                    }
                }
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
                                return null;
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
                return info;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            System.err.println("[UpdateChecker] Failed to check for updates: " + e.getClass().getSimpleName());
        }
        return null;
    }

    private UpdateInfo tryCheckCdnManifest(HttpClient client, URI manifestEndpoint) {
        try {
            HttpRequest mReq = HttpRequest.newBuilder()
                    .uri(manifestEndpoint)
                    .timeout(Duration.ofSeconds(6))
                    .header("User-Agent", "TakeoutFix-Desktop/" + AppVersion.getVersion())
                    .GET()
                    .build();
            HttpResponse<String> mResp = client.send(mReq, HttpResponse.BodyHandlers.ofString());
            if (mResp.statusCode() != 200) {
                return null;
            }
            UpdateManifest manifest = UpdateManifest.fromJson(mResp.body());
            String version = manifest.getVersion();
            if (version == null || version.isBlank()) {
                return null;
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
                return null; // Fall back to GitHub Releases API when CDN manifest has no verified checksum
            }
            boolean isNewer = AppVersion.isNewerThanCurrent(tagName);
            UpdateInfo info = new UpdateInfo(tagName, "TakeoutFix " + tagName, RELEASES_PAGE,
                    manifest.getReleaseNotes() != null ? manifest.getReleaseNotes() : "",
                    downloadUrl, isNewer, sha256, assetSize, manifest);
            return info;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    static boolean matchesReleaseAsset(String releaseTag, String manifestVersion,
                                       UpdateManifest.PlatformAsset platformAsset, JSONArray assets) {
        String version = releaseTag.startsWith("v") ? releaseTag.substring(1) : releaseTag;
        String declaredVersion = manifestVersion.startsWith("v") ? manifestVersion.substring(1) : manifestVersion;
        String url = platformAsset.getDownloadUrl();
        long size = platformAsset.getSizeBytes();
        String manifestChecksum = platformAsset.getSha256();
        if (version.isBlank() || !version.equals(declaredVersion) || url.isBlank() || size <= 0
                || !UpdateVerifier.hasValidSha256(manifestChecksum)) {
            return false;
        }

        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset != null && url.equals(asset.optString("browser_download_url"))
                    && !"update.json".equalsIgnoreCase(asset.optString("name"))) {
                return asset.optLong("size", -1) == size
                        && asset.optString("digest").equalsIgnoreCase("sha256:" + manifestChecksum.trim());
            }
        }
        return false;
    }
}

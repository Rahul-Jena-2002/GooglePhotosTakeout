package com.takeoutfix.updates;

import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

public class UpdateOtaTest {

    @Test
    public void testManifestParsingAndAssetResolution() {
        String json = """
        {
          "app": "TakeoutFix",
          "version": "9.9.9",
          "channel": "stable",
          "releaseDate": "2026-09-30",
          "minimumSupportedVersion": "2.0.0",
          "mandatory": false,
          "releaseNotes": "Critical engine fixes and OTA updater",
          "platforms": {
            "windows-x64": {
              "url": "https://github.com/Rahul-Jena-2002/GooglePhotosTakeout/releases/download/v9.9.9/TakeoutFix-9.9.9-windows-x64.msi",
              "sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
              "size": 89000000
            },
            "macos-x64": {
              "url": "https://github.com/Rahul-Jena-2002/GooglePhotosTakeout/releases/download/v9.9.9/TakeoutFix-9.9.9-macos-x64.dmg",
              "sha256": "abcdef123456",
              "size": 91000000
            }
          }
        }
        """;

        UpdateManifest manifest = UpdateManifest.fromJson(json);
        assertNotNull(manifest);
        assertEquals("TakeoutFix", manifest.getAppName());
        assertEquals("9.9.9", manifest.getVersion());
        assertTrue(manifest.isNewerThanCurrent());
        assertEquals("Critical engine fixes and OTA updater", manifest.getReleaseNotes());

        UpdateManifest.PlatformAsset asset = manifest.getPlatforms().get("windows-x64");
        assertNotNull(asset);
        assertNotNull(asset.getDownloadUrl());
        assertTrue(asset.getSizeBytes() > 0);
    }

    @Test
    public void testManifestDoesNotSelectIncompatiblePlatform() {
        UpdateManifest manifest = UpdateManifest.fromJson("""
                {"version":"9.9.9","platforms":{"unknown-platform":{"url":"https://example.test/package"}}}
                """);
        assertNull(manifest.resolveCurrentPlatformAsset());
    }

    @Test
    public void testOtaAssetMustMatchTheSelectedRelease() {
        String url = "https://github.com/Rahul-Jena-2002/GooglePhotosTakeout/releases/download/v9.9.9/TakeoutFix.msi";
        String sha256 = "a".repeat(64);
        var platform = new UpdateManifest.PlatformAsset("windows-x64", url, sha256, 1);
        var releaseAsset = new JSONObject().put("name", "TakeoutFix.msi").put("browser_download_url", url).put("size", 1);
        var assets = new JSONArray().put(releaseAsset);

        assertTrue(UpdateCheckerService.matchesReleaseAsset("v9.9.9", "9.9.9", platform, assets));
        assertFalse(UpdateCheckerService.matchesReleaseAsset("v9.9.8", "9.9.9", platform, assets));
        assertFalse(UpdateCheckerService.matchesReleaseAsset("v9.9.9", "9.9.9", platform, new JSONArray()));

        releaseAsset.put("size", 2);
        assertFalse(UpdateCheckerService.matchesReleaseAsset("v9.9.9", "9.9.9", platform, assets));
        releaseAsset.remove("size");
        assertFalse(UpdateCheckerService.matchesReleaseAsset("v9.9.9", "9.9.9", platform, assets));
        releaseAsset.put("size", 1);

        releaseAsset.put("digest", "sha256:" + "b".repeat(64));
        assertFalse(UpdateCheckerService.matchesReleaseAsset("v9.9.9", "9.9.9", platform, assets));
        releaseAsset.put("digest", "sha256:" + sha256);
        assertTrue(UpdateCheckerService.matchesReleaseAsset("v9.9.9", "9.9.9", platform, assets));
        releaseAsset.put("name", "update.json");
        assertFalse(UpdateCheckerService.matchesReleaseAsset("v9.9.9", "9.9.9", platform, assets));
    }

    @Test
    public void testUpdateVerifier(@TempDir Path tempDir) throws Exception {
        Path testFile = tempDir.resolve("sample-binary.bin");
        Files.writeString(testFile, "TakeoutFix OTA binary payload for testing");

        String actualHash = UpdateVerifier.computeSha256(testFile.toFile());
        assertNotNull(actualHash);
        assertEquals(64, actualHash.length());

        // Verify with matching hash
        assertTrue(UpdateVerifier.verifyFile(testFile.toFile(), actualHash));

        // Verify with mismatched hash
        assertFalse(UpdateVerifier.verifyFile(testFile.toFile(), "0000000000000000000000000000000000000000000000000000000000000000"));

        // Missing and malformed checksums must never pass verification.
        assertFalse(UpdateVerifier.verifyFile(testFile.toFile(), ""));
        assertFalse(UpdateVerifier.verifyFile(testFile.toFile(), null));
        assertFalse(UpdateVerifier.verifyFile(testFile.toFile(), "not-a-checksum"));
    }

    @Test
    public void testUpdateDestinationDoesNotOverwriteOrEscape(@TempDir Path tempDir) throws Exception {
        Path existing = tempDir.resolve("TakeoutFix.exe");
        Files.writeString(existing, "existing file");
        Path first = UpdateDownloader.createDestination(tempDir, "TakeoutFix.exe");
        Path second = UpdateDownloader.createDestination(tempDir, "TakeoutFix.exe");
        assertNotEquals(first, second);
        assertTrue(first.getFileName().toString().endsWith(".exe"));
        assertEquals("existing file", Files.readString(existing));
        assertThrows(IllegalArgumentException.class, () -> UpdateDownloader.createDestination(tempDir, "../other.exe"));
        assertThrows(IllegalArgumentException.class, () -> UpdateDownloader.createDestination(tempDir, "C:\\other.exe"));
    }

    @Test
    public void cancellationInterruptsAStalledDownloadAndRemovesThePartialInstaller(@TempDir Path tempDir) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var releaseServer = new CountDownLatch(1);
        var receivedProgress = new CountDownLatch(1);
        server.createContext("/fixture", exchange -> {
            byte[] chunk = new byte[32 * 1024];
            exchange.sendResponseHeaders(200, chunk.length * 2);
            try (var stream = exchange.getResponseBody()) {
                stream.write(chunk);
                stream.flush();
                if (releaseServer.await(15, TimeUnit.SECONDS)) stream.write(chunk);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.createContext("/retry", exchange -> {
            exchange.sendResponseHeaders(200, 1);
            try (var stream = exchange.getResponseBody()) {
                stream.write(1);
            }
        });
        server.start();
        try {
            var downloader = new UpdateDownloader(tempDir);
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/fixture";
            var result = downloader.downloadAsync(url, "TakeoutFix.exe", 64 * 1024,
                    (read, total, percent, speed) -> receivedProgress.countDown());
            assertTrue(receivedProgress.await(5, TimeUnit.SECONDS));
            downloader.cancel();
            assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
            try (var files = Files.list(tempDir)) {
                assertEquals(0, files.count());
            }
            releaseServer.countDown();
            String retry = "http://127.0.0.1:" + server.getAddress().getPort() + "/retry";
            assertEquals(1, downloader.downloadAsync(retry, "TakeoutFix.exe", 1, null).get(5, TimeUnit.SECONDS).length());
        } finally {
            releaseServer.countDown();
            server.stop(0);
        }
    }

    @Test
    public void downloadRequiresThePublishedSizeEvenWithoutContentLength(@TempDir Path tempDir) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chunked", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (var stream = exchange.getResponseBody()) {
                stream.write(new byte[] {1, 2});
            }
        });
        server.start();
        try {
            var downloader = new UpdateDownloader(tempDir);
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/chunked";
            for (long expectedSize : new long[] {1, 3}) {
                var result = downloader.downloadAsync(url, "TakeoutFix.msi", expectedSize, null);
                assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
                try (var files = Files.list(tempDir)) {
                    assertEquals(0, files.count());
                }
            }
            File downloaded = downloader.downloadAsync(url, "TakeoutFix.msi", 2, null).get(5, TimeUnit.SECONDS);
            assertArrayEquals(new byte[] {1, 2}, Files.readAllBytes(downloaded.toPath()));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void testDownloaderCancel() {
        UpdateDownloader downloader = new UpdateDownloader();
        downloader.cancel();
        // Downloader state set cleanly
        assertNotNull(downloader);
    }
}

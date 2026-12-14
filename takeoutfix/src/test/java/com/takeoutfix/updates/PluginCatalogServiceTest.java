package com.takeoutfix.updates;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;
import java.util.prefs.Preferences;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginCatalogServiceTest {
    @TempDir Path pluginsDir;

    @Test
    void usesTheLastValidMarketplaceAndKeepsInstalledPluginsThatAreNotOffered() throws Exception {
        var response = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/plugins.json", exchange -> {
            byte[] body = response.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        var prefs = Preferences.userRoot().node("takeoutfix-tests/plugins/" + UUID.randomUUID());
        String previousUrl = System.getProperty("takeoutfix.plugins.url");
        try {
            server.start();
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            System.setProperty("takeoutfix.plugins.url", origin + "/plugins.json");
            response.set("""
                    {"plugins":[{"id":"video-encoder","name":"Video Encoder","version":"3.2.1",
                    "downloadUrl":"%s/plugins/video-encoder.jar","sha256":"%s"}]}
                    """.formatted(origin, "a".repeat(64)));
            var service = new PluginCatalogService(pluginsDir, prefs);
            assertEquals(List.of("takeout-restore"), ids(service.getCachedOrDefaultCatalog()));
            Files.createFile(pluginsDir.resolve("duplicate-finder.jar"));
            service.setInstalled("duplicate-finder", true);
            assertNull(service.verifiedPluginPackage("duplicate-finder"));
            service.setEnabled("duplicate-finder", false);

            var partial = service.fetchCatalog();
            assertEquals(List.of("video-encoder", "takeout-restore", "duplicate-finder"), ids(partial));
            assertEquals("3.2.1", partial.getFirst().version());
            assertTrue(service.hasDownload("video-encoder"));
            assertFalse(service.hasDownload("duplicate-finder"));
            assertEquals(partial, service.getCachedOrDefaultCatalog());
            var installed = partial.stream().filter(p -> p.id().equals("duplicate-finder")).findFirst().orElseThrow();
            assertTrue(installed.installed());
            assertFalse(installed.enabled());

            response.set(" ".repeat(1024 * 1024 + 1));
            assertEquals(partial, service.fetchCatalog(), "An oversized catalog must not replace the last valid one");
            response.set("{\"plugins\":[{\"id\":\"" + "x".repeat(100) + "\"},{\"id\":\"bad/id\"}]}");
            assertEquals(List.of("takeout-restore", "duplicate-finder"), ids(service.fetchCatalog()));
            response.set("""
                    {"plugins":[{"id":"video-encoder","name":"Video Encoder","version":"3.2.1",
                    "downloadUrl":"%s/plugins/video-encoder.jar","sha256":"%s"}]}
                    """.formatted(origin, "a".repeat(64)));
            assertEquals(partial, service.fetchCatalog());
            response.set("{}");
            assertEquals(partial, service.fetchCatalog());
            response.set("{\"plugins\":[]}");
            assertEquals(List.of("takeout-restore", "duplicate-finder"), ids(service.fetchCatalog()));
            assertFalse(service.hasDownload("video-encoder"));
            service.uninstallPlugin("duplicate-finder");
            assertEquals(List.of("takeout-restore"), ids(service.getCachedOrDefaultCatalog()));
            assertFalse(Files.exists(pluginsDir.resolve("duplicate-finder.jar")));
        } finally {
            server.stop(0);
            if (previousUrl == null) System.clearProperty("takeoutfix.plugins.url");
            else System.setProperty("takeoutfix.plugins.url", previousUrl);
            prefs.removeNode();
        }
    }

    private static List<String> ids(List<PluginCatalogService.PluginDescriptor> plugins) {
        return plugins.stream().map(PluginCatalogService.PluginDescriptor::id).toList();
    }

    @Test
    void rejectedDownloadsLeaveTheInstalledPluginIntactAndAllowRetry() throws Exception {
        byte[] replacement = "replacement fixture".getBytes(StandardCharsets.UTF_8);
        Path reference = Files.write(pluginsDir.resolve("reference"), replacement);
        String checksum = UpdateVerifier.computeSha256(reference.toFile());
        Files.delete(reference);
        Path installed = Files.writeString(pluginsDir.resolve("video-encoder.jar"), "earlier fixture");

        var response = new AtomicReference<>("different fixture".getBytes(StandardCharsets.UTF_8));
        var advertisedSize = new AtomicLong(response.get().length);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/plugins/video-encoder.jar", exchange -> {
            exchange.sendResponseHeaders(200, advertisedSize.get());
            try (var out = exchange.getResponseBody()) {
                out.write(response.get());
            }
        });
        var prefs = Preferences.userRoot().node("takeoutfix-tests/plugins/" + UUID.randomUUID());
        String previousUrl = System.getProperty("takeoutfix.plugins.url");
        try {
            server.start();
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            System.setProperty("takeoutfix.plugins.url", origin + "/plugins.json");
            var service = new PluginCatalogService(pluginsDir, prefs);
            service.setInstalled("video-encoder", true);
            service.setEnabled("video-encoder", false);
            var plugin = new PluginCatalogService.PluginDescriptor("video-encoder", "Video Encoder", "", "", "3.2.1", "",
                    false, false, "video-encoder", "", origin + "/plugins/video-encoder.jar", checksum, true, true);

            assertThrows(IOException.class, () -> service.installPlugin(plugin, null));
            assertEquals("earlier fixture", Files.readString(installed));
            advertisedSize.set(26L * 1024 * 1024);
            assertThrows(IOException.class, () -> service.installPlugin(plugin, null));
            assertEquals("earlier fixture", Files.readString(installed));
            try (var files = Files.list(pluginsDir)) {
                assertEquals(List.of(installed), files.toList());
            }

            response.set(replacement);
            advertisedSize.set(replacement.length);
            service.installPlugin(plugin, null);
            assertEquals(checksum, UpdateVerifier.computeSha256(installed.toFile()));
            assertTrue(service.isInstalled("video-encoder", false));
            var restarted = new PluginCatalogService(pluginsDir, prefs);
            assertFalse(restarted.isEnabled("video-encoder"));
            assertNull(restarted.verifiedPluginPackage("video-encoder"));
            restarted.setEnabled("video-encoder", true);
            assertEquals(installed, restarted.verifiedPluginPackage("video-encoder"));
            Files.writeString(installed, "x".repeat(replacement.length));
            assertNull(restarted.verifiedPluginPackage("video-encoder"));
        } finally {
            server.stop(0);
            if (previousUrl == null) System.clearProperty("takeoutfix.plugins.url");
            else System.setProperty("takeoutfix.plugins.url", previousUrl);
            prefs.removeNode();
        }
    }
}

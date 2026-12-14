package com.takeoutfix.network;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Optional, best-effort activity signal. Never attach the account session or retry. */
public final class RestoreCounter {
    private RestoreCounter() {}

    public static void report() {
        Thread.ofVirtual().name("restore-counter").start(() -> {
            try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
                client.send(request(), HttpResponse.BodyHandlers.discarding());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException unavailable) {
                System.getLogger(RestoreCounter.class.getName()).log(System.Logger.Level.DEBUG, "Restore count unavailable");
            }
        });
    }

    static HttpRequest request() {
        return HttpRequest.newBuilder(URI.create("https://takeoutfix.pages.dev/api/activity"))
                .timeout(Duration.ofSeconds(5))
                .header("X-TakeoutFix-Client", "desktop")
                .POST(HttpRequest.BodyPublishers.noBody()).build();
    }
}

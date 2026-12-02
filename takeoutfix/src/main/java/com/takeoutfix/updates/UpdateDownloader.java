package com.takeoutfix.updates;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Downloads OTA update packages in the background with progress reporting and cancellation.
 */
public class UpdateDownloader {

    public interface DownloadProgressListener {
        void onProgress(long bytesRead, long totalBytes, double percentage, double speedMbPerSec);
    }

    private static final long PROGRESS_INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(100);
    private final Path updatesDir;
    private Thread downloadThread;

    public UpdateDownloader() {
        this(Paths.get(System.getProperty("user.home"), ".takeoutfix", "updates"));
    }

    UpdateDownloader(Path updatesDir) {
        this.updatesDir = updatesDir;
    }

    public synchronized CompletableFuture<File> downloadAsync(String downloadUrl, String fileName, long expectedSize,
                                                              DownloadProgressListener listener) {
        if (expectedSize <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Update size must be positive"));
        }
        if (downloadThread != null) {
            return CompletableFuture.failedFuture(new IllegalStateException("An update download is already running"));
        }
        return CompletableFuture.supplyAsync(() -> {
            Path destination = null;
            try {
                if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("Download cancelled by user");
                Files.createDirectories(updatesDir);

                HttpClient client = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(15))
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .build();

                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(downloadUrl))
                        .header("User-Agent", "TakeoutFix-Desktop")
                        .GET()
                        .build();

                HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
                if (response.statusCode() != 200) {
                    response.body().close();
                    throw new RuntimeException("Download failed with HTTP " + response.statusCode());
                }

                long startTime = System.nanoTime();
                long lastProgress = startTime - PROGRESS_INTERVAL_NANOS;

                try (InputStream in = response.body()) {
                    long contentLength = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
                    if (contentLength >= 0 && contentLength != expectedSize) {
                        throw new IOException("Update download size does not match the release");
                    }
                    destination = createDestination(updatesDir, fileName);
                    try (FileOutputStream out = new FileOutputStream(destination.toFile())) {
                        byte[] buffer = new byte[32768];
                        long totalRead = 0;
                        int read;

                        while ((read = in.read(buffer)) != -1) {
                            if (Thread.currentThread().isInterrupted()) {
                                throw new RuntimeException("Download cancelled by user");
                            }
                            if (read > expectedSize - totalRead) {
                                throw new IOException("Update download exceeds the release size");
                            }

                            out.write(buffer, 0, read);
                            totalRead += read;

                            long now = System.nanoTime();
                            if (listener != null && now - lastProgress >= PROGRESS_INTERVAL_NANOS) {
                                double pct = (double) totalRead / expectedSize;
                                double elapsedSeconds = Math.max(0.001, (now - startTime) / 1_000_000_000.0);
                                double mbPerSec = (totalRead / (1024.0 * 1024.0)) / elapsedSeconds;
                                listener.onProgress(totalRead, expectedSize, pct, mbPerSec);
                                lastProgress = now;
                            }
                        }
                        if (Thread.currentThread().isInterrupted() || totalRead != expectedSize) {
                            throw new RuntimeException("Download cancelled or incomplete");
                        }
                    }
                }

                return destination.toFile();
            } catch (Exception e) {
                if (destination != null) {
                    try {
                        Files.deleteIfExists(destination);
                    } catch (Exception cleanupError) {
                        e.addSuppressed(cleanupError);
                    }
                }
                throw new RuntimeException("Error during OTA update download: " + e.getMessage(), e);
            } finally {
                synchronized (this) {
                    downloadThread = null;
                }
            }
        }, command -> {
            downloadThread = new Thread(command, "TakeoutFix-UpdateDownload");
            downloadThread.setDaemon(true);
            downloadThread.start();
        });
    }

    static Path createDestination(Path updatesDir, String fileName) throws IOException {
        if (fileName == null || !fileName.matches("[A-Za-z0-9._-]{1,160}") || fileName.equals(".") || fileName.equals("..")) {
            throw new IllegalArgumentException("Invalid update filename");
        }
        return Files.createTempFile(updatesDir, "update-", "-" + fileName);
    }

    public synchronized void cancel() {
        if (downloadThread != null) downloadThread.interrupt();
    }
}

package com.takeoutfix.restore.infrastructure;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.List;
import java.util.function.IntConsumer;

/**
 * Safely unpacks one or more Google Takeout ZIP archives into a temporary directory
 * using Apache Commons Compress with Zip-Slip path traversal protection.
 */
public class TakeoutZipExtractor {

    public Path extractAll(List<File> zipFiles, IntConsumer onProgressPercent) throws IOException, InterruptedException {
        if (zipFiles == null || zipFiles.isEmpty()) {
            throw new IllegalArgumentException("At least one ZIP archive is required.");
        }
        Path tempRoot = Files.createTempDirectory("takeoutfix-unzip-");
        try {
            int totalArchives = zipFiles.size();
            for (int i = 0; i < totalArchives; i++) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                File zipFile = zipFiles.get(i);
                if (zipFile == null || !zipFile.isFile()) {
                    throw new IOException("Archive not found: " + zipFile);
                }
                extractSingleZip(zipFile, tempRoot);
                if (onProgressPercent != null) {
                    onProgressPercent.accept((int) (((i + 1) * 100L) / totalArchives));
                }
            }
            return tempRoot;
        } catch (IOException | InterruptedException | RuntimeException e) {
            deleteRecursively(tempRoot);
            throw e;
        }
    }

    static void extractSingleZip(File archive, Path destRoot) throws IOException, InterruptedException {
        Path normalizedRoot = destRoot.toAbsolutePath().normalize();
        try (ZipFile zip = ZipFile.builder().setFile(archive).get()) {
            Enumeration<ZipArchiveEntry> entries = zip.getEntries();
            while (entries.hasMoreElements()) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                ZipArchiveEntry entry = entries.nextElement();
                Path target = normalizedRoot.resolve(entry.getName()).normalize();
                if (!target.startsWith(normalizedRoot)) {
                    throw new IOException("Blocked unsafe ZIP entry path: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    if (target.getParent() != null) Files.createDirectories(target.getParent());
                    try (InputStream in = zip.getInputStream(entry)) {
                        Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
    }

    public static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) return;
        try (var stream = Files.walk(root)) {
            stream.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }
}

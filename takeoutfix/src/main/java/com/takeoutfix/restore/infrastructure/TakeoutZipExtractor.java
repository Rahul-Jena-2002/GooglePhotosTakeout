package com.takeoutfix.restore.infrastructure;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.StandardOpenOption;
import java.util.Enumeration;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;
import java.util.zip.CRC32;

/**
 * Safely unpacks one or more Google Takeout ZIP archives into a temporary directory
 * using Apache Commons Compress with Zip-Slip path traversal protection.
 */
public class TakeoutZipExtractor {
    /** Only fixed, locally written archive guidance is suitable for the scan dialog. */
    public static final class ArchiveProblem extends IOException {
        private ArchiveProblem(String message) { super(message); }
        private ArchiveProblem(String message, Throwable cause) { super(message, cause); }
    }

    private static final String INSUFFICIENT_SPACE = "Not enough temporary disk space to unpack the selected archives.";

    public Path extractAll(List<File> zipFiles, IntConsumer onProgressPercent) throws IOException, InterruptedException {
        if (zipFiles == null || zipFiles.isEmpty()) {
            throw new IllegalArgumentException("At least one ZIP archive is required.");
        }
        Path tempRoot = Files.createTempDirectory("takeoutfix-unzip-");
        try {
            checkArchiveSpace(zipFiles, tempRoot.toFile().getUsableSpace());
            int totalArchives = zipFiles.size();
            for (int i = 0; i < totalArchives; i++) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                File zipFile = zipFiles.get(i);
                extractSingleZip(zipFile, tempRoot);
                if (onProgressPercent != null) {
                    onProgressPercent.accept((int) (((i + 1) * 100L) / totalArchives));
                }
            }
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            return tempRoot;
        } catch (IOException | InterruptedException | RuntimeException e) {
            // Finish filesystem cleanup before restoring the interrupt flag for the caller.
            boolean interrupted = Thread.interrupted();
            try {
                deleteRecursively(tempRoot);
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
            throw e;
        }
    }

    static void checkArchiveSpace(List<File> archives, long available) throws IOException, InterruptedException {
        // Read only ZIP directories here. Check remaining space before subtraction to avoid overflow.
        long remaining = available;
        for (File archive : archives) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (archive == null || !archive.isFile()) throw new ArchiveProblem("A selected ZIP is missing. Select the archives again.");
            try (ZipFile zip = ZipFile.builder().setFile(archive).get()) {
                Enumeration<ZipArchiveEntry> entries = zip.getEntries();
                while (entries.hasMoreElements()) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    ZipArchiveEntry entry = entries.nextElement();
                    if (entry.isDirectory()) continue;
                    long size = entry.getSize();
                    if (size < 0) throw new ArchiveProblem("ZIP entry is missing its recorded file size.");
                    if (size > remaining) throw new ArchiveProblem(INSUFFICIENT_SPACE);
                    remaining -= size;
                }
            }
        }
    }

    static void extractSingleZip(File archive, Path destRoot) throws IOException, InterruptedException {
        extractSingleZip(archive, destRoot, () -> destRoot.toFile().getUsableSpace());
    }

    static void extractSingleZip(File archive, Path destRoot, LongSupplier usableSpace) throws IOException, InterruptedException {
        Path normalizedRoot = destRoot.toAbsolutePath().normalize();
        byte[] buffer = new byte[64 * 1024];
        try (ZipFile zip = ZipFile.builder().setFile(archive).get()) {
            Enumeration<ZipArchiveEntry> entries = zip.getEntries();
            while (entries.hasMoreElements()) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                ZipArchiveEntry entry = entries.nextElement();
                if (entry.isUnixSymlink()) {
                    throw new ArchiveProblem("The selected ZIP contains a symbolic link. Choose an archive of files and folders.");
                }
                Path target;
                try {
                    target = normalizedRoot.resolve(entry.getName()).normalize();
                } catch (InvalidPathException invalidPath) {
                    throw new ArchiveProblem("The selected ZIP contains a filename this operating system cannot use.", invalidPath);
                }
                if (!target.startsWith(normalizedRoot)) {
                    throw new ArchiveProblem("The selected ZIP contains an unsafe file path. Choose another archive.");
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    long available = usableSpace.getAsLong();
                    if (entry.getSize() > available) {
                        throw new ArchiveProblem(INSUFFICIENT_SPACE);
                    }
                    if (target.getParent() != null) Files.createDirectories(target.getParent());
                    copyEntry(zip, entry, target, buffer);
                }
            }
        }
    }

    private static void copyEntry(ZipFile zip, ZipArchiveEntry entry, Path target, byte[] buffer)
            throws IOException, InterruptedException {
        if (!zip.canReadEntryData(entry) || entry.getSize() < 0 || entry.getCrc() < 0) {
            throw new ArchiveProblem("ZIP entry has an unsupported format or missing file information.");
        }
        CRC32 checksum = new CRC32();
        long remaining = entry.getSize();
        try (InputStream input = zip.getInputStream(entry);
             OutputStream output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            while (true) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                int count = input.read(buffer);
                if (count == -1) break;
                if (count > remaining) throw new ArchiveProblem("ZIP entry exceeds its recorded size.");
                output.write(buffer, 0, count);
                checksum.update(buffer, 0, count);
                remaining -= count;
            }
        } catch (FileAlreadyExistsException e) {
            throw new ArchiveProblem("Selected archives contain more than one file at the same path.", e);
        }
        if (remaining != 0 || checksum.getValue() != entry.getCrc()) {
            throw new ArchiveProblem("ZIP entry is incomplete or damaged.");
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

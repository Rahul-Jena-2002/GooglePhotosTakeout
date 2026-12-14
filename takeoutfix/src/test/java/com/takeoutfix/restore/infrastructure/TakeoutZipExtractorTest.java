package com.takeoutfix.restore.infrastructure;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.UnixStat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TakeoutZipExtractorTest {

    @Test
    void refusesAnEntryThatCannotFitBeforeWritingIt(@TempDir Path tempDir) throws Exception {
        File archive = tempDir.resolve("large.zip").toFile();
        writeZip(archive, "Photos/photo.jpg", "photo fixture");
        Path output = Files.createDirectory(tempDir.resolve("output"));

        IOException error = assertThrows(IOException.class,
                () -> TakeoutZipExtractor.extractSingleZip(archive, output, () -> 1L));
        assertTrue(error.getMessage().contains("Not enough temporary disk space"));
        assertTrue(Files.notExists(output.resolve("Photos/photo.jpg")));

        TakeoutZipExtractor.extractSingleZip(archive, output, () -> 100L);
        assertEquals("photo fixture", Files.readString(output.resolve("Photos/photo.jpg")));
    }

    @Test
    void checksTheCombinedUncompressedSizeOfAllParts(@TempDir Path tempDir) throws Exception {
        File first = tempDir.resolve("takeout-001.zip").toFile();
        File second = tempDir.resolve("takeout-002.zip").toFile();
        writeZip(first, "Photos/IMG_1.jpg", "a".repeat(8_000));
        writeZip(second, "Photos/IMG_1.jpg.json", "b".repeat(4_000));
        List<File> archives = List.of(first, second);

        assertTrue(first.length() + second.length() < 8_000);
        IOException error = assertThrows(IOException.class,
                () -> TakeoutZipExtractor.checkArchiveSpace(archives, 11_999L));
        assertTrue(error.getMessage().contains("Not enough temporary disk space"));
        TakeoutZipExtractor.checkArchiveSpace(archives, 12_000L);
        assertTrue(first.isFile());
        assertTrue(second.isFile());
    }

    @Test
    void extractsMultipleArchivesAndCleansUpSafely(@TempDir Path tempDir) throws Exception {
        File z1 = tempDir.resolve("takeout-001.zip").toFile();
        File z2 = tempDir.resolve("takeout-002.zip").toFile();
        writeZip(z1, "Takeout/Google Photos/IMG_1.jpg", "photo-1");
        writeZip(z2, "Takeout/Google Photos/IMG_1.jpg.json", "{\"photoTakenTime\":{\"timestamp\":\"1700000000\"}}");

        TakeoutZipExtractor extractor = new TakeoutZipExtractor();
        Path unpacked = extractor.extractAll(List.of(z1, z2), null);
        try {
            assertTrue(Files.isRegularFile(unpacked.resolve("Takeout/Google Photos/IMG_1.jpg")));
            assertEquals("photo-1", Files.readString(unpacked.resolve("Takeout/Google Photos/IMG_1.jpg")));
            assertTrue(Files.isRegularFile(unpacked.resolve("Takeout/Google Photos/IMG_1.jpg.json")));
        } finally {
            TakeoutZipExtractor.deleteRecursively(unpacked);
        }
    }

    @Test
    void cancellationAtFinalProgressCleansTheCopyAndAllowsRetry(@TempDir Path tempDir) throws Exception {
        File archive = tempDir.resolve("takeout.zip").toFile();
        String photoName = UUID.randomUUID() + ".jpg";
        writeZip(archive, photoName, "photo fixture");
        byte[] original = Files.readAllBytes(archive.toPath());
        var extracted = new AtomicReference<Path>();
        TakeoutZipExtractor extractor = new TakeoutZipExtractor();
        try {
            assertThrows(InterruptedException.class, () -> extractor.extractAll(List.of(archive), percent -> {
                assertEquals(100, percent);
                Path systemTemp = Path.of(System.getProperty("java.io.tmpdir"));
                try (var paths = Files.list(systemTemp)) {
                    extracted.set(paths.filter(path -> path.getFileName().toString().startsWith("takeoutfix-unzip-"))
                            .filter(path -> Files.exists(path.resolve(photoName))).findFirst().orElseThrow());
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                Thread.currentThread().interrupt();
            }));
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(Files.notExists(extracted.get()), "The interrupted extraction must remove its temporary files");
        } finally {
            Thread.interrupted();
            TakeoutZipExtractor.deleteRecursively(extracted.get());
        }
        assertArrayEquals(original, Files.readAllBytes(archive.toPath()));

        Path retry = extractor.extractAll(List.of(archive), null);
        try {
            assertEquals("photo fixture", Files.readString(retry.resolve(photoName)));
        } finally {
            TakeoutZipExtractor.deleteRecursively(retry);
        }
    }

    @Test
    void blocksZipSlipTraversal(@TempDir Path tempDir) throws Exception {
        File evilZip = tempDir.resolve("evil.zip").toFile();
        writeZip(evilZip, "../../outside.txt", "bad");

        TakeoutZipExtractor extractor = new TakeoutZipExtractor();
        var error = assertThrows(TakeoutZipExtractor.ArchiveProblem.class, () -> extractor.extractAll(List.of(evilZip), null));
        assertEquals("The selected ZIP contains an unsafe file path. Choose another archive.", error.getMessage());
    }

    @Test
    void rejectsSymbolicLinksInsteadOfTreatingThemAsFiles(@TempDir Path tempDir) throws Exception {
        Path archive = tempDir.resolve("takeout.zip");
        try (var zip = new ZipArchiveOutputStream(archive)) {
            var link = new ZipArchiveEntry("Photos/link.jpg");
            link.setUnixMode(UnixStat.LINK_FLAG | 0777);
            zip.putArchiveEntry(link);
            zip.write("photo.jpg".getBytes(StandardCharsets.UTF_8));
            zip.closeArchiveEntry();
        }
        Path output = Files.createDirectory(tempDir.resolve("output"));
        IOException error = assertThrows(IOException.class,
                () -> TakeoutZipExtractor.extractSingleZip(archive.toFile(), output));
        assertTrue(error.getMessage().contains("contains a symbolic link"));
        assertTrue(Files.notExists(output.resolve("Photos/link.jpg")));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void reportsNamesWindowsCannotUse(@TempDir Path tempDir) throws Exception {
        File archive = tempDir.resolve("incompatible-name.zip").toFile();
        writeZip(archive, "Photos/photo?.jpg", "photo fixture");
        Path output = Files.createDirectory(tempDir.resolve("output"));
        IOException error = assertThrows(IOException.class,
                () -> TakeoutZipExtractor.extractSingleZip(archive, output));
        assertEquals("The selected ZIP contains a filename this operating system cannot use.", error.getMessage());
    }

    @Test
    void rejectsDuplicateFilePathsWithoutOverwritingTheFirst(@TempDir Path tempDir) throws Exception {
        File first = tempDir.resolve("first.zip").toFile();
        File second = tempDir.resolve("second.zip").toFile();
        writeZip(first, "Photos/IMG_1.jpg", "first photo");
        writeZip(second, "Photos/IMG_1.jpg", "different photo");
        Path output = Files.createDirectory(tempDir.resolve("unpacked"));
        TakeoutZipExtractor.extractSingleZip(first, output);
        IOException error = assertThrows(IOException.class, () -> TakeoutZipExtractor.extractSingleZip(second, output));
        assertEquals("Selected archives contain more than one file at the same path.", error.getMessage());
        assertEquals("first photo", Files.readString(output.resolve("Photos/IMG_1.jpg")));
        assertThrows(IOException.class, () -> new TakeoutZipExtractor().extractAll(List.of(first, second), null));
    }

    @Test
    void rejectsADamagedPhotoBeforeReturningTheExtractedFolder(@TempDir Path tempDir) throws Exception {
        Path archive = tempDir.resolve("takeout.zip");
        byte[] photo = "photo fixture".getBytes(StandardCharsets.UTF_8);
        var entry = new ZipEntry("IMG_1.jpg");
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(photo.length);
        var checksum = new CRC32();
        checksum.update(photo);
        entry.setCrc(checksum.getValue());
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(entry);
            zip.write(photo);
            zip.closeEntry();
        }
        byte[] bytes = Files.readAllBytes(archive);
        bytes[30 + entry.getName().length()] ^= 1; // Change one byte of the stored photo.
        Files.write(archive, bytes);

        IOException error = assertThrows(IOException.class,
                () -> new TakeoutZipExtractor().extractAll(List.of(archive.toFile()), null));
        assertEquals("ZIP entry is incomplete or damaged.", error.getMessage());
    }

    private static void writeZip(File target, String entryName, String content) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(target))) {
            zos.putNextEntry(new ZipEntry(entryName));
            zos.write(content.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
    }
}

package com.takeoutfix.restore.infrastructure;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TakeoutZipExtractorTest {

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
    void blocksZipSlipTraversal(@TempDir Path tempDir) throws Exception {
        File evilZip = tempDir.resolve("evil.zip").toFile();
        writeZip(evilZip, "../../outside.txt", "bad");

        TakeoutZipExtractor extractor = new TakeoutZipExtractor();
        assertThrows(IOException.class, () -> extractor.extractAll(List.of(evilZip), null));
    }

    private static void writeZip(File target, String entryName, String content) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(target))) {
            zos.putNextEntry(new ZipEntry(entryName));
            zos.write(content.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
    }
}

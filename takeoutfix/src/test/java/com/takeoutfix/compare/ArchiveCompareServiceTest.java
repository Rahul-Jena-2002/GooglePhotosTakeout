package com.takeoutfix.compare;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.takeoutfix.compare.ArchiveCompareService.Outcome.BACKUP_ONLY;
import static com.takeoutfix.compare.ArchiveCompareService.Outcome.DIFFERENT;
import static com.takeoutfix.compare.ArchiveCompareService.Outcome.ORIGINAL_ONLY;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ArchiveCompareServiceTest {
    @Test
    void comparesMediaByRelativePathAndLeavesBothFoldersUntouched(@TempDir Path fixture) throws Exception {
        Path original = Files.createDirectories(fixture.resolve("original"));
        Path backup = Files.createDirectories(fixture.resolve("backup"));
        Path originalAlbum = Files.createDirectory(original.resolve("album"));
        Path backupAlbum = Files.createDirectory(backup.resolve("album"));
        byte[] sourceBytes = new byte[65537];
        byte[] backupBytes = sourceBytes.clone();
        backupBytes[65536] = 1;
        Files.write(originalAlbum.resolve("a.jpg"), sourceBytes);
        Files.write(backupAlbum.resolve("a.jpg"), backupBytes);
        Files.write(originalAlbum.resolve("b.jpg"), sourceBytes);
        Files.write(backupAlbum.resolve("b.jpg"), sourceBytes);
        Files.writeString(original.resolve("missing.jpg"), "original only");
        Files.writeString(backup.resolve("extra.mov"), "backup only");
        Files.writeString(original.resolve("missing.jpg.json"), "{}");

        var result = new ArchiveCompareService().compare(original.toFile(), backup.toFile());

        assertEquals(1, result.identical());
        assertEquals(List.of(
                new ArchiveCompareService.Difference(Path.of("album", "a.jpg"), DIFFERENT),
                new ArchiveCompareService.Difference(Path.of("extra.mov"), BACKUP_ONLY),
                new ArchiveCompareService.Difference(Path.of("missing.jpg"), ORIGINAL_ONLY)), result.differences());
        assertArrayEquals(sourceBytes, Files.readAllBytes(originalAlbum.resolve("a.jpg")));
        assertArrayEquals(backupBytes, Files.readAllBytes(backupAlbum.resolve("a.jpg")));
        assertEquals("original only", Files.readString(original.resolve("missing.jpg")));
        assertEquals("backup only", Files.readString(backup.resolve("extra.mov")));
    }
}

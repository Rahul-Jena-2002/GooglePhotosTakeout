package com.takeoutfix.duplicates;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DuplicateScanServiceTest {

    @Test
    void findsExactDuplicatesAndQuarantinesSafely(@TempDir Path tempDir) throws Exception {
        Path a = tempDir.resolve("IMG_1.jpg");
        Path b = tempDir.resolve("IMG_1_copy.jpg");
        Path c = tempDir.resolve("IMG_unique.jpg");
        byte[] same = "identical-photo-bytes".getBytes();
        Files.write(a, same);
        Files.write(b, same);
        Files.write(c, "different-photo-bytes".getBytes());

        DuplicateScanService service = new DuplicateScanService();
        DuplicateScanService.ScanResult result = service.scan(tempDir.toFile());

        assertEquals(3, result.totalFilesScanned());
        assertEquals(1, result.groups().size());
        assertEquals(2, result.groups().getFirst().files().size());
        assertEquals(same.length, result.recoverableBytes());

        Path quarantineDir = tempDir.resolve("_TakeoutFix_Quarantine");
        List<Path> moved = service.quarantineFiles(List.of(b), quarantineDir);
        assertEquals(1, moved.size());
        assertFalse(Files.exists(b));
        assertTrue(Files.exists(moved.getFirst()));
        assertTrue(Files.exists(a));

        List<Path> quarantined = service.listQuarantinedFiles(quarantineDir);
        assertEquals(1, quarantined.size());

        List<Path> restored = service.restoreFromQuarantine(quarantined, tempDir);
        assertEquals(1, restored.size());
        assertTrue(Files.exists(restored.getFirst()));
        assertTrue(service.listQuarantinedFiles(quarantineDir).isEmpty());
    }
}

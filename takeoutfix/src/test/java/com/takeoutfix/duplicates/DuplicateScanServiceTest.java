package com.takeoutfix.duplicates;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DuplicateScanServiceTest {

    @Test
    void rescanningDoesNotIncludeQuarantinedCopies(@TempDir Path library) throws Exception {
        var service = new DuplicateScanService();
        Path first = library.resolve("first.png");
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(12, 12, 1), "png", first.toFile());
        Path copy = Files.copy(first, library.resolve("copy.png"));
        Path quarantine = library.resolve(DuplicateScanService.QUARANTINE);
        assertEquals(1, service.scanVisuallySimilar(library.toFile(), 6, null).groups().size());
        var moved = service.quarantineFiles(List.of(copy), quarantine);
        assertEquals(1, service.scan(library.toFile()).totalFilesScanned());
        assertTrue(service.scanVisuallySimilar(library.toFile(), 6, null).groups().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.scan(quarantine.toFile()));
        assertThrows(IOException.class, () -> service.quarantineFiles(moved, quarantine));
        assertEquals(moved, service.listQuarantinedFiles(quarantine));
    }

    @Test
    void quarantineRejectsOutsideFilesAndChangedSelections(@TempDir Path temp) throws Exception {
        var service = new DuplicateScanService();
        Path root = Files.createDirectory(temp.resolve("library"));
        Path outside = Files.writeString(temp.resolve("outside.jpg"), "untouched");
        Path quarantine = Files.createDirectory(root.resolve(DuplicateScanService.QUARANTINE));
        assertThrows(IOException.class, () -> service.quarantineFiles(List.of(outside), quarantine));
        assertThrows(IOException.class, () -> service.deletePermanently(List.of(outside)));
        Path copy = Files.writeString(quarantine.resolve("copy.jpg"), "copy");
        assertThrows(IOException.class, () -> service.deletePermanently(List.of(copy)));
        List<Path> items = service.listQuarantinedFiles(quarantine);
        Files.writeString(copy, "replacement");
        assertThrows(IOException.class, () -> service.deletePermanently(items));
        assertThrows(IOException.class, () -> service.restoreFromQuarantine(items, root));
        assertEquals("replacement", Files.readString(copy));
        assertEquals(1, service.deletePermanently(service.listQuarantinedFiles(quarantine)));
        assertFalse(Files.exists(copy));
        assertEquals("untouched", Files.readString(outside));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void quarantineCannotBeRedirectedThroughAJunction(@TempDir Path temp) throws Exception {
        var service = new DuplicateScanService();
        Path library = Files.createDirectory(temp.resolve("library"));
        Path original = Files.writeString(library.resolve("photo.jpg"), "keep");
        Path quarantine = Files.createDirectory(library.resolve(DuplicateScanService.QUARANTINE));
        Files.writeString(quarantine.resolve("copy.jpg"), "copy");
        var items = service.listQuarantinedFiles(quarantine);
        Path other = Files.move(quarantine, temp.resolve("other"));
        var process = new ProcessBuilder("cmd", "/c", "mklink", "/J", quarantine.toString(), other.toString())
                .redirectErrorStream(true).start();
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(0, process.exitValue());
        try {
            assertThrows(IOException.class, () -> service.deletePermanently(items));
            assertThrows(IOException.class, () -> service.restoreFromQuarantine(items, library));
            assertThrows(IOException.class, () -> service.listQuarantinedFiles(quarantine));
            assertThrows(IOException.class, () -> service.quarantineFiles(List.of(original), quarantine));
            assertEquals("keep", Files.readString(original));
            assertEquals("copy", Files.readString(other.resolve("copy.jpg")));
        } finally {
            Files.delete(quarantine);
        }
    }

    @Test
    void concurrentMovesKeepBothFiles(@TempDir Path tempDir) throws Exception {
        try (var workers = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 20; i++) {
                Path run = Files.createDirectory(tempDir.resolve("run-" + i));
                Path one = Files.writeString(Files.createDirectory(run.resolve("one")).resolve("photo.jpg"), "first");
                Path two = Files.writeString(Files.createDirectory(run.resolve("two")).resolve("photo.jpg"), "second");
                Path quarantine = Files.createDirectory(run.resolve("quarantine"));
                CountDownLatch start = new CountDownLatch(1);
                var tasks = List.of(one, two).stream().map(source -> workers.submit(() -> {
                    start.await();
                    try {
                        new DuplicateScanService().quarantineFiles(List.of(source), quarantine);
                    } catch (java.nio.file.FileAlreadyExistsException expected) {
                        // A racing move may win the destination name.
                    }
                    return null;
                })).toList();
                start.countDown();
                for (var task : tasks) task.get();
                try (var files = Files.walk(run)) {
                    var contents = files.filter(Files::isRegularFile).map(path -> {
                        try { return Files.readString(path); }
                        catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
                    }).sorted().toList();
                    assertEquals(List.of("first", "second"), contents);
                }
            }
        }
    }

    @Test
    void preservesExistingNamesWhenMovingAndRestoring(@TempDir Path tempDir) throws Exception {
        Path sourceDir = Files.createDirectory(tempDir.resolve("source"));
        Path quarantine = Files.createDirectory(tempDir.resolve("quarantine"));
        Path source = Files.writeString(sourceDir.resolve("photo.jpg"), "new");
        Files.writeString(quarantine.resolve("photo.jpg"), "existing");
        DuplicateScanService service = new DuplicateScanService();
        Path moved = service.quarantineFiles(List.of(source), quarantine).getFirst();
        assertEquals("existing", Files.readString(quarantine.resolve("photo.jpg")));
        assertEquals("new", Files.readString(moved));

        Files.writeString(source, "replacement");
        Path restored = service.restoreFromQuarantine(List.of(moved), sourceDir).getFirst();
        assertEquals("replacement", Files.readString(source));
        assertEquals("new", Files.readString(restored));
    }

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

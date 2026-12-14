package com.takeoutfix.shared.history;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RunResultsParserTest {
    @Test
    void disconnectedRunReappearsAfterReconnection(@TempDir Path dir) throws Exception {
        Path index = dir.resolve("runs.json");
        String checkpoint = com.takeoutfix.restore.infrastructure.RestorationCheckpoint.CHECKPOINT_FILENAME;
        Files.createFile(dir.resolve(checkpoint));
        Path drive = dir.resolve("drive");
        RunResultsParser.recordResumableRun(index, dir.toString(), dir.toString());
        RunResultsParser.recordResumableRun(index, dir.toString(), drive.toString());
        String saved = Files.readString(index);
        assertEquals(1, RunResultsParser.listActiveResumableRuns(index).size());
        assertEquals(saved, Files.readString(index));
        Files.createFile(Files.createDirectories(drive.resolve("TakeoutFix Restored")).resolve(checkpoint));
        assertEquals(2, RunResultsParser.listActiveResumableRuns(index).size());
        RunResultsParser.clearResumableRun(index, dir.toString());
        assertEquals(drive.toString(), RunResultsParser.listActiveResumableRuns(index).getFirst().outputPath());
    }

    @Test
    void malformedRowsDoNotHideOtherRunsOrOverwriteDamagedIndex(@TempDir Path dir) throws Exception {
        Path index = dir.resolve("runs.json");
        Files.createFile(dir.resolve(com.takeoutfix.restore.infrastructure.RestorationCheckpoint.CHECKPOINT_FILENAME));
        RunResultsParser.recordResumableRun(index, dir.toString(), dir.toString());
        var rows = new org.json.JSONArray(Files.readString(index));
        rows.put(new org.json.JSONObject().put("sourcePath", dir.toString()).put("outputPath", "bad\0path"));
        rows.put(42);
        Files.writeString(index, rows.toString());
        assertEquals(1, RunResultsParser.listActiveResumableRuns(index).size());
        Files.writeString(index, "[{");
        RunResultsParser.clearResumableRun(index, dir.toString());
        RunResultsParser.recordResumableRun(index, dir.toString(), dir.toString());
        assertEquals("[{", Files.readString(index));
    }

    @Test
    void parsesOnlyEventPrefixesAndCountsDateWarningsOnce(@TempDir Path dir) throws Exception {
        Path report = Files.writeString(dir.resolve("restoration_log.log"), """
                [2026-11-26 10:00:01] [INFO] Added [SUCCESS] Restored holiday.jpg to ZIP
                [2026-11-26 10:00:02] [WARN] [FILE DATE] beach.jpg -> Embedded metadata restored. The exFAT destination cannot store this date as a filesystem timestamp.
                [2026-11-26 10:00:03] [SUCCESS] [SUCCESS] Restored beach.jpg -> beach.jpg
                [2026-11-26 10:00:04] [ERROR] [ERROR] album/[SUCCESS] Restored trip.jpg -> Could not restore
                [2026-11-26 10:00:05] [WARN] [NO META] album/[ERROR] sample.jpg -> copying to metadata_not_found
                [10:00:06] [SUCCESS] [FILENAME DATE] IMG_20260612.jpg -> Timestamp -> IMG_20260612.jpg
                [FILE DATE] legacy.jpg -> File timestamp restored
                [ERROR] [ZIP WRITE] album/missing.mp4 -> Could not write the file
                """);
        var results = RunResultsParser.parseLog(report);
        assertEquals(3, results.completedCount());
        assertEquals(2, results.errorCount());
        assertEquals(1, results.noMetadataCount());
        assertEquals("[SUCCESS] Restored trip.jpg", results.entries().get(1).fileName());
        assertEquals(RunResultsParser.Outcome.ERROR, results.entries().get(1).outcome());
        assertEquals("album/missing.mp4", results.entries().getLast().sourceRelative());
    }


    @Test
    void parsesCompletedNoMetaAndErrorLogLinesWithFolderBreakdown(@TempDir Path tempDir) throws Exception {
        Path restoredFile = tempDir.resolve("2025/01/IMG_001.jpg");
        Files.createDirectories(restoredFile.getParent());
        Files.writeString(restoredFile, "img");

        Path logFile = tempDir.resolve("restoration_log-test.log");
        Files.writeString(logFile, """
                [SUCCESS] Restored Photos from 2025/IMG_001.jpg -> 2025/01/IMG_001.jpg
                [NO META] Shared/CLIP_002.mp4 -> copying to metadata_not_found
                [ERROR] Broken/CORRUPT.jpg -> Unreadable JPEG header
                """);

        RunResultsParser.ParsedRunResults parsed = RunResultsParser.parseLog(logFile);
        assertEquals(3, parsed.entries().size());
        assertEquals(1, parsed.completedCount());
        assertEquals(1, parsed.noMetadataCount());
        assertEquals(1, parsed.errorCount());
        assertEquals(RunResultsParser.MediaKind.IMAGE, parsed.entries().get(0).mediaKind());
        assertEquals(RunResultsParser.MediaKind.VIDEO, parsed.entries().get(1).mediaKind());
        assertEquals(1, parsed.folderCounts().get("Photos from 2025"));
    }

    @Test
    void findsFilesReferencedByOlderDestinationRelativeReports(@TempDir Path tempDir) throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("TakeoutFix Restore").resolve("Album"));
        Path restored = Files.writeString(root.resolve("photo.jpg"), "fixture");
        Path report = Files.writeString(root.resolve("restoration_log.log"), """
                [SUCCESS] Restored older-photo.jpg -> TakeoutFix Restore/Album/photo.jpg
                [FILENAME DATE] older-copy.jpg -> Timestamp -> Album/photo.jpg
                """);

        var entries = RunResultsParser.parseLog(report).entries();
        assertEquals(2, entries.size());
        assertEquals(restored.toRealPath().toFile(), entries.get(0).resolvedOutputFile());
        assertEquals(restored.toRealPath().toFile(), entries.get(1).resolvedOutputFile());
    }
}

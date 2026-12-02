package com.takeoutfix.shared.history;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RunResultsParserTest {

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
}

package com.takeoutfix.restore.infrastructure;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtractionPolicyTest {

    @Test
    void filtersEditedVariantsAccordingToPolicy(@TempDir Path tempDir) throws Exception {
        File orig = Files.writeString(tempDir.resolve("IMG_100.jpg"), "orig").toFile();
        File edited = Files.writeString(tempDir.resolve("IMG_100-edited.jpg"), "edit").toFile();
        File solo = Files.writeString(tempDir.resolve("IMG_101.jpg"), "solo").toFile();

        List<File> all = List.of(orig, edited, solo);
        assertEquals(3, ExtractionService.filterByEditedPolicy(all, ExtractionService.EditedPolicy.KEEP_BOTH).size());

        List<File> preferEdited = ExtractionService.filterByEditedPolicy(all, ExtractionService.EditedPolicy.PREFER_EDITED);
        assertEquals(List.of(edited, solo), preferEdited);

        List<File> originalOnly = ExtractionService.filterByEditedPolicy(all, ExtractionService.EditedPolicy.ORIGINAL_ONLY);
        assertEquals(List.of(orig, solo), originalOnly);
    }

    @Test
    void pairsLivePhotoClipWithStillPhotoJson(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("IMG_200.heic"), "still");
        File mov = Files.writeString(tempDir.resolve("IMG_200.mov"), "clip").toFile();
        File json = Files.writeString(tempDir.resolve("IMG_200.heic.supplemental-metadata.json"), "{\"photoTakenTime\":{\"timestamp\":\"1700000000\"}}").toFile();

        MetadataMatcher matcher = new MetadataMatcher();
        Map<String, File[]> cache = new ConcurrentHashMap<>();
        var matched = matcher.findLivePhotoCompanionJson(mov, cache);
        assertTrue(matched.isPresent());
        assertEquals(json.getName(), matched.get().getName());
    }
}

package com.takeoutfix.metadata;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetadataEditorServiceTest {

    @Test
    void buildsExifToolWriteArgsForNonBlankFieldsOnly() {
        var patch = new MetadataEditorService.MetadataPatch(
                "2024:08:15 14:30:00",
                "37.4220",
                "",
                "Google",
                "",
                "Beach trip",
                ""
        );
        assertFalse(patch.isEmpty());

        List<String> args = MetadataEditorService.buildWriteArgs(patch, false);
        assertTrue(args.contains("-overwrite_original"));
        assertTrue(args.contains("-DateTimeOriginal=2024:08:15 14:30:00"));
        assertTrue(args.contains("-CreateDate=2024:08:15 14:30:00"));
        assertTrue(args.contains("-GPSLatitude=37.4220"));
        assertTrue(args.contains("-Make=Google"));
        assertTrue(args.contains("-ImageDescription=Beach trip"));
        assertFalse(args.stream().anyMatch(a -> a.startsWith("-GPSLongitude=")));
        assertFalse(args.stream().anyMatch(a -> a.startsWith("-Model=")));

        List<String> backupArgs = MetadataEditorService.buildWriteArgs(patch, true);
        assertFalse(backupArgs.contains("-overwrite_original"));
        assertEquals(5, backupArgs.size());
    }

    @Test
    void buildsTimeZoneShiftAndGpsStripArgs() {
        var shiftAndStrip = new MetadataEditorService.MetadataPatch(
                "", "37.0", "-122.0", "", "", "", "", 330, true
        );
        List<String> args = MetadataEditorService.buildWriteArgs(shiftAndStrip, false);
        assertTrue(args.contains("-AllDates+=0:0:0 05:30:0"));
        assertTrue(args.contains("-GPS:all="));
        assertFalse(args.stream().anyMatch(a -> a.startsWith("-GPSLatitude=")));
    }
}

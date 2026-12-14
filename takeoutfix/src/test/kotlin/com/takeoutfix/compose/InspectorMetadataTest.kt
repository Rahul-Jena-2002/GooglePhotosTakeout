package com.takeoutfix.compose

import com.takeoutfix.compose.ui.workspaces.inspectorSummary
import com.takeoutfix.compose.ui.workspaces.parseInspectorTags
import com.takeoutfix.compose.ui.workspaces.readInspectorTags
import com.takeoutfix.compose.ui.workspaces.loadVideoThumbnail
import org.junit.Assert.*
import org.junit.Test

class InspectorMetadataTest {
    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()

    @Test fun readsOneVideoFrameAndHandlesBrokenVideo() {
        val video = temp.newFile("test clip.mp4")
        assertNull(loadVideoThumbnail(video))
        val encoder = try {
            ProcessBuilder("ffmpeg", "-nostdin", "-v", "error", "-y", "-f", "lavfi",
                "-i", "color=blue:size=320x180", "-frames:v", "1", "-c:v", "mpeg4", video.absolutePath).start()
        } catch (missing: java.io.IOException) {
            org.junit.Assume.assumeNoException(missing)
            return
        }
        try {
            assertTrue(encoder.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(0, encoder.exitValue())
        } finally {
            if (encoder.isAlive) encoder.destroyForcibly()
        }
        val frame = requireNotNull(loadVideoThumbnail(video))
        assertTrue(frame.width in 1..720 && frame.height in 1..480)
    }

    @Test fun bundledLogoCanBeReadWithoutModifyingIt() {
        val logo = java.io.File("src/main/resources/icons/icon.png")
        val original = logo.readBytes()
        val tags = readInspectorTags(logo)
        assertEquals("PNG", tags["File:FileType"])
        assertEquals("512x512", inspectorSummary(tags)["Dimensions"])
        assertArrayEquals(original, logo.readBytes())
        assertNotNull(javaClass.getResource("/icons/icon.png"))
    }

    @Test fun keepsOriginalTagsAndSeparatesTheOffset() {
        val tags = parseInspectorTags("""[{"SourceFile":"x","ExifIFD:DateTimeOriginal":"2024:01:12 14:48:00","ExifIFD:OffsetTimeOriginal":"+05:30","IFD0:Model":"X100F","ExifIFD:LensModel":"23 mm","Other:Tag":"extra"}]""")
        val summary = inspectorSummary(tags)
        assertEquals("2024-01-12 14:48:00", summary["Date taken"])
        assertEquals("+05:30", summary["UTC offset"])
        assertEquals("X100F", summary["Camera"])
        assertEquals("23 mm", summary["Lens"])
        assertFalse(tags.containsKey("SourceFile"))
        assertEquals("extra", tags["Other:Tag"])
    }

    @Test fun videoCreationDoesNotImplyTimeZoneOrCaptureTime() {
        val fields = inspectorSummary(mapOf("QuickTime:CreateDate" to "2024:01:12 09:18:00", "QuickTime:Duration" to "7 s"))
        assertEquals(mapOf("QuickTime creation date" to "2024-01-12 09:18:00", "Duration" to "7 s"), fields)
    }

    @Test fun missingAndInvalidValuesStayAbsent() {
        assertTrue(parseInspectorTags("invalid").isEmpty())
        assertTrue(parseInspectorTags("""[{"SourceFile":"x","IFD0:Model":null}]""").isEmpty())
        assertTrue(inspectorSummary(mapOf("QuickTime:CreateDate" to "0000:00:00 00:00:00")).isEmpty())
    }
}

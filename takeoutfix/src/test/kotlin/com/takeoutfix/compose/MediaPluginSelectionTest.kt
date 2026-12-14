package com.takeoutfix.compose

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.takeoutfix.compose.plugins.imagefixer.ImageFixerPlugin
import com.takeoutfix.compose.plugins.videoencoder.VideoEncoderPlugin
import com.takeoutfix.compose.theme.TakeoutTheme
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import java.awt.image.BufferedImage
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaPluginSelectionTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun imageScanIgnoresQuarantineAndClearsOnFolderChange() {
        val folder = temporary.newFolder("photos")
        val original = folder.resolve("sample.png")
        ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", original)
        val before = original.readBytes()
        original.copyTo(folder.resolve("_TakeoutFix_Quarantine/copy.png"))
        original.copyTo(folder.resolve("_TakeoutFix_RepairedImages-old/copy.png"))
        val plugin = ImageFixerPlugin()
        val state = TakeoutAppState()
        compose.setContent {
            TakeoutTheme(darkTheme = false, reduceMotion = true) { plugin.Content(state) }
        }
        val path = compose.onNodeWithContentDescription("Folder to repair")
        path.performTextReplacement(folder.absolutePath)
        compose.runOnIdle { state.activeTaskCount = 1 }
        compose.onNodeWithText("Scan & repair").assertIsNotEnabled()
        compose.runOnIdle { state.activeTaskCount = 0 }
        compose.onNodeWithText("Scan & repair").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("sample.png").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText("copy.png", substring = true).assertCountEquals(0)
        path.performTextReplacement(temporary.newFolder("empty").absolutePath)
        compose.onNodeWithText("sample.png").assertDoesNotExist()
        assertArrayEquals(before, original.readBytes())
    }

    @Test
    fun videoCopiesAreLocalAndChangingModeClearsResults() {
        val folder = temporary.newFolder("videos")
        val original = folder.resolve("sample.mp4")
        val generator = try {
            ProcessBuilder("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "color=size=64x64:duration=0.2", "-c:v", "mpeg4", original.absolutePath).inheritIO().start()
        } catch (missing: IOException) {
            assumeNoException("FFmpeg required for video integration", missing)
            return
        }
        assertTrue(generator.waitFor(15, TimeUnit.SECONDS))
        assertEquals(0, generator.exitValue())
        val before = original.readBytes()
        original.copyTo(folder.resolve("_TakeoutFix_Quarantine/copy.mp4"))
        folder.resolve("broken.mp4").writeText("invalid")
        val plugin = VideoEncoderPlugin()
        val state = TakeoutAppState()
        compose.setContent {
            TakeoutTheme(darkTheme = true, reduceMotion = true) { plugin.Content(state) }
        }
        compose.onNodeWithContentDescription("Video folder").performTextReplacement(folder.absolutePath)
        compose.runOnIdle { state.activePreparationCount = 1 }
        compose.onNodeWithText("Start").assertIsNotEnabled()
        compose.runOnIdle { state.activePreparationCount = 0 }
        compose.onNodeWithText("Start").performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("Saved 1 of 2 videos", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        val output = folder.listFiles()!!.single { it.name.startsWith("_TakeoutFix_EncodedVideos-") }
        assertEquals("sample.mp4", output.listFiles()!!.single().name)
        assertTrue(output.resolve("sample.mp4").length() > 0)
        assertArrayEquals(before, original.readBytes())
        compose.onNodeWithText("Convert to MP4 (H.264)").performClick()
        compose.onNodeWithText("sample.mp4").assertDoesNotExist()
        compose.onNodeWithText("Saved 1 of 2 videos", substring = true).assertDoesNotExist()
    }
}

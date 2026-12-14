package com.takeoutfix.compose

import com.formdev.flatlaf.util.SystemInfo
import javax.swing.*
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class WindowThemeTest {
    @Test fun menuFollowsThemeInBothDirections() {
        assumeTrue(SystemInfo.isWindows && !java.awt.GraphicsEnvironment.isHeadless())
        SwingUtilities.invokeAndWait {
            val previous = UIManager.getLookAndFeel()
            val frame = JFrame()
            try {
                val menu = JMenu("File").apply { add(JMenuItem("Open")) }
                val bar = JMenuBar().apply { add(menu) }
                frame.jMenuBar = bar
                frame.pack()
                applyWindowTheme(frame, true)
                assertTrue(bar.isOpaque)
                assertTrue(bar.background.red < menu.foreground.red)
                applyWindowTheme(frame, false)
                assertTrue(bar.background.red > menu.foreground.red)
            } finally {
                frame.dispose()
                UIManager.setLookAndFeel(previous)
            }
        }
    }
}

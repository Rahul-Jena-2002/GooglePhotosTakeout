package com.takeoutfix.shared.theme;

import java.awt.Color;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Dynamic theme manager supporting seamless Light / Dark mode switching.
 * Neutral surfaces with semantic accents for Light and Dark modes.
 */
public final class ThemeColors {
    private ThemeColors() {}

    private static boolean dark = false;
    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    public static boolean isDark() {
        return dark;
    }

    public static void setDark(boolean isDarkMode) {
        dark = isDarkMode;
        for (Runnable r : listeners) {
            try { r.run(); } catch (Exception ignored) {}
        }
    }

    public static void addThemeListener(Runnable r) {
        listeners.add(r);
    }

    // Dynamic Canvas & Surface getters
    public static Color canvasBg() {
        return dark ? new Color(0x222629) : new Color(0xF1F3F2);
    }

    public static Color cardBg() {
        return dark ? new Color(0x2C3033) : new Color(0xFAFBFA);
    }

    public static Color cardBorder() {
        return dark ? new Color(0x454C51) : new Color(0xD5DAD8);
    }

    public static Color inputBg() {
        return dark ? new Color(0x222629) : new Color(0xF6F8F7);
    }

    public static Color inputBorder() {
        return dark ? new Color(0x454C51) : new Color(0xAAB6B1);
    }

    public static Color pillBg() {
        return dark ? new Color(0x454C51) : new Color(0xE1E7E4);
    }

    // Console terminal
    public static Color consoleBg() {
        return dark ? new Color(0x24282B) : new Color(15, 23, 42);          // #24282b vs #0f172a
    }

    public static Color consoleText() {
        return dark ? new Color(0xEBEEF0) : new Color(241, 245, 249);  // #ebeef0 vs #f1f5f9
    }

    // Buttons
    public static Color primaryButtonBg() {
        return accent();
    }

    public static Color primaryButtonHover() {
        return accentHover();
    }

    public static Color primaryButtonText() {
        return dark ? new Color(0x222629) : new Color(255, 255, 255);     // #222629 vs #ffffff
    }

    public static Color secondaryButtonBg() {
        return pillBg();
    }

    public static Color secondaryButtonText() {
        return textPrimary();
    }

    // Accents
    public static Color accent() {
        return dark ? new Color(0xBEA7F5) : new Color(0x6942B8);
    }

    public static Color accentHover() {
        return dark ? new Color(0xCEBCFA) : new Color(0x59369F);
    }

    public static Color accentLight() {
        return dark ? new Color(0x3B344A) : new Color(0xEAE3F8);
    }

    // Status Colors
    public static Color success() {
        return dark ? new Color(0x8CC4A0) : new Color(0x276939);
    }

    public static Color successLight() {
        return dark ? new Color(38, 59, 50) : new Color(236, 253, 245);     // #263b32 vs #ecfdf5
    }

    public static Color warning() {
        return dark ? new Color(0xD7BC84) : new Color(0x8A4C16);
    }

    public static Color warningLight() {
        return dark ? new Color(61, 58, 43) : new Color(254, 243, 199);     // #3d3a2b vs #fef3c7
    }

    public static Color danger() {
        return dark ? new Color(0xE6A09A) : new Color(0xA82D30);
    }

    public static Color dangerLight() {
        return dark ? new Color(68, 44, 54) : new Color(254, 242, 242);     // #442c36 vs #fef2f2
    }

    // Typography
    public static Color textPrimary() {
        return dark ? new Color(0xEBEEF0) : new Color(0x202A2D);
    }

    public static Color textSecondary() {
        return dark ? new Color(0xC6CDD1) : new Color(0x4E6268);
    }

    public static Color textMuted() {
        return dark ? new Color(0xA0ABB1) : new Color(0x4E6268);
    }

    // Static default constants for components needing direct constant references (Light mode defaults)
    public static final Color CANVAS_BG = new Color(248, 250, 252);
    public static final Color CARD_BG = new Color(255, 255, 255);
    public static final Color CARD_BORDER = new Color(226, 232, 240);
    public static final Color INPUT_BG = new Color(248, 250, 252);
    public static final Color INPUT_BORDER = new Color(203, 213, 225);
    public static final Color PILL_BG = new Color(241, 245, 249);
    public static final Color CONSOLE_BG = new Color(15, 23, 42);
    public static final Color CONSOLE_TEXT = new Color(226, 232, 240);
    public static final Color BUTTON_BLACK = new Color(15, 23, 42);
    public static final Color BUTTON_TEXT = new Color(255, 255, 255);
    public static final Color ACCENT = new Color(99, 102, 241);
    public static final Color ACCENT_HOVER = new Color(79, 70, 229);
    public static final Color ACCENT_LIGHT = new Color(238, 242, 255);
    public static final Color SUCCESS = new Color(16, 185, 129);
    public static final Color SUCCESS_LIGHT = new Color(236, 253, 245);
    public static final Color WARNING = new Color(245, 158, 11);
    public static final Color WARNING_LIGHT = new Color(254, 243, 199);
    public static final Color DANGER = new Color(239, 68, 68);
    public static final Color DANGER_LIGHT = new Color(254, 242, 242);
    public static final Color TEXT_PRIMARY = new Color(15, 23, 42);
    public static final Color TEXT_SECONDARY = new Color(100, 116, 139);
    public static final Color TEXT_MUTED = new Color(148, 163, 184);
}

package com.kj.glassiptv;

import android.content.Context;

/** How see-through the menus over the live picture are. The text keeps a shadow so it stays readable. */
final class Glass {
    static final String[] NAMES = {"Off (solid)", "Light", "Medium", "Clear"};
    /** Opacity of the panels, per level. */
    private static final int[] PANEL = {0xF2, 0xA8, 0x80, 0x4D};
    /** Opacity of the guide's cells (they sit on the guide's own panel). */
    private static final int[] CELL = {0xFF, 0x8C, 0x66, 0x40};
    private static final int DEFAULT = 2;

    private Glass() {}

    static int level(Context c) {
        return Math.max(0, Math.min(NAMES.length - 1, Prefs.app(c).getInt("glass", DEFAULT)));
    }

    static void set(Context c, int level) {
        Prefs.app(c).edit().putInt("glass", level).apply();
    }

    static boolean on(Context c) {
        return level(c) > 0;
    }

    /** Background of a menu or panel over the picture. */
    static int panel(Context c) {
        return on(c) ? alpha(Skin.color(c, R.attr.skBg), PANEL[level(c)]) : Skin.color(c, R.attr.skOverlay);
    }

    /** The smaller information card: a little denser than the panels, it holds small text. */
    static int card(Context c) {
        return on(c) ? alpha(Skin.color(c, R.attr.skSurface), Math.min(0xE6, PANEL[level(c)] + 0x20)) : Skin.color(c, R.attr.skCard);
    }

    static int cell(Context c, int color) {
        return on(c) ? alpha(color, CELL[level(c)]) : color;
    }

    private static int alpha(int color, int a) {
        return (color & 0xFFFFFF) | (a << 24);
    }
}

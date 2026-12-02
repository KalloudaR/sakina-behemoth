package com.kj.glassiptv;

import android.content.Context;

import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.AspectRatioFrameLayout;

/**
 * Fit / Fill / Zoom. Scaling up to the TV's resolution is done by the Fire TV's hardware scaler in
 * every mode; this only decides how the picture meets the screen edges.
 */
@OptIn(markerClass = UnstableApi.class)
final class PictureSize {
    static final int FIT = 0, FILL = 1, ZOOM = 2;
    private static final String[] NAMES = {"Fit (whole picture)", "Fill screen (stretch)", "Zoom (crop black bars)"};

    private PictureSize() {}

    static int get(Context c, String key) {
        // App-wide (ids name their provider); sizes picked before that were kept with the provider.
        return Prefs.app(c).getInt("pic_" + key, Providers.prefs(c, Providers.owner(key)).getInt("pic_" + key, FIT));
    }

    /** Next mode for this key (a channel id, or "vod"); also becomes the default for new channels. */
    static int cycle(Context c, String key) {
        int m = (get(c, key) + 1) % 3;
        Prefs.app(c).edit().putInt("pic_" + key, m).apply();
        return m;
    }

    static String name(int m) {
        return NAMES[Math.max(0, Math.min(2, m))];
    }

    static int resizeMode(int m) {
        switch (m) {
            case FILL:
                return AspectRatioFrameLayout.RESIZE_MODE_FILL;
            case ZOOM:
                return AspectRatioFrameLayout.RESIZE_MODE_ZOOM;
            default:
                return AspectRatioFrameLayout.RESIZE_MODE_FIT;
        }
    }
}

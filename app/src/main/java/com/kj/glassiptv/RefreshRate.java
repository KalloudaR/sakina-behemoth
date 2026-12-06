package com.kj.glassiptv;

import android.app.Activity;
import android.content.Context;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;

import androidx.annotation.OptIn;
import androidx.media3.common.Format;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.video.VideoFrameMetadataListener;

import java.util.Arrays;

/**
 * Sets the TV to a refresh rate the picture divides into evenly (25 pictures a second on 50 Hz): on 60 Hz
 * some pictures stay longer than others and movement judders. IPTV streams rarely say their rate, so it is
 * measured from the pictures themselves. The resolution is never changed. Off unless turned on: every
 * switch blacks the TV out for a moment, and Sakina and the Fire TV menus always go back to 60 Hz.
 * A channel must play for STAY first, so flipping through channels never blacks the TV out.
 */
@OptIn(markerClass = UnstableApi.class)
final class RefreshRate implements VideoFrameMetadataListener {
    private static final String ON = "smooth_motion", LAST = "match_rate_last";
    private static final int WINDOW = 30;
    /** How long a picture must play before the TV is switched for it. */
    private static final long STAY = 10_000L;

    private final Activity a;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final long[] deltas = new long[WINDOW];
    private int n;
    private long lastPts = Long.MIN_VALUE;
    private float candidate, decided;
    /** When this picture began (a new channel, or the stream jumping). */
    private long since, lastAt;

    private RefreshRate(Activity a) {
        this.a = a;
    }

    static boolean on(Context c) {
        return Prefs.app(c).getBoolean(ON, false);
    }

    static void set(Activity a, boolean on) {
        Prefs.app(a).edit().putBoolean(ON, on).apply();
        if (on) start(a);
        else want(a, 0);
    }

    static void attach(Activity a, ExoPlayer p) {
        if (on(a)) p.setVideoFrameMetadataListener(new RefreshRate(a));
    }

    /** A new screen begins with the rate used last, so moving around the app doesn't make the TV switch each time. */
    static void start(Activity a) {
        float last = on(a) ? Prefs.app(a).getFloat(LAST, 0) : 0;
        if (last > 0) apply(a, last);
    }

    static float now(Activity a) {
        return a.getWindowManager().getDefaultDisplay().getRefreshRate();
    }

    // Called on the playback thread for every picture.
    @Override
    public void onVideoFrameAboutToBeRendered(long pts, long releaseNs, Format f, MediaFormat mf) {
        long d = pts - lastPts, now = SystemClock.elapsedRealtime();
        boolean first = lastPts == Long.MIN_VALUE, paused = now - lastAt > 1000;
        lastPts = pts;
        lastAt = now;
        if (first) {
            since = now;
            return;
        }
        // A jump in the timestamps, or a second without pictures (another channel): begin again.
        if (d <= 5_000 || d > 200_000 || paused) {
            n = 0;
            candidate = 0;
            since = now;
            return;
        }
        deltas[n++] = d;
        if (n < WINDOW) return;
        n = 0;
        float fps = f.frameRate > 10 && f.frameRate < 121 ? f.frameRate : measure();
        float r = standard(fps);
        if (r == 0) return;
        if (r != candidate) {  // two windows in a row must agree
            candidate = r;
            return;
        }
        if (r == decided) return;
        if (now - since < STAY) return;  // not yet: maybe they're only passing through
        decided = r;
        h.post(() -> {
            if (a.isFinishing() || !on(a)) return;
            Prefs.app(a).edit().putFloat(LAST, r).apply();
            apply(a, r);
        });
    }

    private float measure() {
        long[] s = deltas.clone();
        Arrays.sort(s);
        long mid = s[WINDOW / 2], sum = 0;
        int k = 0;
        for (long d : s) if (Math.abs(d - mid) <= mid / 10) {  // skipped pictures leave double gaps: not counted
            sum += d;
            k++;
        }
        return k < WINDOW / 2 ? 0 : 1_000_000f * k / sum;
    }

    /** The broadcast rate this is (within measuring error), 0 if none. */
    private static float standard(float fps) {
        for (float r : new float[]{23.976f, 25f, 29.97f, 50f, 59.94f}) if (Math.abs(fps - r) < r * 0.012f) return r;
        return 0;
    }

    private static void apply(Activity a, float fps) {
        Display d = a.getWindowManager().getDefaultDisplay();
        Display.Mode cur = d.getMode(), best = null;
        double bestErr = 1;
        for (Display.Mode m : d.getSupportedModes()) {
            if (m.getPhysicalWidth() != cur.getPhysicalWidth() || m.getPhysicalHeight() != cur.getPhysicalHeight()) continue;
            double err = error(m.getRefreshRate(), fps);
            if (err > 0.004) continue;
            // Of the rates that fit, the one in use; otherwise the fastest, so menus stay smooth.
            boolean better = best == null
                    || best.getModeId() != cur.getModeId()
                    && (m.getModeId() == cur.getModeId()
                    || m.getRefreshRate() > best.getRefreshRate() + 1
                    || Math.abs(m.getRefreshRate() - best.getRefreshRate()) <= 1 && err < bestErr);
            if (better) {
                best = m;
                bestErr = err;
            }
        }
        if (best == null) return;  // this TV has no rate that fits: leave it alone
        want(a, best.getModeId());
        Log.w("GlassIPTV", "picture " + fps + " fps, TV " + cur.getRefreshRate() + " -> " + best.getRefreshRate() + " Hz");
    }

    /** How far a refresh rate is from a whole multiple of the picture rate. */
    private static double error(float hz, float fps) {
        double x = hz / fps;
        long k = Math.round(x);
        return k < 1 ? 1 : Math.abs(x - k) / k;
    }

    private static void want(Activity a, int modeId) {
        WindowManager.LayoutParams lp = a.getWindow().getAttributes();
        if (lp.preferredDisplayModeId == modeId) return;
        lp.preferredDisplayModeId = modeId;
        a.getWindow().setAttributes(lp);
    }
}

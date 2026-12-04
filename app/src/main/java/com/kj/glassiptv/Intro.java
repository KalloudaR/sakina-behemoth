package com.kj.glassiptv;

import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.VideoView;

/**
 * The fire intro (res/raw/behemoth_intro.mp4, drawn from the Behemoth emblem by a script) shown when Behemoth starts.
 * Live TV waits until it ends; any button skips it, and ☰ → "Intro at start" turns it off.
 */
final class Intro {
    private static final String ON = "intro";

    static boolean on(Context c) {
        return Prefs.app(c).getBoolean(ON, true);
    }

    static void set(Context c, boolean on) {
        Prefs.app(c).edit().putBoolean(ON, on).apply();
    }

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable done;
    private final VideoView v;
    private boolean over;

    Intro(Activity a, Runnable done) {
        this.done = done;
        v = new VideoView(a);
        v.setZOrderMediaOverlay(true);  // above the live picture's own surface
        a.addContentView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        v.setOnCompletionListener(mp -> end());
        v.setOnErrorListener((mp, what, extra) -> {
            end();
            return true;
        });
        v.setVideoURI(Uri.parse("android.resource://" + a.getPackageName() + "/" + R.raw.behemoth_intro));
        v.start();
        h.postDelayed(this::end, 8000);  // never keep anyone from TV if the video stalls
    }

    /** Ends the intro and lets live TV start. */
    void end() {
        if (close()) done.run();
    }

    /** Removes the intro without starting anything (the screen is going away). */
    void cancel() {
        close();
    }

    private boolean close() {
        if (over) return false;
        over = true;
        h.removeCallbacksAndMessages(null);
        v.stopPlayback();
        ViewGroup p = (ViewGroup) v.getParent();
        if (p != null) p.removeView(v);
        return true;
    }
}

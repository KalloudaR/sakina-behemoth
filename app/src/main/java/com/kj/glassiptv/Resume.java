package com.kj.glassiptv;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** Resume positions for movies/episodes and the "Continue watching" lists. */
final class Resume {
    private Resume() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("resume", Context.MODE_PRIVATE);
    }

    static long position(Context c, String key) {
        return sp(c).getLong("p_" + key, 0);
    }

    /** Saves a position; near the end it counts as watched and the position is cleared. */
    static void save(Context c, String key, long pos, long dur) {
        SharedPreferences.Editor e = sp(c).edit();
        if (dur > 0 && (pos > dur * 0.94 || dur - pos < 90_000)) {
            e.remove("p_" + key).putBoolean("w_" + key, true);
        } else if (pos > 30_000) {
            e.putLong("p_" + key, pos);
            if (dur > 0) e.putLong("d_" + key, dur);
        }
        e.apply();
    }

    /** 0..1000 for a progress bar, 0 when not started or already finished. */
    static int progress(Context c, String key) {
        long p = position(c, key), d = sp(c).getLong("d_" + key, 0);
        return p <= 0 || d <= 0 ? 0 : (int) Math.max(1, Math.min(1000, p * 1000 / d));
    }

    static boolean watched(Context c, String key) {
        return sp(c).getBoolean("w_" + key, false);
    }

    /** Most recent first; kind is "m" (movies) or "s" (series), ids are provider ids. */
    static List<String> recent(Context c, String kind) {
        ArrayList<String> l = new ArrayList<>();
        for (String s : sp(c).getString("cw_" + kind, "").split("\n")) if (!s.isEmpty()) l.add(s);
        return l;
    }

    static void touch(Context c, String kind, String id) {
        List<String> l = recent(c, kind);
        l.remove(id);
        l.add(0, id);
        while (l.size() > 40) l.remove(l.size() - 1);
        sp(c).edit().putString("cw_" + kind, String.join("\n", l)).apply();
    }

    static void drop(Context c, String kind, String id) {
        List<String> l = recent(c, kind);
        if (l.remove(id)) sp(c).edit().putString("cw_" + kind, String.join("\n", l)).apply();
    }

    /** Takes a title out of "Continue watching" and forgets where it was left. */
    static void forget(Context c, Vod.Item it) {
        drop(c, it.series ? "s" : "m", it.id);
        if (it.series) sp(c).edit().remove("le_" + it.id).apply();
        else sp(c).edit().remove("p_" + it.key()).remove("d_" + it.key()).apply();
    }

    /** Series: which episode to offer next. */
    static void lastEpisode(Context c, String seriesId, String episodeId) {
        sp(c).edit().putString("le_" + seriesId, episodeId).apply();
    }

    static String lastEpisode(Context c, String seriesId) {
        return sp(c).getString("le_" + seriesId, "");
    }

    static String clock(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60);
    }
}

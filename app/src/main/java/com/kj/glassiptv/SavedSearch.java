package com.kj.glassiptv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Searches the user kept with "★ Save" on the keyboard. Now and then Behemoth looks for new matches in
 * Movies, Series and the TV guide, and tells the user about the ones it has not told before.
 */
final class SavedSearch {
    private static final String KEY = "saved_searches", TAG = "SavedSearch";
    /** A programme in the guide is news from this long before it starts. */
    static final long LIVE_SOON = 30 * 60_000L;
    /** How far ahead the channel search and the list of a saved search look in the guide. */
    static final long LIVE_AHEAD = 24 * 3_600_000L;
    private static final int MAX_NEWS = 12;
    /** After telling about a show in the guide, others for the same search wait this long (a show on every half hour). */
    private static final long LIVE_QUIET = 6 * 3_600_000L;

    private SavedSearch() {}

    /** Something that matches: a movie, a series, or a programme on a channel. */
    static final class Hit {
        final String query, key;
        final Vod.Item item;
        final Channel ch;
        final Programme p;

        Hit(String query, Vod.Item item) {
            this.query = query;
            this.key = item.key();
            this.item = item;
            this.ch = null;
            this.p = null;
        }

        Hit(String query, Channel ch, Programme p) {
            this.query = query;
            this.key = "L" + ch.id + "@" + p.start;
            this.item = null;
            this.ch = ch;
            this.p = p;
        }

        String label(Context c) {
            if (item != null) return (item.series ? "📺  Series:  " : "🎬  Movie:  ") + item.name;
            long now = System.currentTimeMillis();
            String when = p.start <= now ? "On now" : Fmt.day(p.start) + " " + Fmt.hm(c, p.start);
            return "📡  " + when + ":  " + p.title + "   ·   " + ch.name;
        }
    }

    interface News {
        void news(List<Hit> hits);
    }

    private static final class S {
        String q;
        final HashSet<String> seen = new HashSet<>();
        boolean baseMovies, baseSeries;
        long liveTold;
    }

    // ------------------------------------------------------------------ kept searches

    private static SharedPreferences sp(Context c) {
        return Prefs.app(c);
    }

    private static List<S> load(Context c) {
        ArrayList<S> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(c).getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                S s = new S();
                s.q = o.getString("q");
                s.baseMovies = o.optBoolean("bm");
                s.baseSeries = o.optBoolean("bs");
                s.liveTold = o.optLong("lt");
                JSONArray seen = o.optJSONArray("seen");
                for (int j = 0; seen != null && j < seen.length(); j++) s.seen.add(seen.getString(j));
                l.add(s);
            }
        } catch (Exception ignored) {
            // nothing kept
        }
        return l;
    }

    private static void write(Context c, List<S> l) {
        JSONArray a = new JSONArray();
        try {
            for (S s : l) {
                JSONObject o = new JSONObject();
                o.put("q", s.q);
                o.put("bm", s.baseMovies);
                o.put("bs", s.baseSeries);
                o.put("lt", s.liveTold);
                o.put("seen", new JSONArray(s.seen));
                a.put(o);
            }
        } catch (Exception ignored) {
            return;
        }
        sp(c).edit().putString(KEY, a.toString()).apply();
    }

    /** Puts what a check learnt into the kept list, which may have changed meanwhile. */
    private static void merge(Context c, List<S> checked) {
        List<S> now = load(c);
        for (S s : now) {
            for (S x : checked) {
                if (!same(s.q, x.q)) continue;
                s.seen.addAll(x.seen);
                s.baseMovies |= x.baseMovies;
                s.baseSeries |= x.baseSeries;
                s.liveTold = Math.max(s.liveTold, x.liveTold);
            }
        }
        write(c, now);
    }

    private static boolean same(String a, String b) {
        return Vod.fold(a).equals(Vod.fold(b));
    }

    static List<String> queries(Context c) {
        ArrayList<String> l = new ArrayList<>();
        for (S s : load(c)) l.add(s.q);
        return l;
    }

    static boolean has(Context c, String q) {
        for (S s : load(c)) if (same(s.q, q)) return true;
        return false;
    }

    /** Keeps {@code q}. What already matches is not news. */
    static void save(Context c, String q) {
        q = q.trim().replaceAll("\\s+", " ");
        if (Vod.fold(q).replace(" ", "").length() < 2) {
            toast(c, "Type what to look for first, then ★ Save");
            return;
        }
        if (has(c, q)) {
            toast(c, "“" + q + "” is already saved   ·   ☰ › Saved searches");
            return;
        }
        List<S> l = load(c);
        S s = new S();
        s.q = q;
        long now = System.currentTimeMillis();
        for (Hit h : live(Repo.get(c), q, now, now + LIVE_SOON, Integer.MAX_VALUE)) s.seen.add(h.key);
        l.add(s);
        write(c, l);
        toast(c, "★  Saved “" + q + "”. Behemoth will tell you when new movies, series or shows match it.");
    }

    static void remove(Context c, String q) {
        List<S> l = load(c);
        for (int i = l.size() - 1; i >= 0; i--) if (same(l.get(i).q, q)) l.remove(i);
        write(c, l);
    }

    // ------------------------------------------------------------------ matching

    private static String[] words(String q) {
        String f = Vod.fold(q);
        return f.isEmpty() ? new String[0] : f.split(" ");
    }

    private static boolean matches(String folded, String[] words) {
        if (words.length == 0) return false;
        for (String w : words) if (!folded.contains(w)) return false;
        return true;
    }

    /** Programmes in the guide matching {@code q} that are on between {@code from} and {@code to}, soonest first. */
    static List<Hit> live(Repo repo, String q, long from, long to, int max) {
        String[] w = words(q);
        ArrayList<Hit> l = new ArrayList<>();
        if (w.length == 0) return l;
        for (Channel c : repo.channels) {
            Programme[] a = repo.epg.get(c);
            if (a == null) continue;
            for (int j = Math.max(0, Epg.indexAt(a, from)); j < a.length && a[j].start < to; j++) {
                Programme p = a[j];
                if (p.stop > from && matches(p.folded(), w)) l.add(new Hit(q, c, p));
            }
        }
        Collections.sort(l, (x, y) -> Long.compare(x.p.start, y.p.start));
        return l.size() > max ? new ArrayList<>(l.subList(0, max)) : l;
    }

    /** The channel list's search: channels whose name matches, then the ones showing a matching programme soon. */
    static final class ChannelResult {
        final ArrayList<Channel> channels = new ArrayList<>();
        /** For a channel found by its programme: that programme. */
        final HashMap<String, Programme> why = new HashMap<>();
    }

    static ChannelResult channels(Repo repo, List<Channel> all, String q) {
        ChannelResult r = new ChannelResult();
        String[] w = words(q);
        if (w.length == 0) return r;
        long now = System.currentTimeMillis();
        HashSet<String> have = new HashSet<>();
        for (Channel c : all) {
            if (matches(Vod.fold(c.name), w) && have.add(c.id)) r.channels.add(c);
        }
        ArrayList<Hit> shows = new ArrayList<>();
        for (Channel c : all) {
            if (have.contains(c.id)) continue;
            Programme[] a = repo.epg.get(c);
            if (a == null) continue;
            for (int j = Math.max(0, Epg.indexAt(a, now)); j < a.length && a[j].start < now + LIVE_AHEAD; j++) {
                Programme p = a[j];
                if (p.stop > now && matches(p.folded(), w)) {
                    shows.add(new Hit(q, c, p));
                    break;
                }
            }
        }
        Collections.sort(shows, (x, y) -> Long.compare(x.p.start, y.p.start));
        for (Hit h : shows) {
            r.channels.add(h.ch);
            r.why.put(h.ch.id, h.p);
        }
        return r;
    }

    // ------------------------------------------------------------------ looking for news

    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static final ExecutorService bg = Executors.newSingleThreadExecutor(r -> new Thread(r, "saved-search"));
    private static boolean checking;

    /** Looks for matches not seen before, and hands them to {@code cb} (on the main thread) if there are any. */
    static void check(Context ctx, News cb) {
        Context c = ctx.getApplicationContext();
        List<S> list = load(c);
        if (list.isEmpty() || checking) return;
        checking = true;
        android.util.Log.i(TAG, "checking " + list.size() + " saved searches");
        Repo repo = Repo.get(c);
        boolean vod = Vod.supported(c);
        bg.execute(() -> {
            ArrayList<Hit> news = new ArrayList<>();
            long now = System.currentTimeMillis();
            for (S s : list) {
                boolean quiet = now - s.liveTold < LIVE_QUIET;
                int before = news.size();
                for (Hit h : live(repo, s.q, now, now + LIVE_SOON, 200)) if (s.seen.add(h.key) && !quiet) news.add(h);
                if (news.size() > before) s.liveTold = now;
                // Programmes long gone need not be remembered.
                s.seen.removeIf(k -> {
                    if (!k.startsWith("L")) return false;
                    int at = k.lastIndexOf('@');
                    try {
                        return Long.parseLong(k.substring(at + 1)) < now - 2 * 86_400_000L;
                    } catch (Exception e) {
                        return true;
                    }
                });
            }
            android.util.Log.i(TAG, "guide: " + news.size() + " new");
            ui.post(() -> {
                if (!vod) {
                    done(c, list, news, cb);
                    return;
                }
                Vod.library(c, false, (movies, e1) -> bg.execute(() -> {
                    vod(list, movies, false, news);
                    android.util.Log.i(TAG, "movies " + (movies == null ? "not loaded" : movies.all.size()) + ": " + news.size() + " new so far");
                    ui.post(() -> Vod.library(c, true, (series, e2) -> bg.execute(() -> {
                        vod(list, series, true, news);
                        android.util.Log.i(TAG, "series " + (series == null ? "not loaded" : series.all.size()) + ": " + news.size() + " new in all");
                        ui.post(() -> done(c, list, news, cb));
                    })));
                }));
            });
        });
    }

    private static void vod(List<S> list, Vod.Library lib, boolean series, List<Hit> news) {
        if (lib == null || lib.all.isEmpty()) return;
        for (S s : list) {
            boolean base = series ? s.baseSeries : s.baseMovies;
            for (Vod.Item it : Vod.search(lib, s.q)) {
                // The first time a list is seen, what it has is the starting point, not news.
                if (s.seen.add(it.key()) && base) news.add(new Hit(s.q, it));
            }
            if (series) s.baseSeries = true;
            else s.baseMovies = true;
        }
    }

    private static void done(Context c, List<S> list, List<Hit> news, News cb) {
        checking = false;
        merge(c, list);
        if (news.isEmpty()) return;
        // A few of each search, so one broad search does not crowd out the others.
        LinkedHashMap<String, List<Hit>> by = new LinkedHashMap<>();
        for (Hit h : news) {
            List<Hit> l = by.get(h.query);
            if (l == null) by.put(h.query, l = new ArrayList<>());
            l.add(h);
        }
        ArrayList<Hit> out = new ArrayList<>();
        int each = Math.max(3, MAX_NEWS / by.size());
        for (Map.Entry<String, List<Hit>> e : by.entrySet()) {
            List<Hit> l = e.getValue();
            out.addAll(l.size() > each ? l.subList(0, each) : l);
        }
        cb.news(out);
    }

    /** Everything that matches {@code q} now: shows in the next day, series, movies. */
    static void all(Context ctx, String q, News cb) {
        Context c = ctx.getApplicationContext();
        ArrayList<Hit> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        out.addAll(live(Repo.get(c), q, now, now + LIVE_AHEAD, 40));
        if (!Vod.supported(c)) {
            cb.news(out);
            return;
        }
        Vod.library(c, true, (series, e1) -> Vod.library(c, false, (movies, e2) -> {
            if (series != null) for (Vod.Item it : first(Vod.search(series, q), 60)) out.add(new Hit(q, it));
            if (movies != null) for (Vod.Item it : first(Vod.search(movies, q), 60)) out.add(new Hit(q, it));
            cb.news(out);
        }));
    }

    private static <T> List<T> first(List<T> l, int n) {
        return l.size() > n ? l.subList(0, n) : l;
    }

    private static Toast shown;

    private static void toast(Context c, String s) {
        if (shown != null) shown.cancel();
        shown = Toast.makeText(c.getApplicationContext(), s, Toast.LENGTH_LONG);
        shown.show();
    }
}

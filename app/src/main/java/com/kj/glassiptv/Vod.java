package com.kj.glassiptv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.PriorityQueue;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Movies and series from the Xtream Codes providers shown now, loaded on demand and kept in memory. */
final class Vod {
    static final class Item {
        final boolean series;
        /** Names its provider, see {@link Providers#owner}. */
        final String id, name, poster, cat, ext, rating;
        final long added;

        Item(boolean series, String id, String name, String poster, String cat, String ext, String rating, long added) {
            this.series = series;
            this.id = id;
            this.name = name == null ? "" : name.trim();
            this.poster = poster == null ? "" : poster.trim();
            this.cat = cat;
            this.ext = ext == null || ext.isEmpty() ? "mp4" : ext;
            this.rating = rating == null || "null".equals(rating) || "0".equals(rating) ? "" : rating;
            this.added = added;
        }

        String key() {
            return (series ? "s" : "m") + id;
        }

        private String folded, sortName;
        private int year = -1;

        /** The name as search compares it, see {@link #fold}. */
        String folded() {
            if (folded == null) folded = fold(name);
            return folded;
        }

        /** The name for A–Z: without a leading tag such as "EN - " or "|AR|". */
        String sortName() {
            if (sortName == null) {
                String n = name;
                for (int i = 0; i < 2; i++) {
                    java.util.regex.Matcher m = TAG.matcher(n);
                    if (!m.find() || m.end() >= n.length()) break;
                    n = n.substring(m.end());
                }
                sortName = fold(n);
            }
            return sortName;
        }

        private double rate = -2;

        /** The rating as a number, or -1 without one. */
        double rate() {
            if (rate == -2) {
                try {
                    rate = rating.isEmpty() ? -1 : Double.parseDouble(rating.replace(',', '.'));
                } catch (NumberFormatException e) {
                    rate = -1;
                }
            }
            return rate;
        }

        /** The year in the name, such as "(2019)", or 0. */
        int year() {
            if (year < 0) {
                year = 0;
                java.util.regex.Matcher m = YEAR.matcher(name);
                while (m.find()) year = Integer.parseInt(m.group(1));
            }
            return year;
        }
    }

    private static final java.util.regex.Pattern TAG = java.util.regex.Pattern.compile(
            "^\\s*(?:[\\[(|]\\s*[^\\])|]{1,12}?\\s*[\\])|]\\s*[-:|]?|[A-Z0-9+]{2,4}\\s*[-:|](?=\\s))\\s*");
    private static final java.util.regex.Pattern YEAR = java.util.regex.Pattern.compile("(?<![0-9])((?:19|20)[0-9]{2})(?![0-9])");

    /**
     * Lower case without accents or Arabic vowel marks, with the Arabic letters that are often written
     * either way made one (أ إ آ ٱ → ا, ى → ي, ة → ه, ؤ → و, ئ → ي), Arabic digits as 0–9 and punctuation as spaces.
     */
    static String fold(String s) {
        String d = java.text.Normalizer.normalize(s.toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFD);
        StringBuilder b = new StringBuilder(d.length());
        boolean space = true;
        for (int i = 0; i < d.length(); i++) {
            char c = d.charAt(i);
            int t = Character.getType(c);
            if (t == Character.NON_SPACING_MARK || t == Character.ENCLOSING_MARK || c == 'ـ') continue;  // tatweel
            if (c == 'ٱ') c = 'ا';                                        // alef wasla → alef
            else if (c == 'ى') c = 'ي';                                   // alef maqsura → yeh
            else if (c == 'ة') c = 'ه';                                   // teh marbuta → heh
            else if (c >= '٠' && c <= '٩') c = (char) ('0' + c - '٠');  // Arabic digits
            else if (c >= '۰' && c <= '۹') c = (char) ('0' + c - '۰');
            if (Character.isLetterOrDigit(c)) {
                b.append(c);
                space = false;
            } else if (!space) {
                b.append(' ');
                space = true;
            }
        }
        int e = b.length();
        if (e > 0 && b.charAt(e - 1) == ' ') b.setLength(e - 1);
        return b.toString();
    }

    static final class Episode {
        String id, title, ext, plot, image;
        int season, num;
        long durationSec;
    }

    static final class Info {
        String plot = "", cast = "", director = "", genre = "", year = "", duration = "", rating = "", backdrop = "", cover = "";
        final TreeMap<Integer, List<Episode>> seasons = new TreeMap<>();
    }

    static final class Library {
        final ArrayList<Item> all = new ArrayList<>();
        final LinkedHashMap<String, List<Item>> cats = new LinkedHashMap<>();
        final HashMap<String, Item> byId = new HashMap<>();
        /** Why part of it is missing (one of the providers did not answer), or null. */
        String problem;
    }

    interface Done<T> {
        void done(T result, String error);
    }

    private static final ExecutorService bg = Executors.newFixedThreadPool(2, r -> new Thread(() -> {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LESS_FAVORABLE);
        r.run();
    }, "vod-loader"));
    private static final Handler main = new Handler(Looper.getMainLooper());
    /** Loaded libraries per provider and kind ("p2m", "p1s"…), each with the login it was loaded with. */
    private static final HashMap<String, Library> cache = new HashMap<>();
    private static final HashMap<String, String> cacheSig = new HashMap<>();
    private static final HashMap<Boolean, Library> merged = new HashMap<>();
    private static final HashMap<Boolean, List<Library>> mergedFrom = new HashMap<>();
    private static int gen;
    /** A kept list older than this is shown, and fetched again meanwhile. */
    private static final long REFRESH_MS = 3 * 3_600_000L;
    private static volatile long reloadedAt;
    private static final java.util.HashSet<String> refreshing = new java.util.HashSet<>();
    /** Told when a newer list has arrived in the background. */
    private static Runnable refreshed;

    static void onRefreshed(Runnable r) {
        refreshed = r;
    }

    static void offRefreshed(Runnable r) {
        if (refreshed == r) refreshed = null;
    }

    private Vod() {}

    static boolean supported(Context c) {
        return !sources(c).isEmpty();
    }

    /** Does this one provider have movies, series and recordings (an Xtream login)? */
    static boolean supported(Context c, String provider) {
        SharedPreferences sp = Providers.prefs(c, provider);
        return "xtream".equals(sp.getString(Prefs.TYPE, "xtream")) && !sp.getString(Prefs.SERVER, "").isEmpty();
    }

    private static List<String> sources(Context c) {
        ArrayList<String> l = new ArrayList<>();
        for (String id : Providers.activeIds(c)) if (supported(c, id)) l.add(id);
        return l;
    }

    private static String[] creds(Context c, String provider) {
        SharedPreferences sp = Providers.prefs(c, provider);
        return new String[]{PlaylistLoader.xtBase(sp.getString(Prefs.SERVER, "")), sp.getString(Prefs.USER, ""), sp.getString(Prefs.PASS, "")};
    }

    private static String api(String[] cr) {
        return cr[0] + "/player_api.php?username=" + PlaylistLoader.enc(cr[1]) + "&password=" + PlaylistLoader.enc(cr[2]);
    }

    static String movieUrl(Context c, Item it) {
        String[] cr = creds(c, Providers.owner(it.id));
        return cr[0] + "/movie/" + PlaylistLoader.encPath(cr[1]) + "/" + PlaylistLoader.encPath(cr[2]) + "/" + Providers.raw(it.id) + "." + it.ext;
    }

    static String episodeUrl(Context c, Episode e) {
        String[] cr = creds(c, Providers.owner(e.id));
        return cr[0] + "/series/" + PlaylistLoader.encPath(cr[1]) + "/" + PlaylistLoader.encPath(cr[2]) + "/" + Providers.raw(e.id) + "." + e.ext;
    }

    /**
     * Xtream catch-up link for a past programme. The start time is written in the provider's own
     * time zone (server_info.timezone), which is how the panel looks up its recording.
     */
    static String catchupUrl(Context c, Channel ch, Programme p) {
        return catchupUrls(c, ch, p)[0];
    }

    /** Both link styles Xtream panels use for recordings; the player tries them in order. */
    static String[] catchupUrls(Context c, Channel ch, Programme p) {
        String[] cr = creds(c, ch.prov);
        String tz = Providers.prefs(c, ch.prov).getString(Prefs.SERVER_TZ, "");
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US);
        f.setTimeZone(tz.isEmpty() ? java.util.TimeZone.getDefault() : java.util.TimeZone.getTimeZone(tz));
        long minutes = Math.max(1, (p.stop - p.start + 59_999) / 60_000) + 2;
        String start = f.format(new java.util.Date(p.start));
        String path = cr[0] + "/timeshift/" + PlaylistLoader.encPath(cr[1]) + "/" + PlaylistLoader.encPath(cr[2]) + "/"
                + minutes + "/" + start + "/" + ch.streamId + ".ts";
        String php = cr[0] + "/streaming/timeshift.php?username=" + PlaylistLoader.enc(cr[1]) + "&password=" + PlaylistLoader.enc(cr[2])
                + "&stream=" + ch.streamId + "&start=" + start + "&duration=" + minutes;
        return new String[]{path, php};
    }

    /** Loads (or returns the cached) movie or series library; in the combined view, every provider's in one. */
    static void library(Context ctx, boolean isSeries, Done<Library> cb) {
        List<Done<Library>> same = waiting.get(isSeries);
        if (same != null) {  // already on its way
            same.add(cb);
            return;
        }
        final List<Done<Library>> list = new ArrayList<>();
        list.add(cb);
        waiting.put(isSeries, list);
        fetch(ctx, isSeries, (l, err) -> {
            if (waiting.get(isSeries) == list) waiting.remove(isSeries);
            for (Done<Library> d : new ArrayList<>(list)) d.done(l, err);
        });
    }

    private static final HashMap<Boolean, List<Done<Library>>> waiting = new HashMap<>();

    /** Reads the kept lists into memory, so Movies and Series open at once. Downloads nothing that isn't kept. */
    static void warm(Context ctx) {
        for (boolean series : new boolean[]{false, true}) {
            boolean kept = true;
            List<String> ids = sources(ctx);
            for (String id : ids) kept &= VodStore.age(ctx, id + (series ? "s" : "m")) != Long.MAX_VALUE;
            if (kept && !ids.isEmpty()) library(ctx, series, (l, err) -> { });
        }
    }

    private static void fetch(Context ctx, boolean isSeries, Done<Library> cb) {
        Context c = ctx.getApplicationContext();
        List<String> ids = sources(c);
        if (ids.isEmpty()) {
            cb.done(null, "Movies and series need an Xtream Codes login");
            return;
        }
        final int my = gen;
        final Library[] got = new Library[ids.size()];
        final String[] errs = new String[ids.size()];
        final int[] left = {0};
        for (int i = 0; i < got.length; i++) {
            String[] cr = creds(c, ids.get(i));
            String key = ids.get(i) + (isSeries ? "s" : "m");
            if ((cr[0] + "|" + cr[1] + "|" + cr[2]).equals(cacheSig.get(key))) got[i] = cache.get(key);
            if (got[i] == null) left[0]++;
        }
        if (left[0] == 0) {
            finish(c, isSeries, ids, got, errs, cb);
            return;
        }
        for (int i = 0; i < got.length; i++) {
            if (got[i] != null) continue;
            final int n = i;
            final String id = ids.get(i);
            final String[] cr = creds(c, id);
            bg.execute(() -> {
                Library lib = null;
                String err = null;
                try {
                    Http.threadAgent.set(Providers.agent(c, id));
                    String key = id + (isSeries ? "s" : "m"), sig = cr[0] + "|" + cr[1] + "|" + cr[2];
                    lib = VodStore.load(c, key, sig, id, isSeries);
                    if (lib == null) {
                        lib = load(cr, id, isSeries);
                        keep(c, key, sig, lib);
                    } else {
                        long age = VodStore.age(c, key);
                        if (age > REFRESH_MS || System.currentTimeMillis() - age < reloadedAt) main.post(() -> refresh(c, id, isSeries, cr, my));
                    }
                } catch (Throwable t) {
                    err = t instanceof OutOfMemoryError ? "the library is too large for this device's memory"
                            : t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                }
                final Library fl = lib;
                final String fe = err;
                main.post(() -> {
                    got[n] = fl;
                    errs[n] = fe;
                    if (fl != null && my == gen) {
                        cache.put(id + (isSeries ? "s" : "m"), fl);
                        cacheSig.put(id + (isSeries ? "s" : "m"), cr[0] + "|" + cr[1] + "|" + cr[2]);
                    }
                    if (--left[0] == 0) finish(c, isSeries, ids, got, errs, cb);
                });
            });
        }
    }

    private static void keep(Context c, String key, String sig, Library lib) {
        if (!lib.all.isEmpty()) bg.execute(() -> VodStore.save(c, key, sig, lib));
    }

    /** Fetches a list again while the kept one is in use. */
    private static void refresh(Context c, String id, boolean isSeries, String[] cr, int my) {
        String key = id + (isSeries ? "s" : "m"), sig = cr[0] + "|" + cr[1] + "|" + cr[2];
        if (!refreshing.add(key)) return;
        bg.execute(() -> {
            Library lib = null;
            try {
                Http.threadAgent.set(Providers.agent(c, id));
                lib = load(cr, id, isSeries);
                keep(c, key, sig, lib);
            } catch (Throwable ignored) {
                // the kept one stays
            }
            final Library fl = lib;
            main.post(() -> {
                refreshing.remove(key);
                if (fl == null || fl.all.isEmpty() || my != gen) return;
                cache.put(key, fl);
                cacheSig.put(key, sig);
                if (refreshed != null) refreshed.run();
            });
        });
    }

    private static void finish(Context c, boolean isSeries, List<String> ids, Library[] got, String[] errs, Done<Library> cb) {
        if (got.length == 1) {
            cb.done(got[0], errs[0]);
            return;
        }
        ArrayList<Library> ok = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        String problem = null;
        for (int i = 0; i < got.length; i++) {
            String name = Providers.name(c, ids.get(i));
            if (got[i] != null) {
                ok.add(got[i]);
                names.add(name);
            } else problem = (problem == null ? "" : problem + "\n") + name + ": " + errs[i];
        }
        if (ok.isEmpty()) {
            cb.done(null, problem);
            return;
        }
        if (ok.equals(mergedFrom.get(isSeries)) && merged.get(isSeries) != null) {
            Library have = merged.get(isSeries);
            have.problem = problem;
            cb.done(have, null);
            return;
        }
        final String prob = problem;
        final int my = gen;
        bg.execute(() -> {
            Library m = null;
            String err = null;
            try {
                m = merge(ok, names);
                m.problem = prob;
            } catch (OutOfMemoryError e) {
                err = "the libraries together are too large for this device's memory";
            }
            final Library fm = m;
            final String fe = err;
            main.post(() -> {
                if (fm != null && my == gen) {
                    merged.put(isSeries, fm);
                    mergedFrom.put(isSeries, ok);
                }
                cb.done(fm, fe);
            });
        });
    }

    private static Library merge(List<Library> libs, List<String> names) {
        Library out = new Library();
        int n = 0;
        for (Library l : libs) n += l.all.size();
        out.all.ensureCapacity(n);
        // First one entry per provider, then the categories; one that both have (same name) becomes one.
        for (int i = 0; i < libs.size(); i++) out.cats.put("◆ " + names.get(i), libs.get(i).all);
        for (Library l : libs) {
            out.all.addAll(l.all);
            out.byId.putAll(l.byId);
            for (java.util.Map.Entry<String, List<Item>> e : l.cats.entrySet()) {
                List<Item> have = out.cats.get(e.getKey());
                if (have == null) out.cats.put(e.getKey(), e.getValue());
                else {
                    ArrayList<Item> both = new ArrayList<>(have);
                    both.addAll(e.getValue());
                    out.cats.put(e.getKey(), both);
                }
            }
        }
        return out;
    }

    static void forget() {
        gen++;
        waiting.clear();
        reloadedAt = System.currentTimeMillis();
        cache.clear();
        cacheSig.clear();
        merged.clear();
        mergedFrom.clear();
    }

    private static Library load(String[] cr, String provider, boolean isSeries) throws Exception {
        String api = api(cr);
        LinkedHashMap<String, String> catNames = new LinkedHashMap<>();
        Object co = new JSONTokener(Http.text(api + "&action=" + (isSeries ? "get_series_categories" : "get_vod_categories"))).nextValue();
        if (co instanceof JSONArray) {
            JSONArray a = (JSONArray) co;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) catNames.put(o.optString("category_id"), o.optString("category_name", "Other").trim());
            }
        }
        Library lib = new Library();
        HashMap<String, String> exts = new HashMap<>();
        for (String n : catNames.values()) if (!lib.cats.containsKey(n)) lib.cats.put(n, new ArrayList<>());

        try (InputStream in = Http.open(api + "&action=" + (isSeries ? "get_series" : "get_vod_streams"));
             JsonReader jr = new JsonReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            jr.setLenient(true);
            if (jr.peek() != JsonToken.BEGIN_ARRAY) throw new IOException("The provider returned no " + (isSeries ? "series" : "movies"));
            jr.beginArray();
            while (jr.hasNext()) {
                if (jr.peek() != JsonToken.BEGIN_OBJECT) {
                    jr.skipValue();
                    continue;
                }
                String id = null, name = null, poster = null, cat = null, ext = null, rating = null, added = null;
                jr.beginObject();
                while (jr.hasNext()) {
                    String k = jr.nextName();
                    switch (k) {
                        case "stream_id":
                        case "series_id":
                            id = PlaylistLoader.str(jr);
                            break;
                        case "name":
                            name = PlaylistLoader.str(jr);
                            break;
                        case "stream_icon":
                        case "cover":
                            String p = PlaylistLoader.str(jr);
                            if (p != null && !p.isEmpty()) poster = p;
                            break;
                        case "category_id":
                            cat = PlaylistLoader.str(jr);
                            break;
                        case "container_extension":
                            ext = PlaylistLoader.str(jr);
                            break;
                        case "rating":
                            rating = PlaylistLoader.str(jr);
                            break;
                        case "added":
                        case "last_modified":
                            added = PlaylistLoader.str(jr);
                            break;
                        default:
                            jr.skipValue();
                    }
                }
                jr.endObject();
                if (id == null || id.isEmpty()) continue;
                String cn = cat == null ? null : catNames.get(cat);
                if (cn == null || cn.isEmpty()) cn = "Other";
                long add = 0;
                try {
                    add = Long.parseLong(added == null ? "0" : added.trim());
                } catch (NumberFormatException ignored) {
                    // unknown date
                }
                if (ext != null) {  // a handful of different ones: share them
                    String known = exts.get(ext);
                    if (known == null) exts.put(ext, ext);
                    else ext = known;
                }
                Item it = new Item(isSeries, Providers.scope(provider, id), name, poster, cn, ext, rating, add);
                lib.all.add(it);
                lib.byId.put(it.id, it);
                List<Item> l = lib.cats.get(cn);
                if (l == null) lib.cats.put(cn, l = new ArrayList<>());
                l.add(it);
            }
            jr.endArray();
        }
        lib.cats.values().removeIf(List::isEmpty);
        return lib;
    }

    static List<Item> recentlyAdded(Library lib, int n) {
        return recentlyAdded(lib.all, n);
    }

    static List<Item> recentlyAdded(List<Item> all, int n) {
        PriorityQueue<Item> q = new PriorityQueue<>(n + 1, (a, b) -> Long.compare(a.added, b.added));
        for (Item it : all) {
            if (q.size() < n) q.add(it);
            else if (q.peek().added < it.added) {
                q.poll();
                q.add(it);
            }
        }
        ArrayList<Item> l = new ArrayList<>(q);
        Collections.sort(l, (a, b) -> Long.compare(b.added, a.added));
        return l;
    }

    static List<Item> search(Library lib, String q) {
        // Every word typed must be in the name, in any order.
        String[] words = fold(q).split(" ");
        ArrayList<Item> l = new ArrayList<>();
        if (words.length == 0 || words[0].isEmpty()) return l;
        outer:
        for (Item it : lib.all) {
            String f = it.folded();
            for (String w : words) if (!f.contains(w)) continue outer;
            l.add(it);
        }
        return l;
    }

    /** Plot/cast etc. for a movie, or seasons and episodes for a series. */
    static void info(Context ctx, Item it, Done<Info> cb) {
        Context c = ctx.getApplicationContext();
        bg.execute(() -> {
            try {
                String provider = Providers.owner(it.id);
                Http.threadAgent.set(Providers.agent(c, provider));
                String[] cr = creds(c, provider);
                String url = api(cr) + (it.series ? "&action=get_series_info&series_id=" : "&action=get_vod_info&vod_id=") + Providers.raw(it.id);
                Object o = new JSONTokener(Http.text(url)).nextValue();
                if (o instanceof JSONObject && ((JSONObject) o).has("error_fetching")) {
                    // A reseller's panel that could not reach the server it gets its titles from.
                    throw new IOException(Providers.name(c, provider) + "'s own server failed to fetch this title – try again later");
                }
                Info info = new Info();
                if (o instanceof JSONObject) parseInfo((JSONObject) o, info, provider, it.series);
                main.post(() -> cb.done(info, null));
            } catch (Throwable t) {
                main.post(() -> cb.done(null, t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()));
            }
        });
    }

    private static String s(JSONObject o, String... keys) {
        if (o == null) return "";
        for (String k : keys) {
            Object v = o.opt(k);
            if (v == null || v == JSONObject.NULL) continue;
            if (v instanceof JSONArray) {
                JSONArray a = (JSONArray) v;
                if (a.length() > 0 && !a.optString(0).isEmpty()) return a.optString(0);
                continue;
            }
            String t = String.valueOf(v).trim();
            if (!t.isEmpty() && !"null".equals(t)) return t;
        }
        return "";
    }

    private static void parseInfo(JSONObject root, Info info, String provider, boolean isSeries) {
        JSONObject in = root.optJSONObject("info");
        info.plot = s(in, "plot", "description");
        info.cast = s(in, "cast", "actors");
        info.director = s(in, "director");
        info.genre = s(in, "genre");
        String date = s(in, "releasedate", "releaseDate", "release_date", "year");
        info.year = date.length() >= 4 ? date.substring(0, 4) : date;
        info.duration = s(in, "duration");
        info.rating = s(in, "rating", "rating_5based");
        info.backdrop = s(in, "backdrop_path");
        info.cover = s(in, "movie_image", "cover", "cover_big");
        if (!isSeries) return;

        Object eps = root.opt("episodes");
        List<JSONArray> lists = new ArrayList<>();
        if (eps instanceof JSONObject) {
            for (Iterator<String> k = ((JSONObject) eps).keys(); k.hasNext(); ) {
                JSONArray a = ((JSONObject) eps).optJSONArray(k.next());
                if (a != null) lists.add(a);
            }
        } else if (eps instanceof JSONArray) {
            JSONArray a = (JSONArray) eps;
            for (int i = 0; i < a.length(); i++) {
                JSONArray sub = a.optJSONArray(i);
                if (sub != null) lists.add(sub);
            }
        }
        for (JSONArray a : lists) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject e = a.optJSONObject(i);
                if (e == null) continue;
                Episode ep = new Episode();
                ep.id = s(e, "id");
                if (ep.id.isEmpty()) continue;
                ep.id = Providers.scope(provider, ep.id);
                ep.title = s(e, "title");
                ep.ext = s(e, "container_extension");
                if (ep.ext.isEmpty()) ep.ext = "mp4";
                ep.season = e.optInt("season", 1);
                ep.num = e.optInt("episode_num", i + 1);
                JSONObject ei = e.optJSONObject("info");
                ep.plot = s(ei, "plot");
                ep.image = s(ei, "movie_image", "cover_big");
                ep.durationSec = ei == null ? 0 : ei.optLong("duration_secs", 0);
                List<Episode> l = info.seasons.get(ep.season);
                if (l == null) info.seasons.put(ep.season, l = new ArrayList<>());
                l.add(ep);
            }
        }
        for (List<Episode> l : info.seasons.values()) Collections.sort(l, (x, y) -> Integer.compare(x.num, y.num));
    }
}

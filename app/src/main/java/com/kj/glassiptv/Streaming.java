package com.kj.glassiptv;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Where to watch": looks titles up on TMDB (with the user's own free key) and maps the streaming services
 * that carry them to the apps installed on the Fire TV. Logins stay inside each streaming app.
 */
final class Streaming {
    private static final String API = "https://api.themoviedb.org/3";
    static final String IMG = "https://image.tmdb.org/t/p/w154";

    /** One place a title can be watched. */
    static final class Offer {
        String provider;   // as TMDB names it, e.g. "Hulu", "Disney Plus"
        String kind;       // "Included", "Free", "With ads", "Rent", "Buy", or "IPTV"
        int priority;
        App app;           // the matching app on this device (null if not installed)
        Vod.Item iptv;     // set for hits in the user's own IPTV Movies/Series

        boolean watchable() {
            return !"Rent".equals(kind) && !"Buy".equals(kind);
        }
    }

    static final class Title {
        int id;
        boolean tv;
        String name = "", year = "", poster = "", overview = "";
        final List<Offer> offers = new ArrayList<>();
    }

    /** A streaming app installed on the stick. */
    static final class App {
        final String pkg, label;

        App(String pkg, String label) {
            this.pkg = pkg;
            this.label = label;
        }
    }

    private Streaming() {}

    static String key(Context c) {
        return Prefs.app(c).getString(Prefs.TMDB, "");
    }

    // ------------------------------------------------------------------ TMDB

    private static String get(String key, String path) throws IOException {
        boolean token = key.length() > 40;  // v4 "API Read Access Token" (long) vs v3 "API Key" (32 chars)
        String url = API + path + (token ? "" : (path.contains("?") ? "&" : "?") + "api_key=" + key);
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/json");
        if (token) c.setRequestProperty("Authorization", "Bearer " + key);
        int code = c.getResponseCode();
        if (code == 401) throw new IOException("TMDB refused the key – check it on the setup page");
        if (code == 429) throw new IOException("TMDB is busy – try again in a few seconds");
        if (code >= 400) throw new IOException("TMDB answered HTTP " + code);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 14];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    /** null if the key works, else a message for the phone page. */
    static String checkKey(String key) {
        if (!key.matches("[A-Za-z0-9._\\-]+")) return "That doesn't look like a TMDB key (copy it again without spaces).";
        try {
            get(key, "/configuration");
            return null;
        } catch (IOException e) {
            return "TMDB did not accept the key: " + e.getMessage();
        }
    }

    static String region() {
        String r = Locale.getDefault().getCountry();
        return r == null || r.length() != 2 ? "US" : r.toUpperCase(Locale.ROOT);
    }

    /** Movies and shows matching {@code q}, each with where it streams in this country. Blocking. */
    static List<Title> search(String key, String q) throws Exception {
        JSONObject root = new JSONObject(get(key, "/search/multi?include_adult=false&language=en-US&page=1&query="
                + URLEncoder.encode(q, "UTF-8")));
        JSONArray res = root.optJSONArray("results");
        List<Title> out = new ArrayList<>();
        for (int i = 0; res != null && i < res.length() && out.size() < 14; i++) {
            JSONObject o = res.optJSONObject(i);
            if (o == null) continue;
            String type = o.optString("media_type");
            if (!"movie".equals(type) && !"tv".equals(type)) continue;
            Title t = new Title();
            t.id = o.optInt("id");
            t.tv = "tv".equals(type);
            t.name = o.optString(t.tv ? "name" : "title");
            String date = o.optString(t.tv ? "first_air_date" : "release_date");
            t.year = date.length() >= 4 ? date.substring(0, 4) : "";
            String pp = o.optString("poster_path");
            t.poster = pp.isEmpty() || "null".equals(pp) ? "" : IMG + pp;
            t.overview = o.optString("overview");
            out.add(t);
        }
        // Providers for each result, a few at a time.
        ExecutorService ex = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> fs = new ArrayList<>();
            String reg = region();
            for (Title t : out) fs.add(ex.submit(() -> {
                try {
                    providers(key, t, reg);
                } catch (Exception ignored) {
                    // shown without providers
                }
            }));
            for (Future<?> f : fs) f.get();
        } finally {
            ex.shutdownNow();
        }
        return out;
    }

    private static void providers(String key, Title t, String reg) throws Exception {
        JSONObject r = new JSONObject(get(key, "/" + (t.tv ? "tv" : "movie") + "/" + t.id + "/watch/providers"))
                .optJSONObject("results");
        JSONObject here = r == null ? null : r.optJSONObject(reg);
        if (here == null) return;
        LinkedHashMap<String, Offer> seen = new LinkedHashMap<>();
        String[][] kinds = {{"flatrate", "Included"}, {"free", "Free"}, {"ads", "With ads"}, {"rent", "Rent"}, {"buy", "Buy"}};
        for (String[] k : kinds) {
            JSONArray a = here.optJSONArray(k[0]);
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject p = a.optJSONObject(i);
                if (p == null) continue;
                String name = p.optString("provider_name");
                String base = baseName(name);
                // One entry per service: "Netflix" and "Netflix Standard with Ads" are the same app.
                if (seen.containsKey(base)) continue;
                Offer of = new Offer();
                of.provider = name;
                of.kind = k[1];
                of.priority = p.optInt("display_priority", 99);
                seen.put(base, of);
            }
        }
        synchronized (t.offers) {
            t.offers.addAll(seen.values());
        }
    }

    // ------------------------------------------------------------------ apps on the stick

    /** Known Fire TV packages per service (normalized name), for services whose app label differs. */
    private static final Map<String, String[]> PKGS = new HashMap<>();

    static {
        p("netflix", "com.netflix.ninja");
        p("amazon prime video", "com.amazon.firebat");
        p("amazon video", "com.amazon.firebat");
        p("prime video", "com.amazon.firebat");
        p("freevee", "com.amazon.firebat");
        p("amazon", "com.amazon.firebat");
        p("disney plus", "com.disney.disneyplus");
        p("hulu", "com.hulu.plus");
        p("max", "com.hbo.hbonow", "com.wbd.stream");
        p("hbo max", "com.hbo.hbonow", "com.wbd.stream");
        p("paramount plus", "com.cbs.ott");
        p("peacock", "com.peacocktv.peacockandroid");
        p("apple tv", "com.apple.atve.amazon.appletv");
        p("apple tv plus", "com.apple.atve.amazon.appletv");
        p("youtube", "com.amazon.firetv.youtube", "com.google.android.youtube.tv");
        p("youtube premium", "com.amazon.firetv.youtube", "com.google.android.youtube.tv");
        p("youtube tv", "com.amazon.firetv.youtube.tv", "com.google.android.youtube.tvunplugged");
        p("tubi", "com.tubitv");
        p("tubi tv", "com.tubitv");
        p("pluto tv", "tv.pluto.android");
        p("the roku channel", "com.roku.web.trc");
        p("directv", "com.att.tv");
        p("directv stream", "com.att.tv");
        p("sling tv", "com.sling");
        p("fubotv", "com.fubo.firetv.screen");
        p("abc", "com.disney.datg.videoplatforms.android.amazon.kindle.abc");
        p("starz", "com.bydeluxe.d3.android.program.starz");
        p("crunchyroll", "com.crunchyroll.crunchyroid");
        p("rakuten viki", "com.viki.kindle");
        p("viki", "com.viki.kindle");
        p("plex", "com.plexapp.android");
        p("philo", "com.philo.philo");
        p("nbc", "com.nbcuni.nbc");
    }

    private static void p(String k, String... pkgs) {
        PKGS.put(k, pkgs);
    }

    /** Words that mark streaming apps among everything installed. */
    private static final String[] STREAM_WORDS = {"netflix", "prime video", "disney", "hulu", "max", "hbo", "paramount",
            "peacock", "apple tv", "youtube", "tubi", "pluto", "roku", "sling", "fubo", "directv", "abc", "nbc", "cbs",
            "fox", "espn", "starz", "mgm", "amc", "crunchyroll", "viki", "philo", "plex", "freevee", "britbox", "acorn",
            "shudder", "discovery", "pbs", "showtime", "frndly", "kanopy", "hoopla", "vudu", "fandango", "spectrum",
            "xfinity", "att tv", "sports"};

    static String norm(String s) {
        String x = s.toLowerCase(Locale.ROOT).replace("+", " plus ").replace("&", " and ");
        x = x.replaceAll("[^a-z0-9]+", " ").trim();
        return x.replaceAll(" +", " ");
    }

    /** "Netflix Standard with Ads" → "netflix", "Paramount+ Amazon Channel" → "amazon" (it plays in Prime Video). */
    static String baseName(String provider) {
        String n = norm(provider);
        if (n.endsWith(" amazon channel")) return "amazon";
        if (n.endsWith(" apple tv channel")) return "apple tv";
        if (n.endsWith(" roku premium channel")) return "the roku channel";
        n = n.replaceAll(" with ads$", "");
        n = n.replaceAll(" (premium plus|basic|standard|premium|essential|kids)$", "");
        return n.trim();
    }

    private static List<App> installed;

    /** Every app the Fire TV launcher would show (TV launcher entries first). */
    static synchronized List<App> allApps(Context c) {
        if (installed != null) return installed;
        PackageManager pm = c.getPackageManager();
        LinkedHashMap<String, App> m = new LinkedHashMap<>();
        for (String cat : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            List<ResolveInfo> l = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(cat), 0);
            for (ResolveInfo ri : l) {
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(c.getPackageName()) || m.containsKey(pkg)) continue;
                m.put(pkg, new App(pkg, String.valueOf(ri.loadLabel(pm)).trim()));
            }
        }
        installed = new ArrayList<>(m.values());
        return installed;
    }

    static void forgetApps() {
        installed = null;
    }

    /** Installed streaming apps (by name), alphabetically. */
    static List<App> streamingApps(Context c) {
        List<App> out = new ArrayList<>();
        for (App a : allApps(c)) {
            String n = " " + norm(a.label) + " ";
            boolean known = false;
            for (String[] pk : PKGS.values()) for (String p : pk) if (p.equals(a.pkg)) known = true;
            for (String w : STREAM_WORDS) if (n.contains(" " + w + " ") || n.contains(" " + w)) known = true;
            if (known) out.add(a);
        }
        Collections.sort(out, (x, y) -> x.label.compareToIgnoreCase(y.label));
        return out;
    }

    /** The installed app for a service, or null. */
    static App appFor(Context c, String provider) {
        String base = baseName(provider);
        List<App> apps = allApps(c);
        String[] pk = PKGS.get(base);
        if (pk != null) for (String p : pk) for (App a : apps) if (a.pkg.equals(p)) return a;
        for (App a : apps) {
            String l = norm(a.label);
            if (l.equals(base) || l.equals(norm(provider)) || (base.length() >= 4 && l.startsWith(base + " "))) return a;
        }
        return null;
    }

    static void attachApps(Context c, List<Title> ts) {
        for (Title t : ts) {
            for (Offer o : t.offers) if (o.iptv == null) o.app = appFor(c, o.provider);
            // Your IPTV first, then included in a subscription, then installed apps, then rent/buy.
            Collections.sort(t.offers, (a, b) -> {
                int ra = rank(a), rb = rank(b);
                return ra != rb ? Integer.compare(ra, rb) : Integer.compare(a.priority, b.priority);
            });
        }
    }

    private static int rank(Offer o) {
        if (o.iptv != null) return 0;
        int r = o.watchable() ? 1 : 3;
        return o.app != null ? r : r + 1;
    }

    // No search links: Hulu hangs on its logo when opened with hulu.com/search (tested on the Fire TV).
    /** Opens the app; returns a hint to show (search there for the title), or an error. */
    static String open(Context c, App app, String title) {
        PackageManager pm = c.getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(app.pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(app.pkg);
        if (i == null) return "Could not open " + app.label;
        c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        return title == null ? "Opening " + app.label + "…" : "Opening " + app.label + " – search there for “" + title + "”";
    }

    /** Not installed: the Amazon Appstore page/search for it. */
    static boolean getApp(Context c, String provider) {
        String base = baseName(provider);
        String[] pk = PKGS.get(base);
        Uri u = pk != null ? Uri.parse("amzn://apps/android?p=" + pk[0])
                : Uri.parse("amzn://apps/android?s=" + Uri.encode(provider));
        try {
            c.startActivity(new Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ the user's own IPTV library

    /** Best IPTV library match for a TMDB title (same name, year if the provider shows one). */
    private static Vod.Library lowLib;
    private static String[] lowNames;

    private static synchronized String[] lower(Vod.Library lib) {
        if (lib != lowLib) {
            String[] a = new String[lib.all.size()];
            for (int i = 0; i < a.length; i++) a[i] = lib.all.get(i).name.toLowerCase(Locale.ROOT);
            lowNames = a;
            lowLib = lib;
        }
        return lowNames;
    }

    private static final Pattern TAG = Pattern.compile("^\\W*[A-Z0-9+]{2,6}([-/ ][A-Z0-9+]{2,6})?\\W*\\s*[-|:]\\s+");
    private static final Pattern BRACKETS = Pattern.compile("[\\[(](?!(19|20)\\d{2}[\\])])[^\\])]*[\\])]");
    private static final Pattern QUALITY = Pattern.compile("(\\s(4k|fhd|uhd|hd|multi|sub|dub))+$");
    private static final Pattern YEAR_END = Pattern.compile("^(.+?)\\s((?:19|20)\\d{2})$");

    /** Library names look like "EN - The Bear (2022) [MULTI-SUB]": the bare title without language tag and quality. */
    static String bareName(String raw) {
        String s = TAG.matcher(raw).replaceFirst("");
        s = BRACKETS.matcher(s).replaceAll(" ");
        return QUALITY.matcher(norm(s)).replaceFirst("");
    }

    /**
     * The user's library entries for a TMDB title, the best one of each provider: the whole title must
     * match, and the year if one is shown. Blocking.
     */
    static List<Vod.Item> iptvMatches(Vod.Library lib, Title t) {
        LinkedHashMap<String, Vod.Item> best = new LinkedHashMap<>();
        HashMap<String, Integer> scores = new HashMap<>();
        if (lib == null) return new ArrayList<>();
        String want = norm(t.name), word = "";
        for (String w : want.split(" ")) if (w.length() > word.length()) word = w;
        if (word.isEmpty()) return new ArrayList<>();
        String[] low = lower(lib);
        for (int i = 0; i < low.length; i++) {
            if (!low[i].contains(word)) continue;
            Vod.Item it = lib.all.get(i);
            String bare = bareName(it.name);
            int score = 0;
            if (bare.equals(want)) {
                score = 2;
            } else {
                Matcher m = YEAR_END.matcher(bare);
                if (m.matches() && m.group(1).equals(want)) {
                    int diff = t.year.isEmpty() ? 0 : Math.abs(Integer.parseInt(m.group(2)) - Integer.parseInt(t.year));
                    if (diff <= 1) score = diff == 0 ? 4 : 3;  // another year is another film
                }
            }
            if (score > 0 && it.name.startsWith("EN")) score++;
            if (score == 0) continue;
            String prov = Providers.owner(it.id);
            Integer had = scores.get(prov);
            if (had == null || score > had) {
                scores.put(prov, score);
                best.put(prov, it);
            }
        }
        return new ArrayList<>(best.values());
    }
}

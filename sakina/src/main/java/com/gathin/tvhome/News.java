package com.gathin.tvhome;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Xml;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

/** Headlines for the idle screen. Off until a source is chosen; nothing is asked before that. */
final class News {
    private static final int MAX = 15;
    private static final long EVERY = 15 * 60_000L, RETRY = 60_000L, OLD = 6 * 60 * 60_000L;
    // Id, English and Arabic names, English and Arabic feeds.
    private static final String[][] SOURCES = {
            {"bbc", "BBC News", "بي بي سي", "https://feeds.bbci.co.uk/news/world/rss.xml", "https://feeds.bbci.co.uk/arabic/rss.xml"},
            {"aj", "Al Jazeera", "الجزيرة", "https://www.aljazeera.com/xml/rss/all.xml", "https://www.aljazeera.net/rss"},
            {"npr", "NPR", "NPR", "https://feeds.npr.org/1001/rss.xml", "https://feeds.npr.org/1001/rss.xml"}};
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static long tried;
    private static String triedFor = "";
    private static boolean busy;

    private News() {}

    private static String[] source(Context c) {
        String id = Prefs.of(c).getString("news", "");
        for (String[] s : SOURCES) if (s[0].equals(id)) return s;
        return null;
    }

    /** The chosen source's name; null when it is off. */
    static String name(Context c) {
        String[] s = source(c);
        return s == null ? null : s[Prefs.arabic(c) ? 2 : 1];
    }

    /** Off, then each source in turn. */
    static void next(Context c) {
        String[] s = source(c);
        int i = 0;
        while (s != null && SOURCES[i] != s) i++;
        String id = s == null ? SOURCES[0][0] : i + 1 < SOURCES.length ? SOURCES[i + 1][0] : "";
        Prefs.of(c).edit().putString("news", id).apply();
    }

    private static String feed(Context c) {
        String[] s = source(c);
        return s == null ? "" : s[Prefs.arabic(c) ? 4 : 3];
    }

    /** What is known now; empty when it is off or older than six hours. */
    static List<String> headlines(Context c) {
        List<String> out = new ArrayList<>();
        JSONObject o = saved(c);
        JSONArray a = o == null || Math.abs(System.currentTimeMillis() - o.optLong("at")) > OLD ? null : o.optJSONArray("titles");
        for (int i = 0; a != null && i < a.length(); i++) out.add(a.optString(i));
        return out;
    }

    private static JSONObject saved(Context c) {
        try {
            JSONObject o = new JSONObject(Prefs.of(c).getString("news_data", "{}"));
            String f = feed(c);
            return !f.isEmpty() && f.equals(o.optString("feed")) ? o : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Asks again when it is time to; changed runs on the main thread if something new came. */
    static void refresh(Context context, Runnable changed) {
        Context c = context.getApplicationContext();
        String feed = feed(c);
        long t = System.currentTimeMillis();
        if (feed.isEmpty() || busy || feed.equals(triedFor) && Math.abs(t - tried) < RETRY) return;
        JSONObject o = saved(c);
        if (o != null && Math.abs(t - o.optLong("at")) < EVERY) return;
        busy = true;
        tried = t;
        triedFor = feed;
        worker.execute(() -> {
            List<String> got = new ArrayList<>();
            try {
                got = parse(Net.text(feed));
            } catch (Exception ignored) {
            }
            List<String> l = got;
            main.post(() -> {
                busy = false;
                if (l.isEmpty()) return;
                try {
                    Prefs.of(c).edit().putString("news_data", new JSONObject().put("feed", feed).put("at", System.currentTimeMillis())
                            .put("titles", new JSONArray(l)).toString()).apply();
                } catch (Exception e) {
                    return;
                }
                changed.run();
            });
        });
    }

    /** The titles of the first items of an RSS feed. */
    static List<String> parse(String xml) throws Exception {
        List<String> out = new ArrayList<>();
        XmlPullParser x = Xml.newPullParser();
        x.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
        x.setInput(new StringReader(xml));
        boolean item = false;
        for (int e = x.next(); e != XmlPullParser.END_DOCUMENT && out.size() < MAX; e = x.next()) {
            if (e == XmlPullParser.START_TAG && "item".equals(x.getName())) item = true;
            else if (e == XmlPullParser.END_TAG && "item".equals(x.getName())) item = false;
            else if (item && e == XmlPullParser.START_TAG && "title".equals(x.getName()) && x.getNamespace().isEmpty()) {
                String t = x.nextText().replaceAll("\\s+", " ").trim();
                if (!t.isEmpty() && !out.contains(t)) out.add(t);
            }
        }
        return out;
    }
}

package com.kj.glassiptv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Behemoth for iPads, phones and computers on the home network: serves the web app (assets/ipad.html) and passes
 * the streams on, so the provider login never leaves the TV. Devices are paired with a PIN shown on the TV.
 */
final class IpadServer {
    static final int PORT = 8091;
    private static final String TAG = "GlassIPTV", TOKENS = "ipad_tokens", ON = "ipad_on";
    private static final long PAIR_MS = 10 * 60_000L;

    // ------------------------------------------------------------------ on/off, pairing

    private static volatile String pin;
    private static volatile long pinUntil;
    private static volatile int wrong;

    static boolean enabled(Context c) {
        return Prefs.app(c).getBoolean(ON, false);
    }

    static void enable(Context c, boolean on) {
        Prefs.app(c).edit().putBoolean(ON, on).apply();
        if (on) IpadService.start(c);
        else IpadService.stop(c);
    }

    /** Opens a 10-minute window in which a new device can pair; returns the PIN to show on the TV. */
    static synchronized String openPairing() {
        if (pin == null || System.currentTimeMillis() > pinUntil) {
            pin = String.format(Locale.US, "%06d", new SecureRandom().nextInt(1_000_000));
            wrong = 0;
        }
        pinUntil = System.currentTimeMillis() + PAIR_MS;
        return pin;
    }

    static int paired(Context c) {
        return Prefs.app(c).getStringSet(TOKENS, Collections.emptySet()).size();
    }

    static void forgetDevices(Context c) {
        Prefs.app(c).edit().remove(TOKENS).apply();
        IpadServer s = inst;
        if (s != null) s.stopSessions(null);
    }

    private synchronized String pair(String given) {
        if (pin == null || System.currentTimeMillis() > pinUntil || given == null) return null;
        if (!MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8), pin.getBytes(StandardCharsets.UTF_8))) {
            if (++wrong >= 5) pin = null;  // a new one must be opened on the TV
            return null;
        }
        pin = null;
        byte[] r = new byte[18];
        new SecureRandom().nextBytes(r);
        String tok = android.util.Base64.encodeToString(r, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP);
        Set<String> all = new HashSet<>(Prefs.app(app).getStringSet(TOKENS, Collections.emptySet()));
        all.add(tok);
        Prefs.app(app).edit().putStringSet(TOKENS, all).commit();
        return tok;
    }

    // ------------------------------------------------------------------ sharing a plan's connections with the TV

    /** What the TV is streaming now: a provider id, "*" (a movie, replay, multi-view…) or null. */
    static volatile String tvOn;
    /** Set by the live screen while it is open: closes its stream. */
    static volatile Runnable tvYield;

    /** The TV opens a stream: a one-connection plan can't also feed the iPad. */
    static void tvTakes(Context c, String prov) {
        tvOn = prov;
        IpadServer s = inst;
        if (s == null) return;
        for (Sess x : s.sessions()) {
            if (single(c, x.prov) && ("*".equals(prov) || x.prov.equals(prov))) s.end(x, "The TV is using " + Providers.name(c, x.prov) + " now (your plan allows one screen at a time).");
        }
    }

    private static boolean single(Context c, String prov) {
        return Providers.prefs(c, prov).getInt(Prefs.MAX_CONNS, 0) == 1;
    }

    // ------------------------------------------------------------------ server

    private static volatile IpadServer inst;
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private volatile ServerSocket ss;
    private volatile boolean run;
    private final Map<String, Sess> sess = new HashMap<>();
    private final File dir;

    IpadServer(Context c) {
        app = c.getApplicationContext();
        dir = new File(app.getCacheDir(), "ipad");
    }

    void start() {
        run = true;
        inst = this;
        wipe(dir);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        pool.execute(() -> {
            while (run) {
                try (ServerSocket s = new ServerSocket(PORT)) {
                    ss = s;
                    while (run) {
                        Socket c = s.accept();
                        pool.execute(() -> handle(c));
                    }
                } catch (IOException e) {
                    if (run) SystemClock.sleep(3000);
                }
            }
        });
        pool.execute(() -> {
            while (run) {
                SystemClock.sleep(5000);
                long now = SystemClock.uptimeMillis();
                for (Sess x : sessions()) {
                    if (now - x.hit > (x.kind == Sess.LIVE ? 30_000 : x.kind == Sess.REPLAY ? 150_000 : 3_600_000)) end(x, null);
                }
            }
        });
    }

    void stop() {
        run = false;
        if (inst == this) inst = null;
        try {
            if (ss != null) ss.close();
        } catch (IOException ignored) {
            // closed already
        }
        stopSessions(null);
        pool.shutdownNow();
    }

    private static void wipe(File f) {
        File[] l = f.listFiles();
        if (l != null) for (File x : l) wipe(x);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private <T> T onMain(Callable<T> c) throws Exception {
        FutureTask<T> t = new FutureTask<>(c);
        main.post(t);
        return t.get(20, TimeUnit.SECONDS);
    }

    private static final class Req {
        String method, path, range, cookie = "";
        final Map<String, String> q = new HashMap<>();

        String s(String k) {
            String v = q.get(k);
            return v == null ? "" : v;
        }

        int i(String k, int d) {
            try {
                return Integer.parseInt(s(k));
            } catch (NumberFormatException e) {
                return d;
            }
        }

        long l(String k) {
            try {
                return (long) Double.parseDouble(s(k));
            } catch (NumberFormatException e) {
                return 0;
            }
        }
    }

    private void handle(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(15000);
            s.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = new BufferedOutputStream(s.getOutputStream(), 1 << 16);
            String first = line(in);
            if (first == null) return;
            String[] p = first.split(" ");
            if (p.length < 2) return;
            Req r = new Req();
            r.method = p[0];
            int len = 0;
            String l;
            while ((l = line(in)) != null && !l.isEmpty()) {
                int c = l.indexOf(':');
                if (c < 0) continue;
                String k = l.substring(0, c).trim().toLowerCase(Locale.ROOT), v = l.substring(c + 1).trim();
                if (k.equals("range")) r.range = v;
                else if (k.equals("cookie")) r.cookie = v;
                else if (k.equals("content-length")) len = Math.min(65536, Math.max(0, parse(v)));
            }
            int qm = p[1].indexOf('?');
            r.path = URLDecoder.decode(qm < 0 ? p[1] : p[1].substring(0, qm), "UTF-8");
            if (qm >= 0) params(p[1].substring(qm + 1), r.q);
            if (len > 0) {
                byte[] b = new byte[len];
                int o = 0, n;
                while (o < len && (n = in.read(b, o, len - o)) > 0) o += n;
                params(new String(b, 0, o, StandardCharsets.UTF_8), r.q);
            }
            try {
                route(r, out);
            } catch (JSONException e) {
                error(out, 500, "Internal error");
            }
            out.flush();
        } catch (Exception ignored) {
            // the device went away
        }
    }

    private static int parse(String v) {
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void params(String q, Map<String, String> m) {
        for (String kv : q.split("&")) {
            int i = kv.indexOf('=');
            if (i <= 0) continue;
            try {
                m.put(URLDecoder.decode(kv.substring(0, i), "UTF-8"), URLDecoder.decode(kv.substring(i + 1), "UTF-8"));
            } catch (Exception ignored) {
                // malformed pair
            }
        }
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (c != '\r') b.write(c);
            if (b.size() > 8192) throw new IOException("line too long");
        }
        return c == -1 && b.size() == 0 ? null : b.toString("UTF-8");
    }

    private boolean allowed(Req r) {
        for (String c : r.cookie.split(";")) {
            c = c.trim();
            if (c.startsWith("bh=") && Prefs.app(app).getStringSet(TOKENS, Collections.emptySet()).contains(c.substring(3))) return true;
        }
        return false;
    }

    private void route(Req r, OutputStream out) throws Exception {
        switch (r.path) {
            case "/":
            case "/index.html":
                asset(out, "ipad.html", "text/html; charset=utf-8");
                return;
            case "/icon.png":
                asset(out, "ipad_icon.png", "image/png");
                return;
            case "/pair":
                if (!"POST".equals(r.method)) break;
                String t = pair(r.s("pin"));
                if (t == null) {
                    SystemClock.sleep(800);
                    error(out, 403, "That PIN isn't right, or it has expired. On the TV: ☰ → iPad & phone.");
                } else json(out, new JSONObject().put("token", t));
                return;
            default:
        }
        if (!allowed(r)) {
            error(out, 401, "Not paired");
            return;
        }
        if (r.path.startsWith("/hls/")) {
            hls(r, out);
            return;
        }
        if (r.path.startsWith("/vod/")) {
            vod(r, out);
            return;
        }
        if (r.path.startsWith("/raw/")) {
            raw(r, out);
            return;
        }
        try {
            switch (r.path) {
                case "/api/home": json(out, home()); return;
                case "/api/channels": json(out, channels(r)); return;
                case "/api/epg": json(out, epg(r)); return;
                case "/api/fav": json(out, fav(r)); return;
                case "/api/cats": json(out, cats(r)); return;
                case "/api/items": json(out, items(r)); return;
                case "/api/info": json(out, info(r)); return;
                case "/api/play": json(out, play(r)); return;
                case "/api/pos":
                    Resume.save(app, r.s("key"), r.l("pos"), r.l("dur"));
                    json(out, new JSONObject());
                    return;
                case "/api/stop":
                    Sess x = session(r.s("sid"));
                    if (x != null) end(x, null);
                    json(out, new JSONObject());
                    return;
                default:
                    error(out, 404, "Not found");
            }
        } catch (Say e) {
            JSONObject o = new JSONObject().put("error", e.getMessage());
            if (e.busy) o.put("busy", true);
            send(out, 200, "application/json", o.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    /** A problem to show to the person as it is. */
    private static final class Say extends Exception {
        final boolean busy;

        Say(String m) {
            this(m, false);
        }

        Say(String m, boolean busy) {
            super(m);
            this.busy = busy;
        }
    }

    private void asset(OutputStream out, String name, String type) throws IOException {
        try (InputStream in = app.getAssets().open(name)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 14];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            send(out, 200, type, b.toByteArray());
        }
    }

    private static void json(OutputStream out, JSONObject o) throws IOException {
        send(out, 200, "application/json", o.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void error(OutputStream out, int code, String m) throws IOException, JSONException {
        send(out, code, "application/json", new JSONObject().put("error", m).toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void send(OutputStream out, int code, String type, byte[] body) throws IOException {
        head(out, code, type, body.length, "Cache-Control: no-store\r\n");
        out.write(body);
    }

    private static void head(OutputStream out, int code, String type, long len, String more) throws IOException {
        out.write(("HTTP/1.1 " + code + (code < 300 ? " OK" : " Error") + "\r\nContent-Type: " + type + "\r\n"
                + (len >= 0 ? "Content-Length: " + len + "\r\n" : "") + more
                + "X-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ lists

    private JSONObject home() throws Exception {
        return onMain(() -> {
            Repo repo = Repo.get(app);
            JSONArray g = new JSONArray();
            for (String n : repo.groupNames()) g.put(new JSONArray().put(n).put(repo.group(n).size()));
            android.view.ContextThemeWrapper th = new android.view.ContextThemeWrapper(app, Skin.current(app).style);
            JSONObject sk = new JSONObject();
            int[] at = {R.attr.skBg, R.attr.skSurface, R.attr.skSurface2, R.attr.skAccent, R.attr.skAccentDim, R.attr.skAccentLight, R.attr.skSub};
            String[] nm = {"bg", "surface", "surface2", "accent", "dim", "light", "sub"};
            for (int i = 0; i < at.length; i++) sk.put(nm[i], String.format(Locale.US, "#%06X", Skin.color(th, at[i]) & 0xFFFFFF));
            return new JSONObject().put("groups", g).put("skin", sk).put("vod", Vod.supported(app))
                    .put("name", Providers.activeName(app)).put("last", Prefs.get(app).getString(Prefs.LAST, ""));
        });
    }

    private JSONObject channels(Req r) throws Exception {
        String q = r.s("q").toLowerCase(Locale.ROOT).trim();
        int o = Math.max(0, r.i("o", 0)), n = Math.min(200, r.i("n", 60));
        return onMain(() -> {
            Repo repo = Repo.get(app);
            List<Channel> l = repo.group(r.s("g").isEmpty() ? Repo.G_ALL : r.s("g"));
            if (!q.isEmpty()) {
                ArrayList<Channel> f = new ArrayList<>();
                for (Channel c : repo.channels) if (c.name.toLowerCase(Locale.ROOT).contains(q)) f.add(c);
                l = f;
            }
            JSONArray a = new JSONArray();
            long now = System.currentTimeMillis(), from = r.l("from"), to = r.l("to");
            for (int i = o; i < Math.min(l.size(), o + n); i++) {
                Channel c = l.get(i);
                JSONObject x = channel(repo, c, now);
                if (to > from) x.put("epg", programmes(repo.epg.get(c), from, to, false));
                a.put(x);
            }
            return new JSONObject().put("total", l.size()).put("list", a);
        });
    }

    private JSONObject channel(Repo repo, Channel c, long now) throws JSONException {
        JSONObject x = new JSONObject().put("id", c.id).put("no", c.number).put("name", c.name).put("logo", c.logo)
                .put("fav", repo.isFav(c.id));
        if (c.archiveDays > 0 && !c.streamId.isEmpty() && Vod.supported(app, c.prov)) x.put("days", c.archiveDays);
        if (repo.combined()) x.put("prov", Providers.name(app, c.prov));
        Programme p = repo.epg.now(c, now), nx = repo.epg.next(c, now);
        if (p != null) x.put("now", programme(p, false));
        if (nx != null) x.put("next", programme(nx, false));
        return x;
    }

    private static JSONObject programme(Programme p, boolean desc) throws JSONException {
        JSONObject o = new JSONObject().put("t", p.title).put("s", p.start).put("e", p.stop);
        if (desc) o.put("d", p.desc);
        return o;
    }

    private static JSONArray programmes(Programme[] a, long from, long to, boolean desc) throws JSONException {
        JSONArray out = new JSONArray();
        if (a != null) for (int j = Math.max(0, Epg.indexAt(a, from)); j < a.length && a[j].start < to; j++) {
            if (a[j].stop > from) out.put(programme(a[j], desc));
        }
        return out;
    }

    private JSONObject epg(Req r) throws Exception {
        return onMain(() -> {
            Repo repo = Repo.get(app);
            Channel c = repo.byId(r.s("id"));
            if (c == null) throw new Say("This channel is no longer in the list.");
            long now = System.currentTimeMillis();
            return channel(repo, c, now).put("list", programmes(repo.epg.get(c),
                    now - Math.min(Repo.ARCHIVE_DAYS_SHOWN, Math.max(0, c.archiveDays)) * 86_400_000L, now + 2 * 86_400_000L, true));
        });
    }

    private JSONObject fav(Req r) throws Exception {
        return onMain(() -> {
            Repo repo = Repo.get(app);
            if (repo.byId(r.s("id")) == null) throw new Say("This channel is no longer in the list.");
            return new JSONObject().put("fav", repo.toggleFav(r.s("id")));
        });
    }

    private Vod.Library library(boolean series) throws Exception {
        Object[] res = new Object[2];
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        main.post(() -> Vod.library(app, series, (lib, err) -> {
            res[0] = lib;
            res[1] = err;
            done.countDown();
        }));
        if (!done.await(120, TimeUnit.SECONDS)) throw new Say("The provider is taking too long – try again.");
        if (res[0] == null) throw new Say(String.valueOf(res[1]));
        return (Vod.Library) res[0];
    }

    private JSONObject cats(Req r) throws Exception {
        Vod.Library lib = library("1".equals(r.s("series")));
        JSONArray a = new JSONArray();
        for (Map.Entry<String, List<Vod.Item>> e : lib.cats.entrySet()) a.put(new JSONArray().put(e.getKey()).put(e.getValue().size()));
        TreeMap<String, Integer> ext = new TreeMap<>();
        for (Vod.Item it : lib.all) ext.merge(it.ext, 1, Integer::sum);
        return new JSONObject().put("cats", a).put("total", lib.all.size()).put("ext", new JSONObject(ext))
                .put("problem", lib.problem == null ? "" : lib.problem);
    }

    private JSONObject items(Req r) throws Exception {
        Vod.Library lib = library("1".equals(r.s("series")));
        String cat = r.s("cat");
        List<Vod.Item> l = !r.s("q").isEmpty() ? Vod.search(lib, r.s("q")) : cat.isEmpty() ? Vod.recentlyAdded(lib, 300) : lib.cats.get(cat);
        if (l == null) l = Collections.emptyList();
        int o = Math.max(0, r.i("o", 0)), n = Math.min(200, r.i("n", 60));
        JSONArray a = new JSONArray();
        for (int i = o; i < Math.min(l.size(), o + n); i++) {
            Vod.Item it = l.get(i);
            a.put(new JSONObject().put("id", it.id).put("name", it.name).put("poster", it.poster).put("rating", it.rating)
                    .put("prog", Resume.progress(app, it.key())));
        }
        return new JSONObject().put("total", l.size()).put("list", a);
    }

    private JSONObject info(Req r) throws Exception {
        boolean series = "1".equals(r.s("series"));
        Vod.Item it = library(series).byId.get(r.s("id"));
        if (it == null) throw new Say("This title is no longer in the library.");
        Object[] res = new Object[2];
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        Vod.info(app, it, (i, e) -> {
            res[0] = i;
            res[1] = e;
            done.countDown();
        });
        done.await(60, TimeUnit.SECONDS);
        Vod.Info f = (Vod.Info) res[0];
        JSONObject o = new JSONObject().put("id", it.id).put("name", it.name).put("poster", it.poster).put("ext", it.ext);
        if (f == null) {
            if (series) throw new Say(res[1] == null ? "No answer from the provider." : String.valueOf(res[1]));
            return o.put("pos", Resume.position(app, it.key())).put("key", it.key());
        }
        o.put("plot", f.plot).put("cast", f.cast).put("genre", f.genre).put("year", f.year).put("duration", f.duration)
                .put("rating", f.rating).put("backdrop", f.backdrop).put("key", it.key()).put("pos", Resume.position(app, it.key()));
        JSONArray ss = new JSONArray();
        for (Map.Entry<Integer, List<Vod.Episode>> e : f.seasons.entrySet()) {
            JSONArray eps = new JSONArray();
            for (Vod.Episode x : e.getValue()) {
                // Episodes are remembered by "e" + id, like on the TV.
                eps.put(new JSONObject().put("id", x.id).put("num", x.num).put("title", x.title).put("ext", x.ext).put("plot", x.plot)
                        .put("key", "e" + x.id).put("pos", Resume.position(app, "e" + x.id)).put("seen", Resume.watched(app, "e" + x.id)));
            }
            ss.put(new JSONObject().put("n", e.getKey()).put("eps", eps));
        }
        return o.put("seasons", ss);
    }

    // ------------------------------------------------------------------ playing

    private static final class Seg {
        int n;
        double sec;
        boolean disc;
    }

    private static final class Sess {
        static final int LIVE = 0, REPLAY = 1, VOD = 2, RAW = 3;
        final String id = Long.toHexString(new SecureRandom().nextLong() & Long.MAX_VALUE);
        int kind;
        String prov, url, ua, name;
        File dir;
        final ArrayList<Seg> segs = new ArrayList<>();
        int served = -1, discs;
        volatile boolean stop, ended;
        volatile String error;
        volatile long hit = SystemClock.uptimeMillis();
        volatile HttpURLConnection conn;
        volatile TsSegmenter cut;
        /** Movies: the range request running now (one-connection plans get one at a time). */
        long reqNo;
    }

    private List<Sess> sessions() {
        synchronized (sess) {
            return new ArrayList<>(sess.values());
        }
    }

    private Sess session(String id) {
        synchronized (sess) {
            return sess.get(id);
        }
    }

    private void stopSessions(String prov) {
        for (Sess x : sessions()) if (prov == null || prov.equals(x.prov)) end(x, null);
    }

    private void end(Sess x, String why) {
        x.stop = true;
        if (why != null && x.error == null) x.error = why;
        HttpURLConnection c = x.conn;
        // Closing a connection can block while it drains: not on the caller's (maybe UI) thread.
        if (c != null) try {
            pool.execute(c::disconnect);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            new Thread(c::disconnect).start();
        }
        if (why == null) synchronized (sess) {
            sess.remove(x.id);
        }
        if (why == null && x.dir != null) wipeLater(x.dir);
    }

    private void wipeLater(File d) {
        new Thread(() -> {
            SystemClock.sleep(1500);
            wipe(d);
        }).start();
    }

    private JSONObject play(Req r) throws Exception {
        String type = r.s("type");
        Sess x = new Sess();
        String[] urls;
        if (type.equals("live") || type.equals("replay")) {
            Channel c = onMain(() -> {
                Channel ch = Repo.get(app).byId(r.s("id"));
                if (ch != null && type.equals("live")) Repo.get(app).addRecent(ch.id);
                return ch;
            });
            if (c == null) throw new Say("This channel is no longer in the list.");
            x.prov = c.prov;
            x.name = c.name;
            x.ua = Providers.agent(app, c.prov);
            if (type.equals("replay")) {
                x.kind = Sess.REPLAY;
                long from = r.l("from"), to = r.l("to");
                from -= from % 60_000;
                if (c.streamId.isEmpty() || to <= from) throw new Say("There is no recording for this.");
                urls = Vod.catchupUrls(app, c, new Programme(from, to, "", ""));
            } else {
                x.kind = "1".equals(r.s("raw")) ? Sess.RAW : Sess.LIVE;
                String u = c.url;
                if (!c.streamId.isEmpty() && u.endsWith(".m3u8")) u = u.substring(0, u.length() - 5) + ".ts";
                urls = new String[]{u};
            }
        } else {
            boolean ep = type.equals("episode");
            x.kind = Sess.VOD;
            x.prov = Providers.owner(r.s("id"));
            x.name = r.s("id");
            x.ua = Providers.agent(app, x.prov);
            String ext = r.s("ext").replaceAll("[^A-Za-z0-9]", "");
            if (ep) {
                Vod.Episode e = new Vod.Episode();
                e.id = safeId(r.s("id"));
                e.ext = ext.isEmpty() ? "mp4" : ext;
                urls = new String[]{Vod.episodeUrl(app, e)};
            } else {
                Vod.Item it = library(false).byId.get(r.s("id"));
                if (it == null) throw new Say("This title is no longer in the library.");
                ext = it.ext;
                urls = new String[]{Vod.movieUrl(app, it)};
            }
            String le = ext.toLowerCase(Locale.ROOT);
            if (le.equals("mkv") || le.equals("avi") || le.equals("wmv") || le.equals("flv") || le.equals("ts")) {
                throw new Say("This title is a " + le.toUpperCase(Locale.ROOT) + " file, which Safari can't play. It plays in Behemoth on the TV.");
            }
        }
        if (!configured(x.prov)) throw new Say("This provider is no longer set up on the TV.");
        if (single(app, x.prov)) {
            // The plan's only connection: from another iPad session, a recording, or the TV itself.
            stopSessions(x.prov);
            if (RecordService.active() != null) throw new Say("The TV is recording, and your plan allows one connection.");
            String tv = tvOn;
            if (tv != null && (tv.equals("*") || tv.equals(x.prov))) {
                Runnable y = tvYield;
                if (!"1".equals(r.s("force"))) throw new Say("The TV is watching " + Providers.name(app, x.prov) + ", and your plan allows one screen at a time.", y != null);
                if (y == null) throw new Say("Stop what's playing on the TV first – your plan allows one screen at a time.");
                main.post(y);
            }
            SystemClock.sleep(900);  // the provider counts the old stream until its socket is closed
        } else stopIdle();
        synchronized (sess) {
            sess.put(x.id, x);
        }
        JSONObject o = new JSONObject().put("sid", x.id);
        if (x.kind == Sess.VOD) {
            x.url = urls[0];
            return o.put("url", "/vod/" + x.id + ".mp4");
        }
        if (x.kind == Sess.RAW) {
            x.url = urls[0];
            return o.put("url", "/raw/" + x.id + ".ts");
        }
        x.dir = new File(dir, x.id);
        //noinspection ResultOfMethodCallIgnored
        x.dir.mkdirs();
        if (x.kind == Sess.REPLAY) {
            HashSet<String> dead = new HashSet<>();
            for (int i = 0; i < urls.length && x.url == null; i++) {
                if (ReplayProbe.probe(app, x.prov, i + 1, urls[i], x.ua, dead) == ReplayProbe.TS) x.url = urls[i];
                SystemClock.sleep(800);
            }
            if (x.url == null) {
                end(x, null);
                throw new Say(dead.isEmpty() ? "This recording isn't available from your provider."
                        : "The provider's recording server for this channel isn't answering right now.");
            }
        } else x.url = urls[0];
        pool.execute(() -> pump(x));
        long until = SystemClock.uptimeMillis() + 25_000;
        while (SystemClock.uptimeMillis() < until && x.error == null && !x.ended) {
            synchronized (x.segs) {
                if (!x.segs.isEmpty()) break;
            }
            SystemClock.sleep(100);
        }
        boolean got;
        synchronized (x.segs) {
            got = !x.segs.isEmpty();
        }
        if (!got) {
            String e = x.error;
            end(x, null);
            throw new Say(e != null ? e : x.name + " isn't sending any picture right now.");
        }
        TsSegmenter c = x.cut;
        return o.put("url", "/hls/" + x.id + "/index.m3u8").put("video", c == null ? -1 : c.videoType).put("audio", c == null ? -1 : c.audioType);
    }

    private static String safeId(String id) throws Say {
        if (!id.matches("[A-Za-z0-9:_-]{1,40}")) throw new Say("This episode can't be opened.");
        return id;
    }

    private boolean configured(String prov) {
        return Providers.configured(Providers.prefs(app, prov));
    }

    /** Plans with several connections: drop what another page left running a while ago. */
    private void stopIdle() {
        long now = SystemClock.uptimeMillis();
        for (Sess x : sessions()) if (now - x.hit > 12_000 && x.kind != Sess.VOD) end(x, null);
    }

    private static HttpURLConnection open(Sess x, String range, String ua) throws IOException {
        String cur = x.url;
        for (int hop = 0; hop < 8; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(x.kind == Sess.LIVE || x.kind == Sess.RAW ? 8000 : 20000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", ua);
            c.setRequestProperty("Accept-Encoding", "identity");
            if (range != null) c.setRequestProperty("Range", range);
            x.conn = c;
            int code = c.getResponseCode();
            if (code >= 300 && code < 400 && code != 304) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("bad redirect");
                cur = new URL(new URL(cur), loc).toString();
                continue;
            }
            return c;
        }
        throw new IOException("too many redirects");
    }

    /** Reads the provider's stream and cuts it into segments until the device stops watching. */
    private void pump(Sess x) {
        x.cut = new TsSegmenter((data, len, sec, disc) -> {
            Seg g = new Seg();
            g.sec = sec;
            g.disc = disc;
            synchronized (x.segs) {
                g.n = x.segs.isEmpty() ? x.served + 1 : x.segs.get(x.segs.size() - 1).n + 1;
            }
            File f = new File(x.dir, g.n + ".ts");
            try (FileOutputStream fo = new FileOutputStream(f)) {
                fo.write(data, 0, len);
            }
            synchronized (x.segs) {
                x.segs.add(g);
                int keep = x.kind == Sess.LIVE ? 12 : 28;
                while (x.segs.size() > keep && (x.kind == Sess.LIVE || x.segs.get(0).n < x.served - 15)) {
                    Seg old = x.segs.remove(0);
                    if (old.disc) x.discs++;
                    //noinspection ResultOfMethodCallIgnored
                    new File(x.dir, old.n + ".ts").delete();
                }
            }
        });
        int fails = 0;
        byte[] buf = new byte[1 << 16];
        boolean again = false;
        while (!x.stop) {
            long got = 0;
            String why = "The stream stopped.";
            try {
                HttpURLConnection c = open(x, null, x.ua);
                int code = c.getResponseCode();
                if (code >= 400) {
                    why = "The provider refused the stream (HTTP " + code + "): it is offline, or your connection limit is reached.";
                } else {
                    if (again) x.cut.restarted();
                    again = true;
                    InputStream in = c.getInputStream();
                    int n;
                    while (!x.stop && (n = in.read(buf)) > 0) {
                        got += n;
                        x.cut.feed(buf, 0, n);
                        while (!x.stop && x.kind == Sess.REPLAY && ahead(x) > 10) SystemClock.sleep(150);
                    }
                }
            } catch (Exception e) {
                why = e instanceof java.net.SocketTimeoutException ? x.name + " isn't sending any picture right now." : "Could not read the stream.";
            } finally {
                HttpURLConnection c = x.conn;
                if (c != null) c.disconnect();
            }
            if (x.stop) break;
            if (x.kind == Sess.REPLAY) {
                try {
                    x.cut.finish();
                } catch (IOException ignored) {
                    // the last moments are lost
                }
                if (got < 200_000) x.error = why;
                break;
            }
            fails = got > 1_000_000 ? 1 : fails + 1;
            if (fails > 4) {
                x.error = why;
                break;
            }
            Log.w(TAG, "ipad: reconnecting (" + fails + ")");
            SystemClock.sleep(1200L * fails);
        }
        x.ended = true;
        if (x.stop && x.error == null) wipe(x.dir);
    }

    private static int ahead(Sess x) {
        synchronized (x.segs) {
            return x.segs.isEmpty() ? 0 : x.segs.get(x.segs.size() - 1).n - x.served;
        }
    }

    private void hls(Req r, OutputStream out) throws Exception {
        String[] p = r.path.split("/");  // "", hls, sid, file
        Sess x = p.length == 4 ? session(p[2]) : null;
        if (x == null || x.error != null && x.stop) {
            error(out, 404, x == null ? "Ended" : x.error);
            return;
        }
        x.hit = SystemClock.uptimeMillis();
        if (p[3].equals("index.m3u8")) {
            StringBuilder sb = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n");
            synchronized (x.segs) {
                List<Seg> l = x.segs;
                int from = x.kind == Sess.LIVE ? Math.max(0, l.size() - 7) : 0, d = x.discs;
                double max = 6;
                for (Seg g : l) max = Math.max(max, g.sec);
                for (int i = 0; i < from; i++) if (l.get(i).disc) d++;
                sb.append("#EXT-X-TARGETDURATION:").append((int) Math.ceil(max)).append('\n');
                sb.append("#EXT-X-MEDIA-SEQUENCE:").append(l.isEmpty() ? 0 : l.get(from).n).append('\n');
                sb.append("#EXT-X-DISCONTINUITY-SEQUENCE:").append(d).append('\n');
                if (x.kind == Sess.REPLAY) sb.append("#EXT-X-START:TIME-OFFSET=0,PRECISE=YES\n");
                for (int i = from; i < l.size(); i++) {
                    Seg g = l.get(i);
                    if (g.disc) sb.append("#EXT-X-DISCONTINUITY\n");
                    sb.append(String.format(Locale.US, "#EXTINF:%.3f,\n%d.ts\n", g.sec, g.n));
                }
            }
            if (x.ended) sb.append("#EXT-X-ENDLIST\n");
            send(out, 200, "application/vnd.apple.mpegurl", sb.toString().getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (!p[3].matches("\\d{1,9}\\.ts")) {
            error(out, 404, "Not found");
            return;
        }
        File f = new File(x.dir, p[3]);
        int n = Integer.parseInt(p[3].substring(0, p[3].length() - 3));
        if (!f.isFile()) {
            error(out, 404, "Gone");
            return;
        }
        synchronized (x.segs) {
            x.served = Math.max(x.served, n);
        }
        long size = f.length(), a = 0, b = size - 1;
        boolean part = false;
        if (r.range != null && r.range.matches("bytes=\\d+-\\d*")) {
            String[] ab = r.range.substring(6).split("-");
            a = Long.parseLong(ab[0]);
            if (ab.length > 1 && !ab[1].isEmpty()) b = Math.min(b, Long.parseLong(ab[1]));
            part = a <= b;
            if (!part) {
                a = 0;
                b = size - 1;
            }
        }
        head(out, part ? 206 : 200, "video/mp2t", b - a + 1, "Accept-Ranges: bytes\r\nCache-Control: no-store\r\n"
                + (part ? "Content-Range: bytes " + a + "-" + b + "/" + size + "\r\n" : ""));
        try (FileInputStream in = new FileInputStream(f)) {
            long sk = 0;
            while (sk < a) sk += in.skip(a - sk);
            byte[] buf = new byte[1 << 16];
            long left = b - a + 1;
            int k;
            while (left > 0 && (k = in.read(buf, 0, (int) Math.min(buf.length, left))) > 0) {
                out.write(buf, 0, k);
                left -= k;
            }
        }
    }

    /** The stream as it comes, for players that read MPEG-TS themselves (HEVC channels). */
    private void raw(Req r, OutputStream out) throws Exception {
        Sess x = session(r.path.substring(5).replace(".ts", ""));
        if (x == null || x.kind != Sess.RAW) {
            error(out, 404, "Ended");
            return;
        }
        x.hit = Long.MAX_VALUE / 2;  // lives as long as this request
        try {
            HttpURLConnection c = open(x, null, x.ua);
            if (c.getResponseCode() >= 400) {
                error(out, 502, "The provider refused the stream.");
                return;
            }
            head(out, 200, "video/mp2t", -1, "Cache-Control: no-store\r\n");
            InputStream in = c.getInputStream();
            byte[] buf = new byte[1 << 15];
            int n;
            while (!x.stop && (n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } finally {
            end(x, null);
        }
    }

    private static final String[] AGENTS = {null, "VLC/3.0.20 LibVLC/3.0.20", "IPTVSmartersPlayer", "okhttp/4.12.0"};

    private void vod(Req r, OutputStream out) throws Exception {
        Sess x = session(r.path.substring(5).replace(".mp4", ""));
        if (x == null || x.stop || x.kind != Sess.VOD) {
            error(out, 404, x != null && x.error != null ? x.error : "Ended");
            return;
        }
        x.hit = SystemClock.uptimeMillis();
        long my;
        synchronized (x) {
            my = ++x.reqNo;
            HttpURLConnection old = x.conn;
            if (old != null && single(app, x.prov)) {
                old.disconnect();
                SystemClock.sleep(300);
            }
        }
        HttpURLConnection c = null;
        int code = 0;
        for (int i = 0; i < AGENTS.length; i++) {
            c = open(x, r.range, i == 0 ? x.ua : AGENTS[i]);
            code = c.getResponseCode();
            if (code != 401 && code != 403) {
                if (i > 0) x.ua = AGENTS[i];
                break;
            }
            c.disconnect();
        }
        if (c == null || code >= 400) {
            if (c != null) c.disconnect();
            error(out, code == 416 ? 416 : 502, "The provider answered HTTP " + code);
            return;
        }
        String len = c.getHeaderField("Content-Length"), cr = c.getHeaderField("Content-Range");
        head(out, code, "video/mp4", -1, "Accept-Ranges: bytes\r\n" + (len != null && len.matches("\\d+") ? "Content-Length: " + len + "\r\n" : "")
                + (cr != null && cr.matches("[A-Za-z0-9 */-]+") ? "Content-Range: " + cr + "\r\n" : ""));
        try {
            if ("HEAD".equals(r.method)) return;
            InputStream in = c.getInputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while (!x.stop && (my == x.reqNo || !single(app, x.prov)) && (n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                x.hit = SystemClock.uptimeMillis();
            }
        } finally {
            c.disconnect();
        }
    }
}

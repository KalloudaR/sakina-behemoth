package com.kj.glassiptv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Holds the channel list, groups, favourites and guide; loads them in the background and caches to disk. */
final class Repo {
    interface Listener {
        default void onChannels() {}

        default void onEpg() {}

        default void onStatus(String msg, boolean error) {}
    }

    static final String G_FAV = "★ Favorites", G_RECENT = "Recently watched", G_ALL = "All channels";
    private static final long HOUR = 3_600_000L;
    private static final int CACHE_VERSION = 2;
    static final int ARCHIVE_DAYS_SHOWN = 3;

    private static Repo inst;

    static synchronized Repo get(Context c) {
        if (inst == null) inst = new Repo(c.getApplicationContext());
        return inst;
    }

    private final Context app;
    private volatile SharedPreferences sp;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Low priority so parsing a big guide never competes with video decoding and the UI.
    private final ExecutorService bg = Executors.newSingleThreadExecutor(r -> new Thread(() -> {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        r.run();
    }, "repo-loader"));
    private final List<Listener> listeners = new ArrayList<>();

    /** One provider's channels and guide. The normal view shows one part, the combined view all of them. */
    private final class Part {
        final String id;
        final SharedPreferences sp;
        volatile List<Channel> channels = Collections.emptyList();
        volatile LinkedHashMap<String, List<Channel>> groups = new LinkedHashMap<>();
        volatile Epg epg = new Epg();
        volatile String epgUrl = "";
        String chSig = "";
        long chTime;

        Part(String id) {
            this.id = id;
            this.sp = Providers.prefs(app, id);
        }

        String type() {
            return sp.getString(Prefs.TYPE, "xtream");
        }

        String sig() {
            return type() + "|" + sp.getString(Prefs.SERVER, "") + "|" + sp.getString(Prefs.USER, "") + "|"
                    + sp.getString(Prefs.PASS, "") + "|" + sp.getString(Prefs.M3U, "") + "|"
                    + sp.getString(Prefs.FORMAT, "ts") + "|" + sp.getString(Prefs.EPG, "");
        }

        String epgSig() {
            return epgUrl + "|" + sp.getInt(Prefs.SHIFT, 0);
        }

        File file(String name) {
            return Providers.file(app, id, name);
        }

        void clear() {
            channels = Collections.emptyList();
            groups = new LinkedHashMap<>();
            epg = new Epg();
            epgUrl = "";
            chSig = "";
            chTime = 0;
        }
    }

    // Replaced as whole immutable snapshots by the background thread, read on the UI thread.
    volatile List<Channel> channels = Collections.emptyList();
    volatile LinkedHashMap<String, List<Channel>> groups = new LinkedHashMap<>();
    private volatile HashMap<String, Channel> byId = new HashMap<>();
    volatile Epg epg = new Epg();
    private volatile List<Part> parts = Collections.emptyList();
    private volatile boolean combined;

    private final LinkedHashSet<String> favs = new LinkedHashSet<>();
    private final ArrayList<String> recents = new ArrayList<>();
    private boolean started;
    /** Bumped when the provider changes, so loads still running for the old one are thrown away. */
    private volatile int gen;

    private Repo(Context app) {
        this.app = app;
        readConfig();
    }

    private void readConfig() {
        sp = Prefs.get(app);
        combined = Providers.combined(app);
        ArrayList<Part> l = new ArrayList<>();
        for (String id : Providers.activeIds(app)) l.add(new Part(id));
        parts = l;
        favs.clear();
        recents.clear();
        // Favourites stay with their provider; the combined view shows all of them.
        for (Part p : l) readIds(p, Prefs.FAVS, favs);
        for (String s : sp.getString(Prefs.RECENTS, "").split("\n")) {
            if (!s.isEmpty()) recents.add(combined ? s : Providers.scope(l.get(0).id, s));
        }
        if (combined && recents.isEmpty()) for (Part p : l) readIds(p, Prefs.RECENTS, recents);
    }

    private static void readIds(Part p, String key, java.util.Collection<String> out) {
        for (String s : p.sp.getString(key, "").split("\n")) if (!s.isEmpty()) out.add(Providers.scope(p.id, s));
    }

    /** Call on the UI thread after Providers.setActive/add/remove: forget everything and load the new provider. */
    void switchProvider() {
        gen++;
        readConfig();
        Vod.forget();
        channels = Collections.emptyList();
        groups = new LinkedHashMap<>();
        byId = new HashMap<>();
        epg = new Epg();
        started = false;
        start();
    }

    void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    // ------------------------------------------------------------------ config

    boolean configured() {
        for (Part p : parts) if (Providers.configured(p.sp)) return true;
        return false;
    }

    /** Channels loaded for one provider. */
    int count(String provider) {
        for (Part p : parts) if (p.id.equals(provider)) return p.channels.size();
        return 0;
    }

    boolean combined() {
        return combined;
    }

    // ------------------------------------------------------------------ queries (UI thread)

    Channel byId(String id) {
        if (id == null) return null;
        Channel c = byId.get(id);
        // Saved before ids named their provider.
        if (c == null && !combined) c = byId.get(Providers.scope(Providers.active(app), id));
        return c;
    }

    List<String> groupNames() {
        ArrayList<String> l = new ArrayList<>();
        l.add(G_FAV);
        l.add(G_RECENT);
        l.add(G_ALL);
        for (String g : groups.keySet()) if (!l.contains(g)) l.add(g);
        return l;
    }

    List<Channel> group(String g) {
        if (G_ALL.equals(g)) return channels;
        if (G_FAV.equals(g)) return resolve(favs);
        if (G_RECENT.equals(g)) return resolve(recents);
        List<Channel> l = groups.get(g);
        return l == null ? Collections.emptyList() : l;
    }

    private List<Channel> resolve(Iterable<String> ids) {
        ArrayList<Channel> l = new ArrayList<>();
        HashMap<String, Channel> m = byId;
        for (String id : ids) {
            Channel c = m.get(id);
            if (c != null) l.add(c);
        }
        return l;
    }

    boolean isFav(String id) {
        return favs.contains(id);
    }

    /** @return true if the channel is now a favourite. */
    boolean toggleFav(String id) {
        boolean added;
        if (favs.contains(id)) {
            favs.remove(id);
            added = false;
        } else {
            favs.add(id);
            added = true;
        }
        String prov = Providers.owner(id);
        ArrayList<String> own = new ArrayList<>();
        for (String f : favs) if (Providers.owner(f).equals(prov)) own.add(f);
        Providers.prefs(app, prov).edit().putString(Prefs.FAVS, String.join("\n", own)).apply();
        return added;
    }

    void addRecent(String id) {
        recents.remove(id);
        recents.add(0, id);
        while (recents.size() > 30) recents.remove(recents.size() - 1);
        sp.edit().putString(Prefs.RECENTS, String.join("\n", recents)).apply();
    }

    // ------------------------------------------------------------------ loading

    /** First call loads the disk cache, then refreshes from the network if stale. */
    void start() {
        if (started) {
            bg.execute(this::refreshIfStale);
            return;
        }
        started = true;
        final int my = gen;
        bg.execute(() -> {
            if (my != gen) return;
            List<Part> ps = parts;
            boolean any = false;
            for (Part p : ps) any |= loadChannelCache(p);
            if (any) {
                publish(my);
                post(Listener::onChannels);
            }
            for (Part p : ps) {
                if (my != gen) return;
                Epg e = Epg.load(p.file("epg.bin"));
                if (e == null) continue;
                p.epg = e;
                publishEpg(my);
                post(Listener::onEpg);
            }
            refreshIfStale();
        });
    }

    /** After a provider's settings changed: drop its caches and load it fresh. */
    void reconfigure(String provider) {
        bg.execute(() -> {
            Part p = part(provider);
            if (p == null) return;
            //noinspection ResultOfMethodCallIgnored
            p.file("channels.bin").delete();
            //noinspection ResultOfMethodCallIgnored
            p.file("epg.bin").delete();
            p.clear();
            publish(gen);
            publishEpg(gen);
            if (loadChannelsNet(p)) loadEpgNet(p);
        });
    }

    private Part part(String provider) {
        for (Part p : parts) if (p.id.equals(provider)) return p;
        return null;
    }

    void reload() {
        bg.execute(() -> {
            ArrayList<Part> ok = new ArrayList<>();
            for (Part p : parts) if (loadChannelsNet(p)) ok.add(p);
            for (Part p : ok) loadEpgNet(p);
        });
    }

    private void refreshIfStale() {
        final int my = gen;
        long now = System.currentTimeMillis();
        ArrayList<Part> guides = new ArrayList<>();
        for (Part p : parts) {
            if (!Providers.configured(p.sp)) continue;
            boolean reloaded = false;
            if (p.channels.isEmpty() || !p.sig().equals(p.chSig) || now - p.chTime > 12 * HOUR) {
                if (!loadChannelsNet(p)) continue;
                reloaded = true;
            }
            Epg e = p.epg;
            if (reloaded || !p.epgSig().equals(e.sig) || now - e.loadedAt > 12 * HOUR) guides.add(p);
        }
        for (Part p : guides) {
            if (my != gen) return;
            loadEpgNet(p);
        }
    }

    /** "provider: " in the combined view, where messages need to say which provider they mean. */
    private String tag(Part p) {
        return combined ? Providers.name(app, p.id) + ": " : "";
    }

    private boolean loadChannelsNet(Part p) {
        final int my = gen;
        if (!parts.contains(p)) return false;
        status(tag(p) + "Updating channel list…", false);
        try {
            Http.threadAgent.set(Providers.agent(app, p.id));
            PlaylistLoader.Result r = "m3u".equals(p.type())
                    ? PlaylistLoader.m3u(p.sp.getString(Prefs.M3U, ""))
                    : PlaylistLoader.xtream(p.sp.getString(Prefs.SERVER, ""), p.sp.getString(Prefs.USER, ""),
                    p.sp.getString(Prefs.PASS, ""), p.sp.getString(Prefs.FORMAT, "ts"));
            if (my != gen) return false;  // the provider was switched meanwhile
            if (r.channels.isEmpty()) throw new Exception("The playlist has no live channels");
            String override = p.sp.getString(Prefs.EPG, "").trim();
            if (override.equalsIgnoreCase("none")) r.epgUrl = "";  // no TV guide on purpose
            else if (!override.isEmpty()) r.epgUrl = override;
            if (r.account != null) p.sp.edit().putString(Prefs.ACCOUNT, r.account).apply();
            p.sp.edit().putString(Prefs.SERVER_TZ, r.timezone == null ? "" : r.timezone)
                    .putInt(Prefs.MAX_CONNS, r.maxConnections).apply();
            apply(p, r.channels, new ArrayList<>(r.groups.keySet()), r.epgUrl, p.sig(), System.currentTimeMillis());
            saveChannelCache(p);
            publish(my);
            post(Listener::onChannels);
            status(tag(p) + r.channels.size() + " channels loaded", false);
            return true;
        } catch (Throwable t) {
            if (my == gen) status(tag(p) + "Channel list update failed: " + msg(t), true);
            return false;
        }
    }

    private void loadEpgNet(Part p) {
        String url = p.epgUrl;
        final int my = gen;
        if (url == null || url.isEmpty() || !parts.contains(p)) return;
        status(tag(p) + "Loading TV guide…", false);
        List<Channel> chans = p.channels;
        HashSet<String> wanted = new HashSet<>(), archived = new HashSet<>();
        int maxDays = 0;
        for (Channel c : chans) {
            wanted.add(c.epgKey);
            wanted.add(c.nameKey);
            if (c.archiveDays > 0) {
                archived.add(c.epgKey);
                archived.add(c.nameKey);
                maxDays = Math.max(maxDays, c.archiveDays);
            }
        }
        long now = System.currentTimeMillis();
        long shift = p.sp.getInt(Prefs.SHIFT, 0) * HOUR;
        Http.threadAgent.set(Providers.agent(app, p.id));
        try (InputStream in = Http.open(url)) {
            // 2 h back / 30 h ahead keeps a 2,000-channel guide small enough that parsing it does not
            // starve the stick's memory (GC pauses made the picture and menus stutter during loading).
            // Channels with catch-up keep up to 3 days of past programmes so recordings can be picked.
            long archiveFrom = now - Math.min(maxDays, ARCHIVE_DAYS_SHOWN) * 24 * HOUR;
            Epg e = Epg.parse(in, wanted, archived, now - 2 * HOUR, archiveFrom, now + 30 * HOUR, shift);
            e.keepOnly(chans);
            e.loadedAt = now;
            e.sig = p.epgSig();
            if (my != gen) return;  // the provider was switched meanwhile
            p.epg = e;
            publishEpg(my);
            post(Listener::onEpg);
            status(tag(p) + (e.map.isEmpty() ? "the provider's TV guide has no programmes" : "TV guide loaded for " + e.map.size() + " channels"), false);
            try {
                e.save(p.file("epg.bin"));
            } catch (Exception ignored) {
                // cache is an optimisation only
            }
        } catch (Throwable t) {
            if (my == gen) status(tag(p) + "TV guide failed to load: " + msg(t), true);
        }
    }

    /** Puts a freshly loaded list into its part, with ids that name the provider. */
    private void apply(Part p, List<Channel> list, List<String> groupOrder, String eUrl, String sig, long time) {
        LinkedHashMap<String, List<Channel>> g = new LinkedHashMap<>();
        for (String n : groupOrder) g.put(n, new ArrayList<>());
        ArrayList<Channel> l = new ArrayList<>(list.size());
        for (Channel c : list) {
            String id = Providers.scope(p.id, c.id);
            if (!id.equals(c.id)) c = c.as(id, c.number);
            l.add(c);
            List<Channel> gl = g.get(c.group);
            if (gl == null) g.put(c.group, gl = new ArrayList<>());
            gl.add(c);
        }
        p.epgUrl = eUrl == null ? "" : eUrl;
        p.chSig = sig;
        p.chTime = time;
        p.groups = g;
        p.channels = Collections.unmodifiableList(l);
    }

    /** Builds what the screens show from the loaded parts. */
    private void publish(int my) {
        List<Part> ps = parts;
        if (!combined) {
            Part p = ps.get(0);
            HashMap<String, Channel> m = new HashMap<>();
            for (Channel c : p.channels) m.put(c.id, c);
            if (my != gen) return;
            byId = m;
            groups = p.groups;
            channels = p.channels;
            return;
        }
        ArrayList<Channel> all = new ArrayList<>();
        HashMap<String, Channel> m = new HashMap<>();
        LinkedHashMap<String, List<Channel>> g = new LinkedHashMap<>();
        for (Part p : ps) if (!p.channels.isEmpty()) g.put(onlyGroup(p.id), new ArrayList<>());
        for (Part p : ps) {
            int offset = all.size();
            for (Channel c : p.channels) {
                // Numbers run on, so every channel can still be reached by its number.
                Channel x = offset == 0 ? c : c.as(c.id, offset + c.number);
                all.add(x);
                m.put(x.id, x);
            }
            List<Channel> only = g.get(onlyGroup(p.id));
            if (only != null) only.addAll(all.subList(offset, all.size()));
            for (java.util.Map.Entry<String, List<Channel>> e : p.groups.entrySet()) {
                // A category both providers have (same name) becomes one.
                List<Channel> gl = g.get(e.getKey());
                if (gl == null) g.put(e.getKey(), gl = new ArrayList<>());
                for (Channel c : e.getValue()) gl.add(m.get(c.id));
            }
        }
        if (my != gen) return;
        byId = m;
        groups = g;
        channels = Collections.unmodifiableList(all);
    }

    private String onlyGroup(String provider) {
        return "◆ " + Providers.name(app, provider);
    }

    private void publishEpg(int my) {
        Epg e;
        if (combined) {
            HashMap<String, Epg> m = new HashMap<>();
            for (Part p : parts) m.put(p.id, p.epg);
            e = Epg.combined(m);
        } else e = parts.get(0).epg;
        if (my == gen) epg = e;
    }

    private void saveChannelCache(Part p) {
        File f = p.file("channels.bin");
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f), 1 << 16))) {
            o.writeInt(CACHE_VERSION);
            o.writeLong(p.chTime);
            o.writeUTF(p.chSig);
            o.writeUTF(p.epgUrl);
            List<String> gn = new ArrayList<>(p.groups.keySet());
            o.writeInt(gn.size());
            for (String s : gn) o.writeUTF(s);
            List<Channel> l = p.channels;
            o.writeInt(l.size());
            for (Channel c : l) {
                o.writeUTF(c.id);
                o.writeInt(c.number);
                o.writeUTF(c.name);
                o.writeUTF(c.logo);
                o.writeUTF(c.group);
                o.writeUTF(c.url);
                o.writeUTF(c.epgId);
                o.writeInt(c.archiveDays);
                o.writeUTF(c.streamId);
            }
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private boolean loadChannelCache(Part p) {
        File f = p.file("channels.bin");
        if (!f.exists()) return false;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 1 << 16))) {
            if (in.readInt() != CACHE_VERSION) return false;
            long time = in.readLong();
            String sig = in.readUTF();
            String eUrl = in.readUTF();
            ArrayList<String> order = new ArrayList<>();
            int ng = in.readInt();
            for (int i = 0; i < ng; i++) order.add(in.readUTF());
            int n = in.readInt();
            ArrayList<Channel> list = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                list.add(new Channel(in.readUTF(), in.readInt(), in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF(),
                        in.readUTF(), in.readInt(), in.readUTF()));
            }
            if (list.isEmpty()) return false;
            apply(p, list, order, eUrl, sig, time);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Asks an Xtream provider how many of the plan's connections are in use: {active, max}, or null. */
    void checkConnections(String provider, java.util.function.BiConsumer<Integer, Integer> cb) {
        final SharedPreferences sp = Providers.prefs(app, provider);
        if (!"xtream".equals(sp.getString(Prefs.TYPE, "xtream"))) return;
        new Thread(() -> {
            try {
                String base = PlaylistLoader.xtBase(sp.getString(Prefs.SERVER, ""));
                String url = base + "/player_api.php?username=" + PlaylistLoader.enc(sp.getString(Prefs.USER, ""))
                        + "&password=" + PlaylistLoader.enc(sp.getString(Prefs.PASS, ""));
                org.json.JSONObject ui = new org.json.JSONObject(Http.text(url)).optJSONObject("user_info");
                if (ui == null) return;
                int active = ui.optInt("active_cons", -1), max = ui.optInt("max_connections", -1);
                main.post(() -> cb.accept(active, max));
            } catch (Exception ignored) {
                // diagnostics only
            }
        }, "conn-check").start();
    }

    // ------------------------------------------------------------------ notify

    private interface Call {
        void on(Listener l);
    }

    private void post(Call c) {
        main.post(() -> {
            for (Listener l : new ArrayList<>(listeners)) c.on(l);
        });
    }

    private void status(String msg, boolean error) {
        post(l -> l.onStatus(msg, error));
    }

    private static String msg(Throwable t) {
        if (t instanceof OutOfMemoryError) return "not enough memory (the guide file is very large)";
        if (t instanceof java.net.UnknownHostException) return "server not found – check the address and your internet";
        if (t instanceof java.net.SocketTimeoutException) return "the server took too long to answer";
        if (t instanceof java.net.ConnectException) return "could not connect to the server";
        String m = t.getMessage();
        return m == null || m.isEmpty() ? t.getClass().getSimpleName() : m;
    }
}

package com.kj.glassiptv;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Several IPTV providers side by side. Each one has its own settings, favourites, channel list and guide
 * cache. Either one is active, or all of them at once ({@link #ALL}). The first provider keeps the original file names, so nothing had to move
 * when this was added.
 */
final class Providers {
    static final String FIRST = "p1";
    /** Pseudo provider: every provider's channels, movies and series in one list. */
    static final String ALL = "all";
    static final String ALL_NAME = "All together";

    static final class P {
        final String id;
        String name;

        P(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    private static String activeCache;

    private Providers() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("providers", Context.MODE_PRIVATE);
    }

    static synchronized String active(Context c) {
        if (activeCache == null) activeCache = sp(c).getString("active", FIRST);
        return activeCache;
    }

    static boolean combined(Context c) {
        return ALL.equals(active(c));
    }

    /** The providers whose content is shown now: the active one, or every filled-in one in the combined view. */
    static List<String> activeIds(Context c) {
        List<String> l = new ArrayList<>();
        if (!combined(c)) {
            l.add(active(c));
            return l;
        }
        for (P p : list(c)) if (configured(prefs(c, p.id))) l.add(p.id);
        return l;
    }

    static boolean configured(SharedPreferences sp) {
        if ("m3u".equals(sp.getString(Prefs.TYPE, "xtream"))) return !sp.getString(Prefs.M3U, "").trim().isEmpty();
        return !sp.getString(Prefs.SERVER, "").trim().isEmpty() && !sp.getString(Prefs.USER, "").isEmpty()
                && !sp.getString(Prefs.PASS, "").isEmpty();
    }

    static String agent(Context c, String id) {
        String u = prefs(c, id).getString(Prefs.UA, "").trim();
        return u.isEmpty() ? Prefs.DEFAULT_UA : u;
    }

    static String name(Context c, String id) {
        if (ALL.equals(id)) return ALL_NAME;
        for (P p : list(c)) if (p.id.equals(id)) return p.name;
        return "Provider";
    }

    // Ids of channels, movies, series and episodes name their provider ("p2:x123"). The first provider's
    // carry no prefix, so favourites and resume positions saved before there were several still match.

    static String scope(String prov, String id) {
        return FIRST.equals(prov) || id.startsWith(prov + ":") ? id : prov + ":" + id;
    }

    static String owner(String id) {
        int i = id == null ? -1 : id.indexOf(':');
        if (i < 2 || id.charAt(0) != 'p') return FIRST;
        for (int k = 1; k < i; k++) if (!Character.isDigit(id.charAt(k))) return FIRST;
        return id.substring(0, i);
    }

    static String raw(String id) {
        return FIRST.equals(owner(id)) ? id : id.substring(id.indexOf(':') + 1);
    }

    /** Settings of one provider (login, favourites, account details…). */
    static SharedPreferences prefs(Context c, String id) {
        return c.getApplicationContext().getSharedPreferences(FIRST.equals(id) ? "iptv" : "iptv_" + id, Context.MODE_PRIVATE);
    }

    /** A per-provider file in the app's private folder, e.g. channels.bin → channels_p2.bin. */
    static File file(Context c, String id, String name) {
        return new File(c.getApplicationContext().getFilesDir(), fileName(id, name));
    }

    static String fileName(String id, String name) {
        if (FIRST.equals(id)) return name;
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name + "_" + id : name.substring(0, dot) + "_" + id + name.substring(dot);
    }

    static synchronized List<P> list(Context c) {
        List<P> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(c).getString("list", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                l.add(new P(o.getString("id"), o.optString("name")));
            }
        } catch (Exception ignored) {
            // rebuilt below
        }
        if (l.isEmpty()) {
            // Before multi-provider support there was just the one: it becomes provider 1.
            l.add(new P(FIRST, guessName(prefs(c, FIRST))));
            save(c, l);
        }
        for (P p : l) if (p.name == null || p.name.isEmpty()) p.name = guessName(prefs(c, p.id));
        return l;
    }

    private static void save(Context c, List<P> l) {
        JSONArray a = new JSONArray();
        for (P p : l) {
            try {
                a.put(new JSONObject().put("id", p.id).put("name", p.name == null ? "" : p.name));
            } catch (Exception ignored) {
                // skip
            }
        }
        sp(c).edit().putString("list", a.toString()).apply();
    }

    static String activeName(Context c) {
        return name(c, active(c));
    }

    static int count(Context c) {
        return list(c).size();
    }

    /** "echtirak.com", "tv4.life"… from the server or playlist address. */
    static String guessName(SharedPreferences sp) {
        String u = "m3u".equals(sp.getString(Prefs.TYPE, "xtream")) ? sp.getString(Prefs.M3U, "") : sp.getString(Prefs.SERVER, "");
        u = u.trim();
        if (u.isEmpty()) return "New provider";
        if (u.startsWith(PlaylistLoader.FILE_PREFIX)) return "Uploaded playlist";
        try {
            String h = new URL(u.contains("://") ? u : "http://" + u).getHost();
            if (h.startsWith("www.")) h = h.substring(4);
            return h.isEmpty() ? "Provider" : h;
        } catch (Exception e) {
            return "Provider";
        }
    }

    /** After a provider's login changed: name it after its server. */
    static void refreshName(Context c, String id) {
        List<P> l = list(c);
        for (P p : l) if (p.id.equals(id)) p.name = guessName(prefs(c, id));
        save(c, l);
    }

    static synchronized void setActive(Context c, String id) {
        activeCache = id;
        sp(c).edit().putString("active", id).commit();
    }

    /** A new, empty provider; becomes the active one. */
    static String add(Context c) {
        boolean wasAll = combined(c);
        List<P> l = list(c);
        int n = 2;
        while (true) {
            boolean used = false;
            for (P p : l) if (p.id.equals("p" + n)) used = true;
            if (!used) break;
            n++;
        }
        String id = "p" + n;
        prefs(c, id).edit().clear().commit();
        l.add(new P(id, "New provider"));
        save(c, l);
        setActive(c, id);
        sp(c).edit().putBoolean("back_to_all", wasAll).apply();
        return id;
    }

    /** A provider was added from the combined view and is filled in now: go back to the combined view. */
    static boolean returnToAll(Context c) {
        if (!sp(c).getBoolean("back_to_all", false)) return false;
        sp(c).edit().remove("back_to_all").apply();
        setActive(c, ALL);
        return true;
    }

    /** Deletes a provider with its settings and caches; switches to another if it was active. */
    static void remove(Context c, String id) {
        List<P> l = list(c);
        if (l.size() <= 1) return;
        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).id.equals(id)) l.remove(i);
        save(c, l);
        prefs(c, id).edit().clear().commit();
        for (String f : new String[]{"channels.bin", "epg.bin", "playlist.m3u"}) {
            //noinspection ResultOfMethodCallIgnored
            new File(c.getApplicationContext().getFilesDir(), fileName(id, f)).delete();
        }
        boolean back = sp(c).getBoolean("back_to_all", false);
        sp(c).edit().remove("back_to_all").apply();
        if (id.equals(active(c))) setActive(c, back && l.size() > 1 ? ALL : l.get(0).id);
        else if (combined(c) && l.size() < 2) setActive(c, l.get(0).id);
    }
}

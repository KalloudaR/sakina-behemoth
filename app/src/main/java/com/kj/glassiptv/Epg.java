package com.kj.glassiptv;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** The TV guide: programmes per channel key, sorted and non-overlapping. */
final class Epg {
    private static final int VERSION = 1;
    private static final long MIN = 60_000L;

    final HashMap<String, Programme[]> map = new HashMap<>();
    long loadedAt;
    String sig = "";
    /** Combined view: one guide per provider instead of an own map. */
    private HashMap<String, Epg> parts;

    static Epg combined(HashMap<String, Epg> parts) {
        Epg e = new Epg();
        e.parts = parts;
        return e;
    }

    Programme[] get(Channel c) {
        if (c == null) return null;
        Epg e = parts == null ? this : parts.get(c.prov);
        if (e == null) return null;
        Programme[] p = e.map.get(c.epgKey);
        return p != null ? p : e.map.get(c.nameKey);
    }

    /** Drops what no channel will show: name matches of channels whose tvg-id matched too. */
    void keepOnly(java.util.List<Channel> chans) {
        HashSet<String> used = new HashSet<>();
        for (Channel c : chans) used.add(map.containsKey(c.epgKey) ? c.epgKey : c.nameKey);
        map.keySet().retainAll(used);
    }

    /** Index of the last programme starting at or before t, or -1. */
    static int indexAt(Programme[] a, long t) {
        int lo = 0, hi = a.length - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (a[mid].start <= t) {
                ans = mid;
                lo = mid + 1;
            } else hi = mid - 1;
        }
        return ans;
    }

    Programme now(Channel c, long t) {
        Programme[] a = get(c);
        if (a == null) return null;
        int i = indexAt(a, t);
        return i >= 0 && a[i].stop > t ? a[i] : null;
    }

    Programme next(Channel c, long t) {
        Programme[] a = get(c);
        if (a == null) return null;
        int j = indexAt(a, t) + 1;
        return j < a.length ? a[j] : null;
    }

    // ---- name matching for playlists without tvg-id ----

    private static final Pattern BRACKETS = Pattern.compile("\\[[^\\]]*\\]|\\([^)]*\\)");
    private static final Pattern PREFIX = Pattern.compile("^[a-z]{2,3}\\s*[:|]\\s*");
    private static final Pattern NON_ALNUM = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern QUALITY = Pattern.compile("(fhd|uhd|hd|sd|4k|hevc|h265)$");

    static String norm(String s) {
        if (s == null) return "";
        String x = s.toLowerCase(Locale.ROOT);
        x = BRACKETS.matcher(x).replaceAll(" ");
        x = PREFIX.matcher(x.trim()).replaceAll("");
        x = NON_ALNUM.matcher(x).replaceAll("");
        x = QUALITY.matcher(x).replaceAll("");
        return x;
    }

    // ---- XMLTV parsing ----

    /**
     * Streams an XMLTV document, keeping only programmes for channels in {@code wanted}
     * that overlap [from, to]. shift (ms) is added to every time (the "EPG time shift" setting).
     */
    static Epg parse(InputStream in, Set<String> wanted, Set<String> archived, long from, long archiveFrom, long to, long shift) throws Exception {
        XmlPullParser xp = Xml.newPullParser();
        try {
            xp.setFeature("http://xmlpull.org/v1/doc/features.html#relaxed", true);
        } catch (Exception ignored) {
            // parser without relaxed mode: strict parsing still works for well-formed guides
        }
        xp.setInput(in, null);
        HashMap<String, String> alias = new HashMap<>();
        HashMap<String, ArrayList<Programme>> tmp = new HashMap<>();

        int seen = 0;
        try {
        int ev = xp.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String n = xp.getName();
                if ("programme".equals(n)) {
                    seen++;
                    String ch = xp.getAttributeValue(null, "channel");
                    String key = null;
                    if (ch != null) {
                        String lc = ch.trim().toLowerCase(Locale.ROOT);
                        key = alias.get(lc);
                        if (key == null && wanted.contains(lc)) key = lc;
                    }
                    long s = parseTime(xp.getAttributeValue(null, "start"));
                    long e = parseTime(xp.getAttributeValue(null, "stop"));
                    long oldest = key != null && archived.contains(key) ? Math.min(from, archiveFrom) : from;
                    if (key == null || s == 0 || (e != 0 && e + shift < oldest) || s + shift > to) {
                        skip(xp);
                    } else {
                        String[] td = readProg(xp);
                        ArrayList<Programme> l = tmp.get(key);
                        if (l == null) tmp.put(key, l = new ArrayList<>());
                        l.add(new Programme(s + shift, e == 0 ? 0 : e + shift, td[0], td[1]));
                    }
                } else if ("channel".equals(n)) {
                    String id = xp.getAttributeValue(null, "id");
                    String lc = id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
                    boolean direct = wanted.contains(lc);
                    if (direct) alias.put(lc, lc);
                    int depth = xp.getDepth();
                    while (true) {
                        int e = xp.next();
                        if (e == XmlPullParser.END_DOCUMENT || (e == XmlPullParser.END_TAG && xp.getDepth() == depth)) break;
                        if (!direct && e == XmlPullParser.START_TAG && "display-name".equals(xp.getName()) && !alias.containsKey(lc)) {
                            String k = "name:" + norm(text(xp));
                            if (wanted.contains(k)) alias.put(lc, k);
                        }
                    }
                }
            }
            ev = xp.next();
        }
        } catch (org.xmlpull.v1.XmlPullParserException e) {
            // Some providers' guides break off or contain junk halfway: keep what came before it.
            android.util.Log.w("GlassIPTV", "guide is broken after " + seen + " programmes of " + tmp.size() + " channels, line " + xp.getLineNumber());
        }

        Epg out = new Epg();
        for (Map.Entry<String, ArrayList<Programme>> en : tmp.entrySet()) {
            ArrayList<Programme> l = en.getValue();
            Collections.sort(l, (a, b) -> Long.compare(a.start, b.start));
            ArrayList<Programme> o = new ArrayList<>(l.size());
            for (int i = 0; i < l.size(); i++) {
                Programme p = l.get(i);
                if (!o.isEmpty() && o.get(o.size() - 1).start == p.start) continue;
                if (p.stop <= p.start) {
                    long ns = i + 1 < l.size() ? l.get(i + 1).start : 0;
                    p.stop = ns > p.start ? ns : p.start + 30 * MIN;
                }
                o.add(p);
            }
            for (int i = 1; i < o.size(); i++) {
                if (o.get(i - 1).stop > o.get(i).start) o.get(i - 1).stop = o.get(i).start;
            }
            out.map.put(en.getKey(), o.toArray(new Programme[0]));
        }
        return out;
    }

    private static void skip(XmlPullParser xp) throws Exception {
        int depth = xp.getDepth();
        while (true) {
            int e = xp.next();
            if (e == XmlPullParser.END_DOCUMENT) return;
            if (e == XmlPullParser.END_TAG && xp.getDepth() == depth) return;
        }
    }

    private static String text(XmlPullParser xp) throws Exception {
        int depth = xp.getDepth();
        StringBuilder sb = new StringBuilder();
        while (true) {
            int e = xp.next();
            if (e == XmlPullParser.TEXT) sb.append(xp.getText());
            else if (e == XmlPullParser.END_DOCUMENT) break;
            else if (e == XmlPullParser.END_TAG && xp.getDepth() == depth) break;
        }
        return sb.toString().trim();
    }

    private static String[] readProg(XmlPullParser xp) throws Exception {
        int depth = xp.getDepth();
        String t = null, d = null;
        while (true) {
            int e = xp.next();
            if (e == XmlPullParser.END_DOCUMENT) break;
            if (e == XmlPullParser.END_TAG && xp.getDepth() == depth) break;
            if (e == XmlPullParser.START_TAG && xp.getDepth() == depth + 1) {
                String n = xp.getName();
                if ("title".equals(n)) {
                    String v = text(xp);
                    if (t == null) t = v;
                } else if ("desc".equals(n)) {
                    String v = text(xp);
                    if (d == null) d = v;
                }
            }
        }
        return new String[]{cap(t, 160), cap(d, 320)};
    }

    private static String cap(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }

    /** XMLTV time "20261201183000 +0000" (offset optional) to epoch ms; 0 if unreadable. */
    static long parseTime(String s) {
        if (s == null) return 0;
        s = s.trim();
        if (s.length() < 12) return 0;
        try {
            int y = Integer.parseInt(s.substring(0, 4));
            int mo = Integer.parseInt(s.substring(4, 6));
            int d = Integer.parseInt(s.substring(6, 8));
            int h = Integer.parseInt(s.substring(8, 10));
            int mi = Integer.parseInt(s.substring(10, 12));
            int se = 0;
            int rest = 12;
            if (s.length() >= 14 && Character.isDigit(s.charAt(12)) && Character.isDigit(s.charAt(13))) {
                se = Integer.parseInt(s.substring(12, 14));
                rest = 14;
            }
            long t = (((daysFromCivil(y, mo, d) * 24 + h) * 60 + mi) * 60 + se) * 1000L;
            String off = s.substring(rest).trim();
            if (off.length() >= 5 && (off.charAt(0) == '+' || off.charAt(0) == '-')) {
                int sign = off.charAt(0) == '-' ? -1 : 1;
                int oh = Integer.parseInt(off.substring(1, 3));
                int om = Integer.parseInt(off.substring(3, 5));
                t -= sign * (oh * 60L + om) * MIN;
            }
            return t;
        } catch (Exception e) {
            return 0;
        }
    }

    private static long daysFromCivil(int y, int m, int d) {
        y -= m <= 2 ? 1 : 0;
        long era = (y >= 0 ? y : y - 399) / 400;
        long yoe = y - era * 400;
        long doy = (153L * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
        long doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097 + doe - 719468;
    }

    // ---- compact cache so the guide is instant on the next start ----

    void save(File f) throws IOException {
        File tmpf = new File(f.getPath() + ".tmp");
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmpf), 1 << 16))) {
            o.writeInt(VERSION);
            o.writeLong(loadedAt);
            o.writeUTF(sig);
            o.writeInt(map.size());
            for (Map.Entry<String, Programme[]> e : map.entrySet()) {
                o.writeUTF(e.getKey());
                o.writeInt(e.getValue().length);
                for (Programme p : e.getValue()) {
                    o.writeLong(p.start);
                    o.writeLong(p.stop);
                    o.writeUTF(p.title);
                    o.writeUTF(p.desc);
                }
            }
        }
        if (!tmpf.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            //noinspection ResultOfMethodCallIgnored
            tmpf.renameTo(f);
        }
    }

    static Epg load(File f) {
        if (!f.exists()) return null;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 1 << 16))) {
            if (in.readInt() != VERSION) return null;
            Epg e = new Epg();
            e.loadedAt = in.readLong();
            e.sig = in.readUTF();
            int n = in.readInt();
            for (int i = 0; i < n; i++) {
                String k = in.readUTF();
                int m = in.readInt();
                Programme[] a = new Programme[m];
                for (int j = 0; j < m; j++) a[j] = new Programme(in.readLong(), in.readLong(), in.readUTF(), in.readUTF());
                e.map.put(k, a);
            }
            return e;
        } catch (Exception ex) {
            return null;
        }
    }
}

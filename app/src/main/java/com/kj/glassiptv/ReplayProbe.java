package com.kj.glassiptv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Tries a catch-up link the way the player would and reports what the provider sends back.
 * Logs hosts, status codes and the start of the data only — the login is masked.
 */
final class ReplayProbe {
    static final int NONE = 0, TS = 1, HLS = 2;
    private static final String TAG = "GlassIPTV";

    private ReplayProbe() {}

    static int probe(Context c, String provider, int style, String url, String ua) {
        return probe(c, provider, style, url, ua, new java.util.HashSet<>());
    }

    /** @param dead recording servers that did not answer; skipped, and added to. */
    static int probe(Context c, String provider, int style, String url, String ua, java.util.Set<String> dead) {
        SharedPreferences sp = Providers.prefs(c, provider);
        String user = sp.getString(Prefs.USER, ""), pass = sp.getString(Prefs.PASS, "");
        HttpURLConnection conn = null;
        String host = "";
        long t0 = SystemClock.uptimeMillis();
        try {
            String cur = url;
            int code = 0;
            for (int hop = 0; hop < 6; hop++) {
                host = new URL(cur).getHost();
                if (hop > 0 && dead.contains(host)) {
                    Log.w(TAG, "replay probe style " + style + ": " + host + " did not answer before, skipped");
                    return NONE;
                }
                conn = (HttpURLConnection) new URL(cur).openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(9000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", ua);
                code = conn.getResponseCode();
                URL u = new URL(cur);
                Log.w(TAG, "replay probe style " + style + " hop " + hop + ": " + u.getHost() + ":" + u.getPort()
                        + " path=" + mask(u.getPath(), user, pass) + " -> HTTP " + code + " in " + (SystemClock.uptimeMillis() - t0) + " ms");
                if (code >= 300 && code < 400) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null) return NONE;
                    cur = new URL(u, loc).toString();
                    continue;
                }
                break;
            }
            if (conn == null || code < 200 || code >= 300) return NONE;
            Log.w(TAG, "replay probe style " + style + ": type=" + conn.getContentType() + " length=" + conn.getHeaderField("Content-Length"));
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[64 * 1024];
            byte[] head = new byte[188 * 8];
            int headLen = 0;
            long got = 0, first = -1;
            long until = SystemClock.uptimeMillis() + 8000;
            while (SystemClock.uptimeMillis() < until && got < 1_500_000) {
                int n = in.read(buf);
                if (n < 0) break;
                if (first < 0) first = SystemClock.uptimeMillis() - t0;
                if (headLen < head.length) {
                    int k = Math.min(n, head.length - headLen);
                    System.arraycopy(buf, 0, head, headLen, k);
                    headLen += k;
                }
                got += n;
            }
            long secs = Math.max(1, SystemClock.uptimeMillis() - t0);
            String start = headLen == 0 ? "" : (tsSynced(head, headLen) ? "MPEG-TS packets" : mask(new String(head, 0, Math.min(headLen, 160), StandardCharsets.UTF_8)
                    .replaceAll("[^\\x20-\\x7E]", "."), user, pass));
            Log.w(TAG, "replay probe style " + style + ": " + got + " bytes, first byte after " + first + " ms, "
                    + (got * 8 / secs) + " kbit/s, starts with: " + start);
            if (got >= 188 * 50 && tsSynced(head, headLen)) return TS;
            String text = new String(head, 0, headLen, StandardCharsets.UTF_8);
            if (text.startsWith("#EXTM3U")) return HLS;
            return NONE;
        } catch (Exception e) {
            if (e instanceof java.io.IOException) dead.add(host);
            Log.w(TAG, "replay probe style " + style + " failed after " + (SystemClock.uptimeMillis() - t0) + " ms: "
                    + e.getClass().getSimpleName() + " " + mask(String.valueOf(e.getMessage()), sp.getString(Prefs.USER, ""), sp.getString(Prefs.PASS, "")));
            return NONE;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * MPEG-TS that may start mid-packet (this provider's recordings do): look for the 0x47 sync byte
     * repeating every 188 bytes from any offset within the first packet.
     */
    private static boolean tsSynced(byte[] b, int len) {
        for (int off = 0; off < 188 && off + 188 * 5 < len; off++) {
            boolean ok = true;
            for (int k = 0; k < 6 && ok; k++) ok = b[off + 188 * k] == 0x47;
            if (ok) return true;
        }
        return false;
    }

    private static String mask(String s, String user, String pass) {
        if (s == null) return "";
        if (!user.isEmpty()) s = s.replace(user, "<user>").replace(PlaylistLoader.enc(user), "<user>");
        if (!pass.isEmpty()) s = s.replace(pass, "<pass>").replace(PlaylistLoader.enc(pass), "<pass>");
        return s.replaceAll("(?i)(username|password)=[^&\\s]*", "$1=***");
    }
}

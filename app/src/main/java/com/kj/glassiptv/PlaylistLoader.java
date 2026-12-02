package com.kj.glassiptv;

import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class PlaylistLoader {
    static final class Result {
        final ArrayList<Channel> channels = new ArrayList<>();
        final LinkedHashMap<String, List<Channel>> groups = new LinkedHashMap<>();
        String epgUrl = "";
        String account;
        String timezone = "";
        int maxConnections;
    }

    private static final String UNCATEGORIZED = "Uncategorized";

    private PlaylistLoader() {}

    // ------------------------------------------------------------------ Xtream Codes

    static String xtBase(String server) {
        String s = server.trim();
        if (!s.matches("(?i)^https?://.*")) s = "http://" + s;
        int q = s.indexOf('?');
        if (q > 0) s = s.substring(0, q);
        s = s.replaceAll("(?i)/(player_api\\.php|get\\.php|xmltv\\.php|panel_api\\.php)/?$", "");
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /**
     * Recognises a provider "get.php?username=..&password=.." M3U link and returns
     * {server, username, password, format}, or null if it is a plain M3U URL.
     */
    static String[] parseXtreamLink(String url) {
        try {
            android.net.Uri uri = android.net.Uri.parse(url.trim());
            String path = uri.getPath();
            if (uri.getScheme() == null || path == null || !path.toLowerCase(Locale.ROOT).endsWith("/get.php")) return null;
            String u = uri.getQueryParameter("username"), p = uri.getQueryParameter("password");
            if (u == null || u.isEmpty() || p == null || p.isEmpty()) return null;
            String out = uri.getQueryParameter("output");
            String fmt = out != null && (out.equalsIgnoreCase("m3u8") || out.equalsIgnoreCase("hls")) ? "m3u8" : "ts";
            String server = uri.getScheme() + "://" + uri.getEncodedAuthority() + path.substring(0, path.length() - "/get.php".length());
            return new String[]{server, u, p, fmt};
        } catch (Exception e) {
            return null;
        }
    }

    static Result xtream(String server, String user, String pass, String format) throws Exception {
        String base = xtBase(server);
        String q = "username=" + enc(user) + "&password=" + enc(pass);
        String api = base + "/player_api.php?" + q;
        Result r = new Result();

        Object login;
        try {
            login = new JSONTokener(Http.text(api)).nextValue();
        } catch (org.json.JSONException e) {
            throw new IOException("That server did not answer like an Xtream Codes panel – check the server URL (include the :port)");
        }
        if (!(login instanceof JSONObject)) throw new IOException("Unexpected answer from the server – check the server URL");
        JSONObject ui = ((JSONObject) login).optJSONObject("user_info");
        if (ui == null) throw new IOException("Unexpected answer from the server – check the server URL");
        if (ui.optInt("auth", 0) != 1) throw new IOException("Login failed – check the username and password");
        String st = ui.optString("status", "");
        if (!st.isEmpty() && !"null".equals(st) && !"Active".equalsIgnoreCase(st)) throw new IOException("Your account status is: " + st);
        r.account = describeAccount(ui);
        r.maxConnections = ui.optInt("max_connections", 0);
        JSONObject si = ((JSONObject) login).optJSONObject("server_info");
        if (si != null) r.timezone = si.optString("timezone", "");

        LinkedHashMap<String, String> cats = new LinkedHashMap<>();
        try {
            Object co = new JSONTokener(Http.text(api + "&action=get_live_categories")).nextValue();
            if (co instanceof JSONArray) {
                JSONArray a = (JSONArray) co;
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o != null) cats.put(o.optString("category_id"), o.optString("category_name", UNCATEGORIZED).trim());
                }
            } else if (co instanceof JSONObject) {
                JSONObject o = (JSONObject) co;
                for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                    JSONObject c = o.optJSONObject(it.next());
                    if (c != null) cats.put(c.optString("category_id"), c.optString("category_name", UNCATEGORIZED).trim());
                }
            }
        } catch (Exception ignored) {
            // categories are cosmetic; channels still load into "Uncategorized"
        }
        LinkedHashMap<String, List<Channel>> groups = new LinkedHashMap<>();
        for (String name : cats.values()) if (!groups.containsKey(name)) groups.put(name, new ArrayList<>());

        String ext = "m3u8".equals(format) ? "m3u8" : "ts";
        String prefix = base + "/live/" + encPath(user) + "/" + encPath(pass) + "/";
        try (InputStream in = Http.open(api + "&action=get_live_streams");
             JsonReader jr = new JsonReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            jr.setLenient(true);
            if (jr.peek() != JsonToken.BEGIN_ARRAY) throw new IOException("The server returned no live channel list");
            jr.beginArray();
            int n = 0;
            while (jr.hasNext()) {
                if (jr.peek() != JsonToken.BEGIN_OBJECT) {
                    jr.skipValue();
                    continue;
                }
                String name = null, icon = null, epg = null, cat = null, sid = null, archive = null, archiveDur = null;
                jr.beginObject();
                while (jr.hasNext()) {
                    String k = jr.nextName();
                    switch (k) {
                        case "name": name = str(jr); break;
                        case "tv_archive": archive = str(jr); break;
                        case "tv_archive_duration": archiveDur = str(jr); break;
                        case "stream_icon": icon = str(jr); break;
                        case "epg_channel_id": epg = str(jr); break;
                        case "category_id": cat = str(jr); break;
                        case "stream_id": sid = str(jr); break;
                        default: jr.skipValue();
                    }
                }
                jr.endObject();
                if (sid == null || sid.isEmpty()) continue;
                String g = cat == null ? null : cats.get(cat);
                if (g == null || g.isEmpty()) g = UNCATEGORIZED;
                int days = 0;
                if ("1".equals(archive) || "true".equals(archive)) {
                    try {
                        days = Integer.parseInt(archiveDur == null ? "0" : archiveDur.trim());
                    } catch (NumberFormatException ignored) {
                        days = 1;
                    }
                    if (days <= 0) days = 1;
                }
                Channel c = new Channel("x" + sid, ++n, name, icon, g, prefix + sid + "." + ext, epg, days, sid);
                r.channels.add(c);
                List<Channel> gl = groups.get(g);
                if (gl == null) groups.put(g, gl = new ArrayList<>());
                gl.add(c);
            }
            jr.endArray();
        }
        for (Map.Entry<String, List<Channel>> e : groups.entrySet()) {
            if (!e.getValue().isEmpty()) r.groups.put(e.getKey(), e.getValue());
        }
        r.epgUrl = base + "/xmltv.php?" + q;
        return r;
    }

    private static String describeAccount(JSONObject ui) {
        StringBuilder sb = new StringBuilder();
        String st = ui.optString("status", "Active");
        sb.append("null".equals(st) || st.isEmpty() ? "Active" : st);
        String exp = ui.optString("exp_date", "");
        try {
            long e = Long.parseLong(exp.trim());
            if (e > 0) sb.append("  ·  expires ").append(new SimpleDateFormat("MMM d, yyyy", Locale.US).format(new Date(e * 1000)));
        } catch (Exception ignored) {
            sb.append("  ·  no expiry date");
        }
        String mc = ui.optString("max_connections", "");
        if (!mc.isEmpty() && !"null".equals(mc)) sb.append("  ·  ").append(mc).append("1".equals(mc) ? " connection" : " connections");
        return sb.toString();
    }

    static String str(JsonReader jr) throws IOException {
        JsonToken t = jr.peek();
        if (t == JsonToken.NULL) {
            jr.nextNull();
            return null;
        }
        if (t == JsonToken.STRING || t == JsonToken.NUMBER) return jr.nextString();
        if (t == JsonToken.BOOLEAN) return String.valueOf(jr.nextBoolean());
        jr.skipValue();
        return null;
    }

    static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    static String encPath(String s) {
        return enc(s).replace("+", "%20");
    }

    // ------------------------------------------------------------------ M3U

    private static final Pattern ATTR = Pattern.compile("([A-Za-z0-9_-]+)=\"([^\"]*)\"");

    /** Playlist "URL" for a file uploaded through the setup page. */
    static final String FILE_PREFIX = "file://";

    static Result m3u(String url) throws Exception {
        Result r = new Result();
        HashSet<String> ids = new HashSet<>();
        String u = url.trim();
        InputStream src;
        if (u.startsWith(FILE_PREFIX)) {
            File f = new File(u.substring(FILE_PREFIX.length()));
            if (!f.exists()) throw new IOException("The uploaded playlist file is gone – upload it again in Settings");
            src = new BufferedInputStream(new FileInputStream(f), 1 << 16);
        } else {
            src = Http.open(u);
        }
        try (BufferedReader br = new BufferedReader(new InputStreamReader(src, StandardCharsets.UTF_8), 1 << 16)) {
            String line, extinf = null, extgrp = null;
            boolean first = true;
            int n = 0;
            HashMap<String, String> at = new HashMap<>();
            while ((line = br.readLine()) != null) {
                if (first) {
                    if (line.startsWith("﻿")) line = line.substring(1);
                    first = false;
                }
                line = line.trim();
                if (line.isEmpty()) continue;
                if (line.startsWith("#EXTM3U")) {
                    attrs(line, at);
                    String e = at.get("url-tvg");
                    if (e == null || e.isEmpty()) e = at.get("x-tvg-url");
                    if (e != null && !e.isEmpty()) r.epgUrl = e.split(",")[0].trim();
                    continue;
                }
                if (line.startsWith("#EXTINF")) {
                    extinf = line;
                    extgrp = null;
                    continue;
                }
                if (line.startsWith("#EXTGRP:")) {
                    extgrp = line.substring(8).trim();
                    continue;
                }
                if (line.startsWith("#")) continue;

                String lower = line.toLowerCase(Locale.ROOT);
                if (lower.contains("/movie/") || lower.contains("/series/")) {
                    extinf = null;
                    continue;
                }
                String name, logo = "", group = "", epg = "";
                if (extinf != null) {
                    attrs(extinf, at);
                    name = extinfName(extinf);
                    if (name.isEmpty()) name = nz(at.get("tvg-name"));
                    logo = nz(at.get("tvg-logo"));
                    group = nz(at.get("group-title"));
                    epg = nz(at.get("tvg-id"));
                } else {
                    name = line;
                }
                if (group.isEmpty() && extgrp != null) group = extgrp;
                if (group.isEmpty()) group = UNCATEGORIZED;
                if (name.isEmpty()) name = "Channel " + (n + 1);
                String id = "m" + Integer.toHexString(line.hashCode()) + Integer.toHexString(name.hashCode());
                String uid = id;
                for (int k = 2; !ids.add(uid); k++) uid = id + "_" + k;
                Channel c = new Channel(uid, ++n, name, logo, group, line, epg);
                r.channels.add(c);
                List<Channel> gl = r.groups.get(group);
                if (gl == null) r.groups.put(group, gl = new ArrayList<>());
                gl.add(c);
                extinf = null;
            }
        }
        return r;
    }

    private static void attrs(String line, HashMap<String, String> out) {
        out.clear();
        Matcher m = ATTR.matcher(line);
        while (m.find()) out.put(m.group(1).toLowerCase(Locale.ROOT), m.group(2).trim());
    }

    /** Channel name = text after the first comma that is not inside a quoted attribute. */
    private static String extinfName(String l) {
        boolean q = false;
        for (int i = l.indexOf(':') + 1; i > 0 && i < l.length(); i++) {
            char ch = l.charAt(i);
            if (ch == '"') q = !q;
            else if (ch == ',' && !q) return l.substring(i + 1).trim();
        }
        return "";
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}

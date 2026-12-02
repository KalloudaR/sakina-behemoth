package com.kj.glassiptv;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.GZIPInputStream;

final class Http {
    static volatile String userAgent = Prefs.DEFAULT_UA;

    /** Agent for the current loader thread, so two providers loading side by side don't mix theirs up. */
    static final ThreadLocal<String> threadAgent = new ThreadLocal<>();

    private Http() {}

    /** Opens a URL, following redirects across http/https, and transparently un-gzips (.xml.gz guides too). */
    static InputStream open(String url) throws IOException {
        String cur = url;
        for (int hop = 0; hop < 8; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(60000);
            c.setInstanceFollowRedirects(false);
            String ta = threadAgent.get();
            c.setRequestProperty("User-Agent", ta != null ? ta : userAgent);
            c.setRequestProperty("Accept-Encoding", "gzip");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("Redirect without a location from " + host(cur));
                cur = new URL(new URL(cur), loc).toString();
                continue;
            }
            if (code >= 400) {
                c.disconnect();
                String why = (code == 401 || code == 403) ? " (login refused or this device is blocked)"
                        : code == 404 ? " (address not found – check the URL)" : "";
                throw new IOException(host(cur) + " answered HTTP " + code + why);
            }
            InputStream in = new BufferedInputStream(c.getInputStream(), 1 << 16);
            in.mark(4);
            int b1 = in.read(), b2 = in.read();
            in.reset();
            if (b1 == 0x1f && b2 == 0x8b) return new BufferedInputStream(new GZIPInputStream(in, 1 << 16), 1 << 16);
            return in;
        }
        throw new IOException("Too many redirects from " + host(url));
    }

    static String text(String url) throws IOException {
        try (InputStream in = open(url)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 15];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        }
    }

    /** Host only, so error messages never show the password that Xtream puts in URLs. */
    static String host(String url) {
        try {
            return new URL(url).getHost();
        } catch (Exception e) {
            return "The server";
        }
    }
}

package com.kj.glassiptv;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Tiny LAN-only web form, running only while the Settings screen is open, so the login can be typed
 * on a phone or computer instead of with the TV remote.
 */
final class SetupServer {
    static final int PORT = 8090;

    /** The TV's answer to a submission, shown on the phone instead of a blind "sent". */
    interface Reply {
        void done(boolean ok, String message);
    }

    interface Callback {
        void onSubmit(Map<String, String> form, Reply reply);

        void onUpload(File playlist, long bytes, Reply reply);
    }

    /** Runs the TV-side action on the UI thread and waits for its outcome (channel lists can take a while). */
    private String[] await(Consumer<Reply> action) {
        CountDownLatch latch = new CountDownLatch(1);
        String[] res = {"err", "The TV is still working on it – look at the TV screen."};
        main.post(() -> action.accept((ok, msg) -> {
            if (latch.getCount() == 0) return;
            res[0] = ok ? "ok" : "err";
            res[1] = msg;
            latch.countDown();
        }));
        try {
            latch.await(150, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return res;
    }

    static final long MAX_UPLOAD = 200L * 1024 * 1024;

    private final SharedPreferences sp, appSp;
    private final Callback cb;
    private File uploadDir;
    private String uploadName = "playlist.m3u", label = "";

    /** Where an uploaded M3U file is stored (app-private), named per provider. */
    SetupServer uploadsTo(File dir, String name) {
        uploadDir = dir;
        uploadName = name;
        return this;
    }

    /** Which provider the form edits, e.g. "tv4.life (2 of 2)". */
    SetupServer label(String l) {
        label = l;
        return this;
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile ServerSocket ss;
    private volatile boolean run;

    SetupServer(SharedPreferences sp, SharedPreferences appSp, Callback cb) {
        this.sp = sp;
        this.appSp = appSp;
        this.cb = cb;
    }

    void start() {
        run = true;
        Thread t = new Thread(() -> {
            try (ServerSocket s = new ServerSocket(PORT)) {
                ss = s;
                while (run) {
                    Socket c = s.accept();
                    handle(c);
                }
            } catch (IOException ignored) {
                // closed by stop(), or port busy
            }
        }, "setup-web");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        run = false;
        try {
            if (ss != null) ss.close();
        } catch (IOException ignored) {
            // already closed
        }
    }

    static String ip() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {
            // no network
        }
        return null;
    }

    private void handle(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(10000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            String req = readLine(in);
            if (req == null) return;
            int len = 0;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                    try {
                        len = Integer.parseInt(line.substring(15).trim());
                    } catch (NumberFormatException ignored) {
                        len = 0;
                    }
                }
            }
            String html;
            String[] parts = req.split(" ");
            String path = parts.length > 1 ? parts[1] : "/";
            if (req.startsWith("POST") && path.startsWith("/upload")) {
                String msg = receiveFile(in, len);
                byte[] out = msg.getBytes(StandardCharsets.UTF_8);
                OutputStream os = s.getOutputStream();
                os.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                        + out.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                os.write(out);
                os.flush();
                return;
            }
            if (req.startsWith("POST")) {
                byte[] body = new byte[Math.max(0, Math.min(len, 65536))];
                int off = 0;
                while (off < body.length) {
                    int n = in.read(body, off, body.length - off);
                    if (n < 0) break;
                    off += n;
                }
                Map<String, String> form = parse(new String(body, 0, off, StandardCharsets.UTF_8));
                String[] r = path.startsWith("/tmdb") ? saveTmdb(form.get("tmdb"))
                        : await(reply -> cb.onSubmit(form, reply));
                html = page("<p class=" + r[0] + ">" + esc(r[1]) + "</p>", "err".equals(r[0]));
            } else {
                html = page("", true);
            }
            byte[] out = html.getBytes(StandardCharsets.UTF_8);
            OutputStream os = s.getOutputStream();
            os.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nContent-Length: "
                    + out.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            os.write(out);
            os.flush();
        } catch (Exception ignored) {
            // client went away
        }
    }

    /** Checks the key with TMDB before saving it, so a typo shows up on the phone right away. */
    private String[] saveTmdb(String key) {
        String k = key == null ? "" : key.trim();
        if (k.isEmpty()) {
            appSp.edit().remove(Prefs.TMDB).apply();
            return new String[]{"ok", "TMDB key removed. Streaming search now shows only your IPTV library."};
        }
        String err = Streaming.checkKey(k);
        if (err != null) return new String[]{"err", err};
        appSp.edit().putString(Prefs.TMDB, k).apply();
        return new String[]{"ok", "TMDB key saved. On the TV open ☰ → Streaming apps and search for any movie or show."};
    }

    private String receiveFile(InputStream in, int len) {
        if (uploadDir == null) return "Upload is not available.";
        if (len <= 0) return "The file is empty.";
        if (len > MAX_UPLOAD) return "That file is too large (over 200 MB).";
        File tmp = new File(uploadDir, uploadName + ".part");
        File dst = new File(uploadDir, uploadName);
        long got = 0;
        byte[] head = new byte[64];
        int headLen = 0;
        try (FileOutputStream fo = new FileOutputStream(tmp)) {
            byte[] buf = new byte[1 << 16];
            while (got < len) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, len - got));
                if (n < 0) break;
                if (headLen < head.length) {
                    int c = Math.min(n, head.length - headLen);
                    System.arraycopy(buf, 0, head, headLen, c);
                    headLen += c;
                }
                fo.write(buf, 0, n);
                got += n;
            }
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return "Upload failed: " + e.getMessage();
        }
        if (got < len) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return "Upload was interrupted – please try again.";
        }
        String start = new String(head, 0, headLen, StandardCharsets.UTF_8).replace("﻿", "").trim();
        if (!start.startsWith("#EXTM3U") && !start.startsWith("#EXTINF") && !start.startsWith("http")) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return "That does not look like an M3U playlist (it should start with #EXTM3U).";
        }
        //noinspection ResultOfMethodCallIgnored
        dst.delete();
        if (!tmp.renameTo(dst)) return "Could not save the file on the TV.";
        final long size = got;
        String[] r = await(reply -> cb.onUpload(dst, size, reply));
        return "Uploaded (" + Math.max(1, size / 1024) + " KB). " + r[1];
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 8192) break;
        }
        if (c == -1 && b.size() == 0) return null;
        return b.toString("UTF-8");
    }

    private static Map<String, String> parse(String body) {
        HashMap<String, String> m = new HashMap<>();
        for (String kv : body.split("&")) {
            int i = kv.indexOf('=');
            if (i <= 0) continue;
            try {
                m.put(URLDecoder.decode(kv.substring(0, i), "UTF-8"), URLDecoder.decode(kv.substring(i + 1), "UTF-8"));
            } catch (Exception ignored) {
                // malformed pair
            }
        }
        return m;
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String page(String msg, boolean form) {
        String type = sp.getString(Prefs.TYPE, "xtream");
        String fmt = sp.getString(Prefs.FORMAT, "ts");
        StringBuilder b = new StringBuilder();
        b.append("<!doctype html><html><head><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">")
                .append("<title>Behemoth setup</title><style>")
                .append("body{font-family:system-ui,-apple-system,sans-serif;background:#0b0f17;color:#e6ebf2;max-width:520px;margin:auto;padding:16px}")
                .append("h2{margin:8px 0 16px}label{display:block;font-size:14px;color:#9aa4b2;margin-top:10px}")
                .append("input[type=text],input[type=password],input[type=url],select{width:100%;padding:11px;margin-top:4px;border-radius:8px;border:1px solid #2a3448;background:#151c2b;color:#fff;font-size:16px;box-sizing:border-box}")
                .append("fieldset{border:1px solid #2a3448;border-radius:12px;margin:14px 0;padding:6px 14px 14px}legend{padding:0 6px;color:#3d8bff}")
                .append(".r{display:flex;gap:18px;margin:6px 0}.r label{color:#e6ebf2;font-size:16px;margin:0}")
                .append("button{width:100%;padding:15px;margin-top:18px;border:0;border-radius:10px;background:#3d8bff;color:#fff;font-size:17px;font-weight:600}")
                .append(".ok{background:#16351f;border:1px solid #2e7d32;padding:12px;border-radius:10px}.hint{font-size:13px;color:#7d889a}")
                .append(".err{background:#3a1818;border:1px solid #c62828;padding:12px;border-radius:10px}")
                .append("</style></head><body><h2>Behemoth setup</h2>").append(label.isEmpty() ? "" : "<p class=hint>Editing provider: <b style=\"color:#e6ebf2\">" + esc(label) + "</b> – to add another one, use ☰ → Provider on the TV.</p>").append(msg);
        if (form) {
            b.append("<form method=post action=\"/\">")
                    .append("<div class=r><label><input type=radio name=type value=xtream").append("m3u".equals(type) ? "" : " checked")
                    .append("> Xtream Codes</label><label><input type=radio name=type value=m3u").append("m3u".equals(type) ? " checked" : "")
                    .append("> M3U URL</label></div>")
                    .append("<fieldset><legend>Xtream Codes login</legend>")
                    .append("<label>Server URL (with port)</label><input type=text name=server autocapitalize=off autocorrect=off placeholder=\"http://example.com:8080\" value=\"")
                    .append(esc(sp.getString(Prefs.SERVER, ""))).append("\">")
                    .append("<label>Username</label><input type=text name=user autocapitalize=off autocorrect=off value=\"")
                    .append(esc(sp.getString(Prefs.USER, ""))).append("\">")
                    .append("<label>Password</label><input type=password name=pass placeholder=\"")
                    .append(sp.getString(Prefs.PASS, "").isEmpty() ? "" : "leave empty to keep the saved one").append("\">")
                    .append("<label>Stream format</label><select name=format><option value=ts").append("ts".equals(fmt) ? " selected" : "")
                    .append(">MPEG-TS (.ts) – recommended</option><option value=m3u8").append("m3u8".equals(fmt) ? " selected" : "")
                    .append(">HLS (.m3u8)</option></select></fieldset>")
                    .append("<fieldset><legend>M3U playlist</legend><label>Playlist URL (a get.php link from your provider works here too)</label><input type=url name=m3u autocapitalize=off value=\"")
                    .append(esc(sp.getString(Prefs.M3U, ""))).append("\"></fieldset>")
                    .append("<label>TV guide (XMLTV) URL – optional</label><input type=url name=epg autocapitalize=off value=\"")
                    .append(esc(sp.getString(Prefs.EPG, ""))).append("\">")
                    .append("<p class=hint>Xtream logins fill in the TV guide automatically; only set this to use a different guide.</p>")
                    .append("<button>Send to TV</button></form>")
                    .append("<fieldset style=\"margin-top:26px\"><legend>Or upload an M3U file</legend>")
                    .append("<input type=file id=f accept=\".m3u,.m3u8,.txt,audio/x-mpegurl,application/vnd.apple.mpegurl\" style=\"margin-top:8px\">")
                    .append("<button type=button onclick=\"up()\">Upload file to TV</button><p id=m class=hint></p></fieldset>")
                    .append("<script>function up(){var f=document.getElementById('f').files[0],m=document.getElementById('m');")
                    .append("if(!f){m.textContent='Choose a file first.';return}m.textContent='Uploading '+f.name+'…';")
                    .append("fetch('/upload',{method:'POST',body:f}).then(function(r){return r.text()})")
                    .append(".then(function(t){m.textContent=t}).catch(function(e){m.textContent='Upload failed: '+e})}</script>")
                    .append("<form method=post action=\"/tmdb\"><fieldset style=\"margin-top:26px\"><legend>Streaming search (where to watch)</legend>")
                    .append("<p class=hint>Shows which apps (Hulu, Disney+, Netflix, Prime Video, Max…) have a movie or show. ")
                    .append("Get a free key: sign up at <a style=\"color:#3d8bff\" href=\"https://www.themoviedb.org/signup\">themoviedb.org</a>, ")
                    .append("then Settings → API → request a Developer key, and paste the “API Key” or “API Read Access Token” here. ")
                    .append("Your streaming logins are not needed here — sign in inside each app on the Fire TV.</p>")
                    .append("<label>TMDB key ").append(appSp.getString(Prefs.TMDB, "").isEmpty() ? "(not set)" : "(saved)")
                    .append("</label><input type=password name=tmdb autocapitalize=off autocorrect=off placeholder=\"")
                    .append(appSp.getString(Prefs.TMDB, "").isEmpty() ? "paste your key" : "leave empty and send to remove it")
                    .append("\"><button>Save key</button></fieldset></form>");
        } else {
            b.append("<p><a style=\"color:#3d8bff\" href=\"/\">Back to the form</a></p>");
        }
        return b.append("</body></html>").toString();
    }
}

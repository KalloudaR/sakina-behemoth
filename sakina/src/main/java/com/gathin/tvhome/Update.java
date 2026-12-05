package com.gathin.tvhome;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.ProgressDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Asks when a newer version is on the app's GitHub releases page, and installs it.
 * The page and the file come from the app's own res/values/update.xml (update_url, update_asset),
 * so one copy of this class serves Behemoth, Sakina and Sakina + Behemoth.
 * The download goes straight into Android's own installer, which shows its usual "Install" screen.
 */
final class Update {
    private static final String PREFS = "updates", LAST = "last_check", LATER_TAG = "later_tag", LATER_AT = "later_at",
            REOPEN = "reopen", REOPEN_AT = "reopen_at";
    private static final long EVERY = 6 * 3600_000L, LATER_FOR = 24 * 3600_000L;
    private static final String ACTION = ".UPDATE_STATUS";
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static volatile boolean busy;

    private Update() {}

    /** At start: looks at most every 6 hours, and asks again about a version put off with "Later" only the next day. */
    static void auto(Activity a, boolean arabic) {
        if (busy || res(a, "update_url").isEmpty()) return;
        if (System.currentTimeMillis() - p(a).getLong(LAST, 0) < EVERY) return;
        check(a, false, arabic);
    }

    /** From the menu: always looks, and says so when there is nothing new. */
    static void check(Activity a, boolean manual, boolean arabic) {
        if (busy) return;
        String url = res(a, "update_url"), asset = res(a, "update_asset");
        if (url.isEmpty()) return;
        busy = true;
        if (manual) toast(a, arabic ? "جارٍ البحث عن تحديثات…" : "Checking for updates…");
        new Thread(() -> {
            Release r = null;
            try {
                r = latest(url, asset);
            } catch (Exception ignored) {
                // no internet or GitHub not answering: try again next time
            }
            Release got = r;
            ui.post(() -> {
                busy = false;
                if (a.isFinishing() || a.isDestroyed()) return;
                if (got == null) {
                    if (manual) say(a, arabic, arabic ? "تعذر البحث عن تحديثات – هل الإنترنت متصل؟" : "Couldn't check for updates – is the internet on?");
                    return;
                }
                String have = have(a);
                boolean newer = got.apk != null && newer(got.tag, have);
                if (!manual) {
                    if (!a.hasWindowFocus()) return;  // something else is on screen: ask next time
                    p(a).edit().putLong(LAST, System.currentTimeMillis()).apply();
                    if (newer && got.tag.equals(p(a).getString(LATER_TAG, ""))
                            && System.currentTimeMillis() - p(a).getLong(LATER_AT, 0) < LATER_FOR) return;
                }
                if (newer) ask(a, got, have, arabic);
                else if (manual) say(a, arabic, (arabic ? "لديك أحدث إصدار (" : "You have the latest version (") + num(have) + ")");
            });
        }, "update-check").start();
    }

    // ------------------------------------------------------------------ asking

    /** The answer to "Check for updates", in a box (Fire TV takes short messages away too fast to read). */
    private static void say(Activity a, boolean ar, String s) {
        if (shown != null) shown.cancel();
        new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage(s)
                .setPositiveButton(ar ? "موافق" : "OK", null)
                .show();
    }

    private static void ask(Activity a, Release r, String have, boolean ar) {
        String name = label(a), v = num(r.tag);
        StringBuilder m = new StringBuilder();
        m.append(ar ? "الإصدار " + v + " من " + name + " جاهز. لديك " + num(have) + "."
                : name + " " + v + " is ready. You have " + num(have) + ".");
        if (r.size > 0) m.append(String.format(java.util.Locale.US, "  (%.1f MB)", r.size / 1048576.0));
        if (!r.notes.isEmpty()) m.append("\n\n").append(ar ? "الجديد:\n" : "What's new:\n").append(r.notes);
        AlertDialog d = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(ar ? "يتوفر تحديث" : "Update available")
                .setMessage(m)
                .setPositiveButton(ar ? "حدّث الآن" : "Update now", (x, w) -> install(a, r, ar))
                .setNegativeButton(ar ? "لاحقًا" : "Later", (x, w) -> p(a).edit()
                        .putString(LATER_TAG, r.tag).putLong(LATER_AT, System.currentTimeMillis()).apply())
                .create();
        d.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus();
    }

    /** Newer Fire TVs (Android 8+) let an app install updates only after it's allowed to. */
    private static boolean allowed(Activity a, boolean ar) {
        if (Build.VERSION.SDK_INT < 26 || a.getPackageManager().canRequestPackageInstalls()) return true;
        String name = label(a);
        new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(ar ? "اسمح بتثبيت التحديثات" : "Allow updates")
                .setMessage(ar ? "اسمح لـ " + name + " بتثبيت التطبيقات:\nالإعدادات › My Fire TV › Developer options › Install unknown apps › " + name + " › On\nثم اختر «حدّث الآن» مرة أخرى."
                        : "Let " + name + " install apps:\nSettings › My Fire TV › Developer options › Install unknown apps › " + name + " › On\nThen choose Update now again.")
                .setPositiveButton(ar ? "فتح الإعدادات" : "Open settings", (x, w) -> {
                    try {
                        a.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + a.getPackageName())));
                    } catch (Exception e) {
                        toast(a, ar ? "افتح الإعدادات من الشاشة الرئيسية" : "Open Settings from the Fire TV home screen");
                    }
                })
                .setNegativeButton(ar ? "إلغاء" : "Cancel", null)
                .show();
        return false;
    }

    // ------------------------------------------------------------------ installing

    @SuppressWarnings("deprecation")
    private static void install(Activity a, Release r, boolean ar) {
        if (!allowed(a, ar)) return;
        Context app = a.getApplicationContext();
        boolean[] stop = {false};
        ProgressDialog pd = new ProgressDialog(a, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setTitle(ar ? "جارٍ تنزيل التحديث…" : "Downloading the update…");
        pd.setMax(100);
        pd.setProgressNumberFormat(null);
        pd.setCancelable(false);
        pd.setButton(ProgressDialog.BUTTON_NEGATIVE, ar ? "إلغاء" : "Cancel", (x, w) -> stop[0] = true);
        pd.show();
        busy = true;
        new Thread(() -> {
            PackageInstaller pi = app.getPackageManager().getPackageInstaller();
            int id = -1;
            String err = null;
            try {
                PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(app.getPackageName());
                if (r.size > 0) sp.setSize(r.size);
                id = pi.createSession(sp);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    HttpURLConnection c = connect(r.apk, null);
                    long total = c.getContentLengthLong() > 0 ? c.getContentLengthLong() : r.size, done = 0;
                    try (InputStream in = c.getInputStream(); OutputStream out = s.openWrite("update.apk", 0, total > 0 ? total : -1)) {
                        byte[] buf = new byte[1 << 16];
                        int n, last = -1;
                        while ((n = in.read(buf)) > 0) {
                            if (stop[0]) throw new IOException("stopped");
                            out.write(buf, 0, n);
                            done += n;
                            int pc = total > 0 ? (int) (done * 100 / total) : 0;
                            if (pc != last) {
                                last = pc;
                                ui.post(() -> pd.setProgress(pc));
                            }
                        }
                        if (total > 0 && done != total) throw new IOException("the download was cut short");
                        s.fsync(out);
                    } finally {
                        c.disconnect();
                    }
                    listen(app, ar);
                    // Android closes the app to replace it: open the same screen again afterwards (see reopen).
                    p(app).edit().putString(REOPEN, a.getClass().getName()).putLong(REOPEN_AT, System.currentTimeMillis()).commit();
                    Intent i = new Intent(app.getPackageName() + ACTION).setPackage(app.getPackageName());
                    PendingIntent pend = PendingIntent.getBroadcast(app, id, i,
                            PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0));
                    s.commit(pend.getIntentSender());
                }
            } catch (Exception e) {
                if (id >= 0) try {
                    pi.abandonSession(id);
                } catch (Exception ignored) {
                    // already gone
                }
                if (!stop[0]) err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            String why = err;
            ui.post(() -> {
                busy = false;
                try {
                    pd.dismiss();
                } catch (Exception ignored) {
                    // the screen went away
                }
                if (why != null) toast(app, (ar ? "تعذر تنزيل التحديث: " : "The update didn't download: ") + why);
            });
        }, "update-download").start();
    }

    private static BroadcastReceiver receiver;

    /** Android answers the install here: first with its "Install" screen to show, then with the result. */
    private static void listen(Context app, boolean ar) {
        if (receiver != null) return;
        receiver = new BroadcastReceiver() {
            @Override
            @SuppressWarnings("deprecation")
            public void onReceive(Context c, Intent i) {
                int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) {
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        try {
                            c.startActivity(confirm);
                        } catch (Exception e) {
                            toast(c, e.toString());
                        }
                    }
                    return;
                }
                if (st != PackageInstaller.STATUS_SUCCESS) p(c).edit().remove(REOPEN).apply();
                if (st != PackageInstaller.STATUS_SUCCESS && st != PackageInstaller.STATUS_FAILURE_ABORTED) {
                    String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                    toast(c, (ar ? "لم يتم تثبيت التحديث" : "The update didn't install") + (msg == null ? "" : ": " + msg));
                }
            }
        };
        IntentFilter f = new IntentFilter(app.getPackageName() + ACTION);
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        else app.registerReceiver(receiver, f);
    }

    /** Called on MY_PACKAGE_REPLACED: after an update from here, opens the screen that asked for it. */
    static void reopen(Context c) {
        SharedPreferences p = p(c);
        String cls = p.getString(REOPEN, "");
        long at = p.getLong(REOPEN_AT, 0);
        if (cls.isEmpty()) return;
        p.edit().remove(REOPEN).commit();  // once, even when two receivers hear the same update
        if (System.currentTimeMillis() - at > 10 * 60_000L) return;
        try {
            c.startActivity(new Intent().setClassName(c, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
            // newer Android may not let it open from here: the app is still one press away
        }
    }

    // ------------------------------------------------------------------ GitHub

    private static final class Release {
        String tag = "", notes = "", apk;
        long size;
    }

    private static Release latest(String url, String asset) throws Exception {
        HttpURLConnection c = connect(url, "application/vnd.github+json");
        String body;
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            body = bo.toString("UTF-8");
        } finally {
            c.disconnect();
        }
        JSONObject o = new JSONObject(body);
        Release r = new Release();
        r.tag = o.optString("tag_name", "");
        r.notes = notes(o.optString("body", ""));
        JSONArray as = o.optJSONArray("assets");
        if (as != null) for (int i = 0; i < as.length(); i++) {
            JSONObject x = as.getJSONObject(i);
            if (asset.equals(x.optString("name"))) {
                r.apk = x.optString("browser_download_url", null);
                r.size = x.optLong("size", 0);
            }
        }
        return r;
    }

    private static HttpURLConnection connect(String url, String accept) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);  // GitHub sends the file from another https host
        c.setRequestProperty("User-Agent", "tv-app-update-check");
        if (accept != null) c.setRequestProperty("Accept", accept);
        int code = c.getResponseCode();
        if (code >= 400) {
            c.disconnect();
            throw new IOException("HTTP " + code);
        }
        return c;
    }

    /** The first paragraph of the release notes, without markdown marks, kept short. */
    static String notes(String body) {
        String s = body.replace("\r", "").trim();
        int cut = s.indexOf("\n\n");
        if (cut > 0) s = s.substring(0, cut);
        s = s.replace("**", "").replace("`", "").replaceAll("(?m)^#+\\s*", "").trim();
        return s.length() > 500 ? s.substring(0, 497).trim() + "…" : s;
    }

    // ------------------------------------------------------------------ versions

    /** True when {@code tag} (like "v1.2.0") is a later version than {@code have} (like "1.1.9 (Behemoth 1.6.6)"). */
    static boolean newer(String tag, String have) {
        int[] t = parts(tag), h = parts(have);
        if (t.length == 0 || h.length == 0) return false;
        for (int i = 0; i < Math.max(t.length, h.length); i++) {
            int x = i < t.length ? t[i] : 0, y = i < h.length ? h[i] : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int[] parts(String s) {
        Matcher m = Pattern.compile("\\d+(?:\\.\\d+)*").matcher(s == null ? "" : s);
        if (!m.find()) return new int[0];
        String[] p = m.group().split("\\.");
        int[] out = new int[p.length];
        for (int i = 0; i < p.length; i++) {
            try {
                out[i] = Integer.parseInt(p[i]);
            } catch (NumberFormatException e) {
                out[i] = 0;
            }
        }
        return out;
    }

    /** "1.1.9" out of "v1.1.9" or "1.1.9 (Behemoth 1.6.6, Sakina 5.5)". */
    static String num(String s) {
        Matcher m = Pattern.compile("\\d+(?:\\.\\d+)*").matcher(s == null ? "" : s);
        return m.find() ? m.group() : String.valueOf(s);
    }

    /** The installed version name. */
    static String have(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ bits

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String res(Context c, String name) {
        int id = c.getResources().getIdentifier(name, "string", c.getPackageName());
        return id == 0 ? "" : c.getString(id);
    }

    private static String label(Context c) {
        return String.valueOf(c.getApplicationInfo().loadLabel(c.getPackageManager()));
    }

    private static Toast shown;

    /** A new message replaces the last one ("Checking…"), so the answer gets its full time on screen. */
    private static void toast(Context c, String s) {
        if (shown != null) shown.cancel();
        shown = Toast.makeText(c.getApplicationContext(), s, Toast.LENGTH_LONG);
        shown.show();
    }
}

package com.kj.glassiptv;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Environment;
import android.os.StatFs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Recordings: the list (kept in prefs), scheduling with alarms, and where files go (USB first). */
final class Recorder {
    static final String SCHEDULED = "scheduled", RECORDING = "recording", DONE = "done", FAILED = "failed";
    static final long PRE = 60_000L, POST = 180_000L;

    static final class Rec {
        long id, start, end, bytes;
        String channelId = "", channelName = "", title = "", path = "", state = SCHEDULED, note = "";
        /** Stream address and provider, so it records even after switching to another provider. */
        String url = "", provider = "";

        long recordFrom() {
            return start - PRE;
        }

        long recordUntil() {
            return end + POST;
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("id", id).put("start", start).put("end", end).put("bytes", bytes)
                    .put("channelId", channelId).put("channelName", channelName).put("title", title)
                    .put("path", path).put("state", state).put("note", note).put("url", url).put("provider", provider);
        }

        static Rec from(JSONObject o) {
            Rec r = new Rec();
            r.id = o.optLong("id");
            r.start = o.optLong("start");
            r.end = o.optLong("end");
            r.bytes = o.optLong("bytes");
            r.channelId = o.optString("channelId");
            r.channelName = o.optString("channelName");
            r.title = o.optString("title");
            r.path = o.optString("path");
            r.state = o.optString("state", SCHEDULED);
            r.note = o.optString("note");
            r.url = o.optString("url");
            r.provider = o.optString("provider");
            return r;
        }
    }

    private static List<Rec> cache;

    private Recorder() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("recordings", Context.MODE_PRIVATE);
    }

    static synchronized List<Rec> list(Context c) {
        if (cache == null) {
            cache = new ArrayList<>();
            try {
                JSONArray a = new JSONArray(sp(c).getString("list", "[]"));
                for (int i = 0; i < a.length(); i++) cache.add(Rec.from(a.getJSONObject(i)));
            } catch (Exception ignored) {
                // start empty
            }
        }
        return new ArrayList<>(cache);
    }

    static synchronized void save(Context c, List<Rec> l) {
        cache = new ArrayList<>(l);
        JSONArray a = new JSONArray();
        for (Rec r : l) {
            try {
                a.put(r.json());
            } catch (Exception ignored) {
                // skip broken entry
            }
        }
        sp(c).edit().putString("list", a.toString()).apply();
    }

    static synchronized void update(Context c, Rec r) {
        List<Rec> l = list(c);
        for (int i = 0; i < l.size(); i++) if (l.get(i).id == r.id) l.set(i, r);
        save(c, l);
    }

    static Rec get(Context c, long id) {
        for (Rec r : list(c)) if (r.id == id) return r;
        return null;
    }

    // ------------------------------------------------------------------ storage

    /** A USB drive's app folder if one is attached, otherwise internal storage. */
    static File storageDir(Context c) {
        File[] dirs = c.getExternalFilesDirs(null);
        File pick = null;
        for (int i = 1; dirs != null && i < dirs.length; i++) {
            File d = dirs[i];
            if (d != null && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(d))) {
                pick = d;
                break;
            }
        }
        if (pick == null) pick = dirs != null && dirs.length > 0 && dirs[0] != null ? dirs[0] : c.getFilesDir();
        File rec = new File(pick, "Recordings");
        //noinspection ResultOfMethodCallIgnored
        rec.mkdirs();
        return rec;
    }

    static boolean onUsb(Context c) {
        File[] dirs = c.getExternalFilesDirs(null);
        for (int i = 1; dirs != null && i < dirs.length; i++) {
            if (dirs[i] != null && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(dirs[i]))) return true;
        }
        return false;
    }

    static String storageLabel(Context c) {
        File d = storageDir(c);
        long free = 0;
        try {
            free = new StatFs(d.getPath()).getAvailableBytes();
        } catch (Exception ignored) {
            // unknown
        }
        return (onUsb(c) ? "USB drive" : "Internal storage (no USB drive found)") + "  ·  " + size(free) + " free";
    }

    static String size(long b) {
        if (b >= 1L << 30) return String.format(Locale.US, "%.1f GB", b / (double) (1L << 30));
        if (b >= 1L << 20) return String.format(Locale.US, "%d MB", b >> 20);
        return (b >> 10) + " KB";
    }

    static File fileFor(Context c, Rec r) {
        String when = new SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.US).format(new Date(r.start));
        String name = (r.channelName + " - " + r.title + " - " + when).replaceAll("[\\\\/:*?\"<>|]+", "_").trim();
        if (name.length() > 120) name = name.substring(0, 120);
        File dir = storageDir(c), f = new File(dir, name + ".ts");
        // The same programme recorded twice must not be added onto the first file.
        for (int i = 2; f.exists(); i++) f = new File(dir, name + " (" + i + ").ts");
        return f;
    }

    /** A new list entry and file for the next part of a recording that hit the file-size limit. */
    static Rec continuation(Context c, Rec prev, int part) {
        Rec r = new Rec();
        r.id = prev.id ^ ((long) part << 40) ^ System.nanoTime() % 1000;
        r.channelId = prev.channelId;
        r.channelName = prev.channelName;
        r.url = prev.url;
        r.provider = prev.provider;
        r.title = prev.title.replaceAll(" \\(part \\d+\\)$", "") + " (part " + part + ")";
        r.start = prev.start;
        r.end = prev.end;
        r.state = RECORDING;
        String base = prev.path.replaceAll("( - part \\d+)?\\.ts$", "");
        r.path = base + " - part " + part + ".ts";
        List<Rec> l = list(c);
        l.add(r);
        save(c, l);
        return r;
    }

    // ------------------------------------------------------------------ scheduling

    static Rec schedule(Context c, Channel ch, String title, long start, long end) {
        Rec r = new Rec();
        r.id = start ^ ((long) ch.id.hashCode() << 20) ^ System.nanoTime() % 1000;
        r.channelId = ch.id;
        r.channelName = ch.name;
        r.url = ch.url;
        r.provider = ch.prov;
        r.title = title == null || title.isEmpty() ? ch.name : title;
        r.start = start;
        r.end = end;
        List<Rec> l = list(c);
        l.add(r);
        save(c, l);
        arm(c, r);
        return r;
    }

    /** A recording (running or planned) at the same time, or null. Only one runs at a time. */
    static Rec clash(Context c, long start, long end) {
        long now = System.currentTimeMillis();
        for (Rec r : list(c)) {
            if (!SCHEDULED.equals(r.state) && !isRunning(r)) continue;
            if (r.start < end && r.end > Math.max(start, now)) return r;
        }
        return null;
    }

    /** Why this time can't be recorded, or null. */
    static String clashText(Context c, long start, long end) {
        Rec o = clash(c, start, end);
        if (o == null) return null;
        return "\"" + o.title + "\" on " + o.channelName
                + (isRunning(o) ? " is recording until " + Fmt.hm(c, o.end)
                : " is set to record  ·  " + Fmt.day(o.start) + " " + Fmt.range(c, o.start, o.end))
                + ".\nOnly one recording at a time. Remove that one in ☰ → Recordings.";
    }

    /** The planned or running recording that covers (at least half of) this time on this channel. */
    static Rec at(Context c, String channelId, long start, long end) {
        for (Rec r : list(c)) {
            if (!r.channelId.equals(channelId) || !SCHEDULED.equals(r.state) && !isRunning(r)) continue;
            if (Math.min(r.end, end) - Math.max(r.start, start) >= (end - start) / 2) return r;
        }
        return null;
    }

    static boolean isRunning(Rec r) {
        Rec a = RecordService.active();
        return RECORDING.equals(r.state) && a != null && a.id == r.id;
    }

    static void arm(Context c, Rec r) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        long at = r.recordFrom();
        if (at <= System.currentTimeMillis()) {
            start(c, r.id);
            return;
        }
        if (am != null) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent(c, r.id));
    }

    private static PendingIntent alarmIntent(Context c, long id) {
        Intent i = new Intent(c, RecordReceiver.class).setAction(RecordReceiver.ACTION_START).putExtra(RecordService.EXTRA_ID, id);
        return PendingIntent.getBroadcast(c, (int) (id ^ (id >>> 32)), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void start(Context c, long id) {
        c.startService(new Intent(c, RecordService.class).putExtra(RecordService.EXTRA_ID, id));
    }

    /** Cancel a scheduled one, or stop one that is recording (keeping what was recorded). */
    static void cancel(Context c, long id) {
        Rec r = get(c, id);
        if (r == null) return;
        if (RECORDING.equals(r.state)) {
            if (!isRunning(r)) {  // left over from a restart: nothing is writing to it
                r.bytes = r.path.isEmpty() ? 0 : new File(r.path).length();
                r.state = r.bytes > 0 ? DONE : FAILED;
                if (r.note.isEmpty()) r.note = "interrupted";
                update(c, r);
                return;
            }
            c.startService(new Intent(c, RecordService.class).setAction(RecordService.ACTION_STOP));
            return;
        }
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(alarmIntent(c, id));
        remove(c, id, false);
    }

    /** Stops a recording that is running and throws away what it recorded. */
    static void discard(Context c, long id) {
        Rec r = get(c, id);
        if (r == null) return;
        if (isRunning(r)) {
            RecordService.deleteWhenStopped(id);
            cancel(c, id);
        } else {
            cancel(c, id);
            remove(c, id, true);
        }
    }

    /** False if the file is there but could not be deleted (the entry is then kept). */
    static synchronized boolean remove(Context c, long id, boolean deleteFile) {
        boolean ok = true;
        List<Rec> l = list(c);
        for (int i = l.size() - 1; i >= 0; i--) {
            if (l.get(i).id != id) continue;
            if (deleteFile && !l.get(i).path.isEmpty()) {
                File f = new File(l.get(i).path);
                if (f.exists() && !f.delete()) {
                    ok = false;
                    continue;
                }
            }
            l.remove(i);
        }
        save(c, l);
        return ok;
    }

    /** After a reboot or an app update alarms are gone: re-arm future ones, start any that should be running now. */
    static void rearmAll(Context c) {
        long now = System.currentTimeMillis();
        List<Rec> l = list(c);
        for (Rec r : l) {
            if (RECORDING.equals(r.state) && RecordService.active() == null) {
                r.state = r.recordUntil() > now ? SCHEDULED : DONE;  // interrupted by the restart
            }
            if (SCHEDULED.equals(r.state) && r.recordUntil() <= now) {
                r.state = FAILED;
                r.note = "the device was off at that time";
            }
        }
        save(c, l);
        for (Rec r : l) if (SCHEDULED.equals(r.state)) arm(c, r);
    }

    /** Sorted for display: recording, then upcoming (soonest first), then finished (newest first). */
    static List<Rec> sorted(Context c) {
        List<Rec> l = list(c);
        Collections.sort(l, (a, b) -> {
            int ra = rank(a), rb = rank(b);
            if (ra != rb) return Integer.compare(ra, rb);
            return ra == 1 ? Long.compare(a.start, b.start) : Long.compare(b.start, a.start);
        });
        return l;
    }

    private static int rank(Rec r) {
        return RECORDING.equals(r.state) ? 0 : SCHEDULED.equals(r.state) ? 1 : 2;
    }
}

package com.kj.glassiptv;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Records one live channel to a .ts file until the programme ends (+3 min), reconnecting if the stream
 * drops. Runs in the foreground so the stick keeps it alive with the TV off or another app open.
 */
public class RecordService extends Service {
    static final String EXTRA_ID = "rec_id", ACTION_STOP = "com.kj.glassiptv.RECORD_STOP";
    private static final String TAG = "GlassIPTV";
    private static final int NOTIF = 42;
    /** Just under FAT32's 4 GB file limit. */
    static final long PART_LIMIT = 3_900L * 1024 * 1024;

    interface Listener {
        void onRecordingChanged(Recorder.Rec active);
    }

    private static final List<Listener> listeners = new ArrayList<>();
    private static volatile Recorder.Rec active;
    private static final Handler main = new Handler(Looper.getMainLooper());

    private volatile boolean stop;
    /** When data began to arrive and how much the file held then: how fast the channel sends. */
    private static volatile long firstAt, firstBytes;
    /** The next recording, waiting for this one to end, and when this one ends early to make room for it. */
    private volatile long queued, cutAt = Long.MAX_VALUE;
    private static volatile long deleteId;
    private Thread worker;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    static Recorder.Rec active() {
        return active;
    }

    /** 0 until a few seconds are recorded. */
    static long bytesPerSecond() {
        Recorder.Rec r = active;
        long ms = System.currentTimeMillis() - firstAt;
        return r == null || firstAt == 0 || ms < 3000 ? 0 : Math.max(0, r.bytes - firstBytes) * 1000 / ms;
    }

    static void deleteWhenStopped(long id) {
        deleteId = id;
    }

    private long until(Recorder.Rec r) {
        return Math.min(r.recordUntil(), cutAt);
    }

    static void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    static void removeListener(Listener l) {
        listeners.remove(l);
    }

    private static void announce(Recorder.Rec r) {
        main.post(() -> {
            for (Listener l : new ArrayList<>(listeners)) l.onRecordingChanged(r);
        });
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stop = true;
            if (worker != null) worker.interrupt();
            if (active == null) stopSelf();
            return START_NOT_STICKY;
        }
        long id = intent == null ? 0 : intent.getLongExtra(EXTRA_ID, 0);
        Recorder.Rec r = Recorder.get(this, id);
        if (r == null || !Recorder.SCHEDULED.equals(r.state)) {
            if (active == null) stopSelf();
            return START_NOT_STICKY;
        }
        if (active != null && r.start >= active.end) {
            // Back to back: only the extra minutes around the programmes overlap, so this one takes over.
            cutAt = Math.min(cutAt, Math.max(System.currentTimeMillis(), r.start));
            queued = r.id;
            return START_NOT_STICKY;
        }
        if (active != null) {
            // One stream at a time (the plan allows one connection).
            r.state = Recorder.FAILED;
            r.note = "another recording (" + active.channelName + ") was running";
            Recorder.update(this, r);
            return START_NOT_STICKY;
        }
        Channel ch = Repo.get(this).byId(r.channelId);
        // Saved with the recording, so it works even when another provider is active now.
        final String url = !r.url.isEmpty() ? r.url : ch != null ? ch.url : null;
        if (url == null) {
            r.state = Recorder.FAILED;
            r.note = "channel no longer in the playlist";
            Recorder.update(this, r);
            stopSelf();
            return START_NOT_STICKY;
        }
        // Resuming after a restart keeps writing to the same file (or part).
        File f = r.path.isEmpty() ? Recorder.fileFor(this, r) : new File(r.path);
        if (freeBytes(f) < 300L * 1024 * 1024) {
            r.state = Recorder.FAILED;
            r.note = "not enough free space (plug in a USB drive)";
            Recorder.update(this, r);
            if (active == null) stopSelf();
            return START_NOT_STICKY;
        }
        r.path = f.getAbsolutePath();
        r.state = Recorder.RECORDING;
        Recorder.update(this, r);
        stop = false;
        queued = 0;
        cutAt = Long.MAX_VALUE;
        firstAt = 0;
        active = r;
        String tv = IpadServer.tvOn;
        IpadServer.tvTakes(this, "*");  // the recording needs the connection; what the TV shows is unchanged
        IpadServer.tvOn = tv;
        startForeground(NOTIF, notification(r));
        acquireLocks();
        announce(r);
        worker = new Thread(() -> record(r, url, f), "recorder");
        worker.start();
        return START_NOT_STICKY;
    }

    private void record(Recorder.Rec r, String url, File f) {
        try {
            Thread.sleep(1500);  // the live player closes its stream first (1-connection plans)
        } catch (InterruptedException ignored) {
            // stopping
        }
        byte[] buf = new byte[64 * 1024];
        long lastSave = System.currentTimeMillis();
        Http.threadAgent.set(Providers.agent(this, r.provider.isEmpty() ? Providers.owner(r.channelId) : r.provider));
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(f, true);
            int part = 1;
            while (!stop && System.currentTimeMillis() < until(r)) {
                try (InputStream in = Http.open(url)) {
                    int n;
                    while (!stop && System.currentTimeMillis() < until(r) && (n = in.read(buf)) > 0) {
                        if (r.bytes + n > PART_LIMIT) {
                            // USB drives are usually FAT32, which can't hold a file over 4 GB: carry on in a new part.
                            out.close();
                            r.state = Recorder.DONE;
                            r.note = "part " + part + " (continues in part " + (part + 1) + ")";
                            Recorder.update(this, r);
                            part++;
                            Recorder.Rec next = Recorder.continuation(this, r, part);
                            f = new File(next.path);
                            out = new FileOutputStream(f, true);
                            r = next;
                            firstAt = 0;
                            active = r;
                            announce(r);
                        }
                        out.write(buf, 0, n);
                        if (firstAt == 0) {
                            firstBytes = r.bytes;
                            firstAt = System.currentTimeMillis();
                        }
                        r.bytes += n;
                        if (System.currentTimeMillis() - lastSave > 30_000) {
                            lastSave = System.currentTimeMillis();
                            Recorder.update(this, r);
                            if (freeBytes(f) < 150L * 1024 * 1024) {
                                // Never fill the stick: Fire OS misbehaves with full internal storage.
                                r.note = "stopped: storage full";
                                stop = true;
                            }
                        }
                    }
                } catch (Exception e) {
                    if (stop) break;
                    Log.w(TAG, "recording: stream dropped (" + e.getClass().getSimpleName() + "), reconnecting");
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
            }
        } catch (Exception e) {
            r.note = "could not write the file (USB drive removed?)";
            Log.w(TAG, "recording: could not write: " + e.getMessage());
        } finally {
            try {
                if (out != null) out.close();
            } catch (Exception ignored) {
                // already closed
            }
        }
        r.state = r.bytes > 0 ? Recorder.DONE : Recorder.FAILED;
        if (r.bytes == 0 && r.note.isEmpty()) r.note = "no data from the provider";
        if (stop && r.bytes > 0 && r.note.isEmpty()) r.note = "stopped early";
        Recorder.update(this, r);
        Log.w(TAG, "recording finished: " + Recorder.size(r.bytes));
        main.post(this::finishUp);
    }

    private static long freeBytes(File f) {
        try {
            return new android.os.StatFs(f.getParent()).getAvailableBytes();
        } catch (Exception e) {
            return Long.MAX_VALUE;
        }
    }

    private void finishUp() {
        Recorder.Rec done = active;
        if (done != null && done.id == deleteId) {
            deleteId = 0;
            Recorder.remove(this, done.id, true);
        }
        active = null;
        releaseLocks();
        long next = queued;
        queued = 0;
        if (next != 0) {
            onStartCommand(new Intent().putExtra(EXTRA_ID, next), 0, 0);
            if (active != null) return;
        }
        stopForeground(true);
        announce(null);
        stopSelf();
    }

    private void acquireLocks() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "glassiptv:record");
            wake.acquire(6 * 3_600_000L);
        }
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "glassiptv:record");
            wifi.acquire();
        }
    }

    private void releaseLocks() {
        if (wake != null && wake.isHeld()) wake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
    }

    private Notification notification(Recorder.Rec r) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, PlayerActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("● Recording " + r.channelName)
                .setContentText(r.title + " until " + Fmt.hm(this, r.recordUntil()))
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }

    @Override
    public void onDestroy() {
        stop = true;
        releaseLocks();
        super.onDestroy();
    }
}

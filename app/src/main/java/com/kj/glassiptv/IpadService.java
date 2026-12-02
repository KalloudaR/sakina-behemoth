package com.kj.glassiptv;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.PowerManager;

/** Keeps the iPad page reachable while the TV shows something else. */
public class IpadService extends Service {
    private IpadServer server;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    static void start(Context c) {
        c.startService(new Intent(c, IpadService.class));
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, IpadService.class));
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        if (server != null) return START_STICKY;
        if (!IpadServer.enabled(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(43, new Notification.Builder(this)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Behemoth on iPad is on")
                .setContentText("Turn it off in ☰ → iPad & phone")
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, PlayerActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true)
                .build());
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "glassiptv:ipad");
            wake.acquire();
        }
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "glassiptv:ipad");
            wifi.acquire();
        }
        Repo.get(this).start();
        server = new IpadServer(this);
        server.start();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (server != null) server.stop();
        server = null;
        if (wake != null && wake.isHeld()) wake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        stopForeground(true);
        super.onDestroy();
    }
}

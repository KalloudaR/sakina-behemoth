package com.gathin.tvhome;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import java.util.Calendar;
import java.util.TimeZone;

/** Works out today's prayers and sets one alarm for the next adhan. */
final class Adhan {
    static final T[] NAMES = {T.FAJR, T.SUNRISE, T.DHUHR, T.ASR_P, T.MAGHRIB, T.ISHA};

    private Adhan() {}

    static final long REMIND_MS = 10 * 60_000L;

    static boolean remind(Context c) { return Prefs.of(c).getBoolean("remind", true); }

    static boolean on(Context c) { return Prefs.of(c).getBoolean("adhan", true); }

    static long[] day(Context c, int plusDays) {
        if (!Prefs.hasPlace(c)) return null;
        Calendar d = Calendar.getInstance();
        d.add(Calendar.DAY_OF_MONTH, plusDays);
        Object[] m = Prayer.method(Prefs.of(c).getString("method", "auto"), methodCountry(c));
        return Prayer.times(Prefs.lat(c), Prefs.lon(c), d, TimeZone.getDefault(), (Double) m[1], (Double) m[2],
                Prefs.of(c).getBoolean("hanafi", false));
    }

    static String methodCountry(Context c) {
        String k = Prefs.country(c);
        return k.isEmpty() ? java.util.Locale.getDefault().getCountry() : k;
    }

    /** The next of the five prayers as {index, time}, or null while the place is unknown. */
    static long[] next(Context c, long now) {
        for (int d = 0; d < 2; d++) {
            long[] t = day(c, d);
            if (t == null) return null;
            for (int i = 0; i < 6; i++) if (i != Prayer.SUNRISE && t[i] > now) return new long[]{i, t[i]};
        }
        return null;
    }

    static void schedule(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent old = pending(c, 0, 0, false, PendingIntent.FLAG_NO_CREATE);
        if (old != null) am.cancel(old);
        long now = System.currentTimeMillis() + 3000, best = Long.MAX_VALUE, prayerAt = 0;
        int prayer = 0;
        boolean reminder = false;
        for (int d = 0; d < 2; d++) {
            long[] t = day(c, d);
            if (t == null) return;
            for (int i = 0; i < 6; i++) {
                if (i == Prayer.SUNRISE) continue;
                for (int k = 0; k < 2; k++) {
                    boolean r = k == 1;
                    long when = r ? t[i] - REMIND_MS : t[i];
                    if (!(r ? remind(c) : on(c)) || when <= now || when >= best) continue;
                    best = when;
                    prayer = i;
                    prayerAt = t[i];
                    reminder = r;
                }
            }
        }
        if (best == Long.MAX_VALUE) return;
        PendingIntent pi = pending(c, prayer, prayerAt, reminder, PendingIntent.FLAG_UPDATE_CURRENT);
        try {
            am.setExact(AlarmManager.RTC, best, pi);
        } catch (SecurityException e) {
            am.set(AlarmManager.RTC, best, pi);
        }
        Log.i("GlassTV", "next " + (reminder ? "reminder " : "adhan ") + NAMES[prayer].en + " at " + new java.util.Date(best));
    }

    private static PendingIntent pending(Context c, int prayer, long at, boolean remind, int flags) {
        Intent i = new Intent(c, AdhanReceiver.class).setAction("com.gathin.tvhome.ADHAN").putExtra("prayer", prayer)
                .putExtra("at", at).putExtra("remind", remind);
        return PendingIntent.getBroadcast(c, 1, i, flags | PendingIntent.FLAG_IMMUTABLE);
    }
}

package com.kj.glassiptv;

import android.content.Context;
import android.text.format.DateFormat;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/** Time formatting for the UI thread (formatters are reused, so not thread-safe). */
final class Fmt {
    private static final SimpleDateFormat H24 = new SimpleDateFormat("HH:mm", Locale.US);
    private static final SimpleDateFormat H12 = new SimpleDateFormat("h:mm a", Locale.US);
    private static final SimpleDateFormat DAY = new SimpleDateFormat("EEE d MMM", Locale.US);
    private static final Date D = new Date();

    private Fmt() {}

    static String hm(Context c, long t) {
        D.setTime(t);
        return (DateFormat.is24HourFormat(c) ? H24 : H12).format(D);
    }

    static String day(long t) {
        Calendar a = Calendar.getInstance();
        Calendar b = Calendar.getInstance();
        b.setTimeInMillis(t);
        a.set(Calendar.HOUR_OF_DAY, 0);
        a.set(Calendar.MINUTE, 0);
        a.set(Calendar.SECOND, 0);
        a.set(Calendar.MILLISECOND, 0);
        b.set(Calendar.HOUR_OF_DAY, 0);
        b.set(Calendar.MINUTE, 0);
        b.set(Calendar.SECOND, 0);
        b.set(Calendar.MILLISECOND, 0);
        long days = Math.round((b.getTimeInMillis() - a.getTimeInMillis()) / 86_400_000.0);
        if (days == 0) return "Today";
        if (days == 1) return "Tomorrow";
        if (days == -1) return "Yesterday";
        D.setTime(t);
        return DAY.format(D);
    }

    static String range(Context c, long s, long e) {
        return hm(c, s) + " – " + hm(c, e);
    }
}

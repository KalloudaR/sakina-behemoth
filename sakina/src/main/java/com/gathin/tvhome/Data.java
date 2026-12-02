package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Keeps the place and the weather current; retries by itself until the internet answers. */
final class Data {
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final long WEATHER_MS = 20 * 60_000L, PLACE_MS = 12 * 3600_000L;
    static volatile boolean failed;

    private Data() {}

    static void refresh(Context context, Runnable changed) {
        Context c = context.getApplicationContext();
        worker.execute(() -> {
            SharedPreferences p = Prefs.of(c);
            long now = System.currentTimeMillis();
            boolean dirty = false;
            if (Prefs.auto(c) && (!Prefs.hasPlace(c) || Math.abs(now - p.getLong("placed", 0)) > PLACE_MS)) {
                Geo.Place place = Geo.auto();
                // Asked again: the owner may have typed a city while the lookup ran.
                if (place != null && Prefs.auto(c)) {
                    boolean moved = !Prefs.hasPlace(c) || Geo.distance(place.lat, place.lon, Prefs.lat(c), Prefs.lon(c)) > 2;
                    if (moved) Geo.save(c, place, true);
                    else p.edit().putLong("placed", now).apply();
                    dirty = true;
                }
            }
            if (Prefs.hasPlace(c)) {
                boolean stale = !p.contains("weather") || Math.abs(now - p.getLong("weather_at", 0)) > WEATHER_MS
                        || p.getBoolean("weather_f", false) != Prefs.fahrenheit(c);
                if (stale) {
                    try {
                        boolean f = Prefs.fahrenheit(c);
                        double lat = Prefs.lat(c), lon = Prefs.lon(c);
                        JSONObject o = Net.json("https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon
                                + "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,is_day,wind_speed_10m"
                                + "&hourly=temperature_2m,weather_code,is_day,precipitation_probability"
                                + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"
                                + "&timezone=auto&timeformat=unixtime&forecast_days=7"
                                + (f ? "&temperature_unit=fahrenheit&wind_speed_unit=mph" : ""));
                        if (o.has("current") && lat == Prefs.lat(c) && lon == Prefs.lon(c)) {
                            p.edit().putString("weather", o.toString()).putLong("weather_at", now).putBoolean("weather_f", f).apply();
                            dirty = true;
                        }
                        failed = false;
                    } catch (Exception e) {
                        failed = true;
                    }
                }
                if (p.getString("city_ar", "").isEmpty() && !p.getBoolean("ar_tried", false) && !failed) {
                    String ar = Geo.arabicName(p.getString("city_en", ""), Prefs.lat(c), Prefs.lon(c));
                    p.edit().putString("city_ar", ar).putBoolean("ar_tried", true).apply();
                    dirty = true;
                }
            } else {
                failed = true;
            }
            if (dirty) Adhan.schedule(c);
            main.post(changed);
        });
    }

    static JSONObject weather(Context c) {
        try {
            String s = Prefs.of(c).getString("weather", null);
            // Older than half a day says nothing about the sky now.
            if (s == null || Math.abs(System.currentTimeMillis() - Prefs.of(c).getLong("weather_at", 0)) > 12 * 3600_000L) return null;
            return new JSONObject(s);
        } catch (Exception e) {
            return null;
        }
    }

    static T sky(int code) {
        if (code == 0) return T.CLEAR;
        if (code == 1) return T.MOSTLY_CLEAR;
        if (code == 2) return T.PARTLY;
        if (code == 3) return T.CLOUDY;
        if (code == 45 || code == 48) return T.FOG;
        if (code == 56 || code == 57 || code == 66 || code == 67) return T.ICE;
        if (code >= 51 && code <= 55) return T.DRIZZLE;
        if (code == 65) return T.HEAVY_RAIN;
        if (code >= 61 && code <= 64) return T.RAINY;
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return T.SNOW;
        if (code >= 80 && code <= 82) return T.SHOWERS;
        return code >= 95 ? T.STORM : T.CLOUDY;
    }

    static String icon(int code, boolean day) {
        if (code <= 1) return day ? "☀️" : "🌙";
        if (code == 2) return day ? "⛅" : "☁️";
        if (code == 3) return "☁️";
        if (code == 45 || code == 48) return "🌫️";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "❄️";
        if (code >= 95) return "⛈️";
        return "🌧️";
    }
}

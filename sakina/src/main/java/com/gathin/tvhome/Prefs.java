package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Everything the app remembers. */
final class Prefs {
    private Prefs() {}

    static SharedPreferences of(Context c) {
        return c.getSharedPreferences("glass", Context.MODE_PRIVATE);
    }

    /** Version 4 kept a hand-set place elsewhere; carry it over so an update does not move the TV. */
    static void migrate(Context c) {
        SharedPreferences p = of(c);
        if (p.getBoolean("migrated", false)) return;
        SharedPreferences.Editor e = p.edit().putBoolean("migrated", true);
        SharedPreferences old = c.getSharedPreferences("app_location_prefs", Context.MODE_PRIVATE);
        try {
            if ("CUSTOM".equals(old.getString("station_id", ""))) {
                double lat = Double.parseDouble(old.getString("latitude", "x"));
                double lon = Double.parseDouble(old.getString("longitude", "x"));
                String name = old.getString("location_name", "");
                int cut = name.indexOf(',');
                if (cut > 0) name = name.substring(0, cut);
                e.putBoolean("auto", false).putString("lat", "" + lat).putString("lon", "" + lon)
                        .putString("city_en", name).putString("city_ar", "").putString("country", "");
            }
        } catch (Exception ignored) {
        }
        e.apply();
    }

    static boolean arabic(Context c) {
        String l = of(c).getString("lang", null);
        return l == null ? "ar".equals(Locale.getDefault().getLanguage()) : "ar".equals(l);
    }

    static Locale locale(Context c) {
        // Latin digits in both languages, so the clock and prayer times read alike.
        return Locale.forLanguageTag(arabic(c) ? "ar-u-nu-latn" : "en-US");
    }

    static boolean auto(Context c) { return of(c).getBoolean("auto", true); }

    static boolean hasPlace(Context c) { return of(c).contains("lat"); }

    static double lat(Context c) { return Double.parseDouble(of(c).getString("lat", "0")); }

    static double lon(Context c) { return Double.parseDouble(of(c).getString("lon", "0")); }

    static String city(Context c) {
        SharedPreferences p = of(c);
        String ar = p.getString("city_ar", ""), en = p.getString("city_en", "");
        return arabic(c) && !ar.isEmpty() ? ar : en;
    }

    static String country(Context c) { return of(c).getString("country", ""); }

    static boolean fahrenheit(Context c) {
        String u = of(c).getString("unit", "auto");
        if (!"auto".equals(u)) return "f".equals(u);
        String k = country(c);
        if (k.isEmpty()) k = Locale.getDefault().getCountry();
        return "US LR KY BS BZ PW FM MH".contains(k) && k.length() == 2;
    }

    static List<String> apps(Context c) {
        List<String> out = new ArrayList<>();
        for (String s : of(c).getString("apps", c.getPackageName()).split(",")) if (!s.isEmpty()) out.add(s);
        return out;
    }

    static void setApps(Context c, List<String> apps) {
        of(c).edit().putString("apps", String.join(",", apps)).apply();
    }
}

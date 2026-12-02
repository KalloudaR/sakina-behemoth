package com.gathin.tvhome;

import android.content.Context;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Finds where the TV is. Network calls: never on the UI thread. */
final class Geo {
    static final class Place {
        String en = "", ar = "", region = "", country = "";
        double lat, lon;
    }

    private Geo() {}

    /**
     * Single lookup services can be hundreds of miles off, so several are asked at once and the answer
     * closest to all the others is used.
     */
    static Place auto() {
        String[][] services = {
                {"https://ipwho.is/", "city", "country_code"},
                {"https://get.geojs.io/v1/ip/geo.json", "city", "country_code"},
                {"https://ipapi.co/json/", "city", "country_code"},
        };
        List<Place> found = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        for (String[] s : services) {
            Thread t = new Thread(() -> {
                try {
                    JSONObject o = Net.json(s[0]);
                    Place p = new Place();
                    p.en = o.optString(s[1], "");
                    p.country = o.optString(s[2], "");
                    p.lat = Double.parseDouble(o.optString("latitude", "x"));
                    p.lon = Double.parseDouble(o.optString("longitude", "x"));
                    if (!p.en.isEmpty() && !"null".equals(p.en)) synchronized (found) { found.add(p); }
                } catch (Exception ignored) {
                }
            });
            t.start();
            threads.add(t);
        }
        for (Thread t : threads) {
            try { t.join(20000); } catch (InterruptedException ignored) { }
        }
        synchronized (found) {
            Place best = null;
            double bestSum = Double.MAX_VALUE;
            for (Place p : found) {
                double sum = 0;
                for (Place q : found) sum += distance(p.lat, p.lon, q.lat, q.lon);
                if (sum < bestSum) { bestSum = sum; best = p; }
            }
            return best;
        }
    }

    /** Cities or ZIP codes matching what was typed, in either language. */
    static List<Place> search(String text) throws Exception {
        List<Place> out = new ArrayList<>();
        boolean arabic = isArabic(text);
        JSONArray r = query(text, arabic ? "ar" : "en");
        for (int i = 0; r != null && i < r.length(); i++) {
            JSONObject o = r.getJSONObject(i);
            Place p = new Place();
            p.en = o.optString("name");
            if (arabic) p.ar = p.en;
            p.region = o.optString("admin1") + ", " + o.optString("country");
            p.country = o.optString("country_code");
            p.lat = o.getDouble("latitude");
            p.lon = o.getDouble("longitude");
            out.add(p);
        }
        return out;
    }

    /** The Arabic spelling of a city, or "" when there is none. */
    static String arabicName(String english, double lat, double lon) {
        try {
            Map<Long, String> names = new HashMap<>();
            JSONArray en = query(english, "en"), ar = query(english, "ar");
            for (int i = 0; en != null && i < en.length(); i++) {
                names.put(en.getJSONObject(i).getLong("id"), en.getJSONObject(i).optString("name"));
            }
            String best = "";
            double near = Double.MAX_VALUE;
            for (int i = 0; ar != null && i < ar.length(); i++) {
                JSONObject o = ar.getJSONObject(i);
                String n = o.optString("name");
                // A namesake elsewhere is spelled the same, so it serves when the place itself is untranslated.
                if (!isArabic(n) || !english.equalsIgnoreCase(names.get(o.getLong("id")))) continue;
                double d = distance(lat, lon, o.getDouble("latitude"), o.getDouble("longitude"));
                if (d < near) { near = d; best = n; }
            }
            return best;
        } catch (Exception e) {
            return "";
        }
    }

    static void save(Context c, Place p, boolean auto) {
        Prefs.of(c).edit().putBoolean("auto", auto).putString("lat", "" + p.lat).putString("lon", "" + p.lon)
                .putString("city_en", p.en).putString("city_ar", p.ar).putString("country", p.country)
                .putBoolean("ar_tried", false).putLong("placed", System.currentTimeMillis()).remove("weather").apply();
    }

    private static JSONArray query(String text, String lang) throws Exception {
        return Net.json("https://geocoding-api.open-meteo.com/v1/search?count=10&language=" + lang + "&name="
                + URLEncoder.encode(text, "UTF-8")).optJSONArray("results");
    }

    static boolean isArabic(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) >= 0x600 && s.charAt(i) <= 0x6FF) return true;
        return false;
    }

    static double distance(double a, double b, double c, double d) {
        double dy = a - c, dx = (b - d) * Math.cos(Math.toRadians((a + c) / 2));
        return Math.sqrt(dx * dx + dy * dy) * 111;
    }
}

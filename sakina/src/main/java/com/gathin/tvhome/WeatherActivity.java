package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

public class WeatherActivity extends Activity {
    private FrameLayout root;
    private LinearLayout col;

    @Override
    protected void attachBaseContext(Context base) { super.attachBaseContext(Ui.localized(base)); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        root = Ui.page(this, true);
        draw();
        Data.refresh(this, () -> { if (!isDestroyed()) draw(); });
    }

    private void draw() {
        if (col != null) root.removeView(col);
        col = Ui.row(this, true);
        col.setPadding(Ui.dp(this, 56), Ui.dp(this, 34), Ui.dp(this, 56), Ui.dp(this, 30));
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));
        JSONObject w = Data.weather(this);
        col.addView(Ui.text(this, Prefs.city(this), 20, Ui.WHITE));
        if (w == null) {
            TextView t = Ui.text(this, (Data.failed ? T.OFFLINE : T.LOADING).in(this), 18, Ui.SOFT);
            t.setPadding(0, Ui.dp(this, 20), 0, 0);
            col.addView(t);
            return;
        }
        try {
            JSONObject cur = w.getJSONObject("current");
            boolean f = Prefs.of(this).getBoolean("weather_f", false);
            LinearLayout top = Ui.row(this, false);
            int code = cur.getInt("weather_code");
            TextView icon = Ui.text(this, Data.icon(code, cur.optInt("is_day", 1) == 1), 54, Ui.WHITE);
            icon.setIncludeFontPadding(true);
            top.addView(icon);
            TextView temp = Ui.text(this, num(cur.getDouble("temperature_2m")) + (f ? "°F" : "°C"), 60, Ui.WHITE);
            temp.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            temp.setTextDirection(View.TEXT_DIRECTION_LTR);
            LinearLayout.LayoutParams lp = Ui.lp(-2, -2);
            lp.setMarginStart(Ui.dp(this, 18));
            top.addView(temp, lp);
            LinearLayout side = Ui.row(this, true);
            TextView sky = Ui.text(this, Data.sky(code).in(this), 22, Ui.WHITE);
            sky.setPadding(0, 0, 0, Ui.dp(this, 8));
            side.addView(sky);
            side.addView(Ui.text(this, T.FEELS.in(this) + " " + Ui.ltr(num(cur.getDouble("apparent_temperature")) + "°") + "     "
                    + T.HUMIDITY.in(this) + " " + Ui.ltr(cur.optInt("relative_humidity_2m") + "%") + "     "
                    + T.WIND.in(this) + " " + num(cur.getDouble("wind_speed_10m")) + " " + (f ? T.MPH : T.KMH).in(this), 14, Ui.SOFT));
            lp = Ui.lp(-2, -2);
            lp.setMarginStart(Ui.dp(this, 34));
            top.addView(side, lp);
            col.addView(top, Ui.lp(-1, -2));

            JSONObject h = w.getJSONObject("hourly");
            JSONArray ht = h.getJSONArray("time");
            int from = 0;
            long now = System.currentTimeMillis() / 1000;
            while (from < ht.length() - 1 && ht.getLong(from + 1) <= now) from++;
            LinearLayout hours = panel();
            for (int i = from, n = 0; i < ht.length() && n < 8; i += 3, n++) {
                hours.addView(cell(n == 0 ? T.NOW.in(this) : Ui.date(this, "h a", ht.getLong(i) * 1000),
                        Data.icon(h.getJSONArray("weather_code").getInt(i), h.getJSONArray("is_day").optInt(i, 1) == 1),
                        num(h.getJSONArray("temperature_2m").getDouble(i)) + "°",
                        rain(h.getJSONArray("precipitation_probability").optInt(i, 0))), new LinearLayout.LayoutParams(0, -2, 1));
            }
            JSONObject d = w.getJSONObject("daily");
            JSONArray dt = d.getJSONArray("time");
            LinearLayout days = panel();
            for (int i = 0; i < dt.length() && i < 7; i++) {
                days.addView(cell(i == 0 ? T.TODAY.in(this) : Ui.date(this, "EEEE", dt.getLong(i) * 1000 + 12 * 3600_000L),
                        Data.icon(d.getJSONArray("weather_code").getInt(i), true),
                        num(d.getJSONArray("temperature_2m_max").getDouble(i)) + "° / " + num(d.getJSONArray("temperature_2m_min").getDouble(i)) + "°",
                        rain(d.getJSONArray("precipitation_probability_max").optInt(i, 0))), new LinearLayout.LayoutParams(0, -2, 1));
            }
        } catch (Exception e) {
            Log.w("GlassTV", "weather page", e);
        }
    }

    private LinearLayout panel() {
        LinearLayout p = Ui.row(this, false);
        p.setBackground(Ui.glass(this, 20, 0x66101420, 0x40FFFFFF));
        p.setPadding(Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14));
        LinearLayout.LayoutParams lp = Ui.lp(-1, -2);
        lp.topMargin = Ui.dp(this, 20);
        col.addView(p, lp);
        return p;
    }

    private LinearLayout cell(String head, String icon, String value, String foot) {
        LinearLayout c = Ui.row(this, true);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.addView(Ui.text(this, head, 13, Ui.SOFT));
        TextView i = Ui.text(this, icon, 22, Ui.WHITE);
        i.setIncludeFontPadding(true);
        i.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        c.addView(i);
        TextView v = Ui.text(this, value, 15, Ui.WHITE);
        // Keeps "51° / 33°" in that order inside an Arabic page.
        v.setTextDirection(View.TEXT_DIRECTION_LTR);
        c.addView(v);
        TextView r = Ui.text(this, foot, 11, 0xFF8FC7FF);
        r.setPadding(0, Ui.dp(this, 6), 0, 0);
        c.addView(r);
        return c;
    }

    private String rain(int p) { return T.RAIN.in(this) + " " + Ui.ltr(p + "%"); }

    private static String num(double v) { return String.valueOf(Math.round(v)); }
}

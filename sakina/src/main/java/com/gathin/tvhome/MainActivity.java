package com.gathin.tvhome;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.icu.util.IslamicCalendar;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;

/** The home screen: clock, weather, prayer times, and only the apps the owner added. */
public class MainActivity extends Activity {
    private static final long HIDE_MS = 15_000;
    private static final String[] HIJRI_EN = {"Muharram", "Safar", "Rabi al-Awwal", "Rabi al-Thani", "Jumada al-Awwal", "Jumada al-Thani",
            "Rajab", "Shaban", "Ramadan", "Shawwal", "Dhu al-Qadah", "Dhu al-Hijjah"};
    private static final String[] HIJRI_AR = {"محرم", "صفر", "ربيع الأول", "ربيع الآخر", "جمادى الأولى", "جمادى الآخرة",
            "رجب", "شعبان", "رمضان", "شوال", "ذو القعدة", "ذو الحجة"};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout ui;
    private TextView clock, ampm, date, hijri, weather, verseAr, verseTr;
    private TextView leftName, leftTime, news;
    private LinearLayout prayers, dock, verse, left, line, foot;
    private final List<List<View>> pages = new ArrayList<>();
    private List<String> headlines = new ArrayList<>();
    private int page, headline;
    private long pageAt, newsAt;
    private boolean hidden, arabic, resumed;
    private int swallow = -1, ticks;
    private ConnectivityManager.NetworkCallback network;

    private final Runnable hide = () -> {
        if (!Prefs.of(this).getBoolean("hide", true)) return;
        // Something is over the screen for a moment (a menu, the adhan card): try again later.
        if (hasWindowFocus()) setHidden(true);
        else armHide();
    };
    private final Runnable tick = this::tick;
    private final Runnable count = this::count;
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) { drawDock(null); }
    };

    @Override
    protected void attachBaseContext(Context base) {
        Prefs.migrate(base);
        super.attachBaseContext(Ui.localized(base));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        arabic = Prefs.arabic(this);
        if (b == null) handler.postDelayed(() -> Update.auto(this, Prefs.arabic(this)), 15_000);  // a newer version on GitHub
        FrameLayout root = Ui.page(this, false);
        ui = new FrameLayout(this);
        ui.setClipChildren(false);
        root.addView(ui, new FrameLayout.LayoutParams(-1, -1));
        View shade = new View(this);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x80000000, 0x40000000, 0xD0000000}));
        ui.addView(shade, new FrameLayout.LayoutParams(-1, -1));
        left = Ui.row(this, true);
        left.setGravity(Gravity.RIGHT);
        leftName = Ui.text(this, "", 12, Ui.SOFT);
        leftTime = Ui.text(this, "", 24, Ui.GOLD);
        leftTime.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        leftTime.setTextDirection(View.TEXT_DIRECTION_LTR);
        leftTime.setPadding(0, Ui.dp(this, 2), 0, 0);
        left.addView(leftName);
        left.addView(leftTime);
        left.setAlpha(0);
        FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
        at.topMargin = Ui.dp(this, 14);
        at.rightMargin = Ui.dp(this, 20);
        root.addView(left, at);
        line = Ui.row(this, false);
        line.setBackground(Ui.glass(this, 18, 0xB0101420, 0));
        line.setPadding(Ui.dp(this, 10), Ui.dp(this, 7), Ui.dp(this, 10), Ui.dp(this, 7));
        line.setVisibility(View.GONE);
        news = Ui.text(this, "", 15, Ui.WHITE);
        news.setBackground(Ui.glass(this, 18, 0xB0101420, 0));
        news.setPadding(Ui.dp(this, 18), Ui.dp(this, 7), Ui.dp(this, 18), Ui.dp(this, 7));
        news.setMaxWidth(getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 96));
        news.setMaxLines(2);
        news.setEllipsize(TextUtils.TruncateAt.END);
        news.setGravity(Gravity.CENTER);
        news.setVisibility(View.GONE);
        foot = Ui.row(this, true);
        foot.setGravity(Gravity.CENTER_HORIZONTAL);
        foot.setAlpha(0);
        LinearLayout.LayoutParams above = Ui.lp(-2, -2);
        above.bottomMargin = Ui.dp(this, 8);
        foot.addView(news, above);
        foot.addView(line, Ui.lp(-2, -2));
        at = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        at.bottomMargin = Ui.dp(this, 20);
        root.addView(foot, at);
        buildTop();
        buildBottom();

        IntentFilter f = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_REPLACED);
        f.addDataScheme("package");
        registerReceiver(packages, f);
        network = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network n) { handler.post(() -> { if (resumed) load(); }); }
        };
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network);
        drawDock(null);
        dock.getChildAt(0).requestFocus();
    }

    private void buildTop() {
        LinearLayout top = Ui.row(this, true);
        LinearLayout clockRow = Ui.row(this, false);
        clock = Ui.text(this, "", 56, Ui.WHITE);
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        clockRow.addView(clock);
        LinearLayout dates = Ui.row(this, true);
        ampm = Ui.text(this, "", 14, Ui.SOFT);
        date = Ui.text(this, "", 15, Ui.WHITE);
        hijri = Ui.text(this, "", 13, Ui.GOLD);
        date.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        dates.addView(ampm);
        dates.addView(date);
        dates.addView(hijri);
        LinearLayout.LayoutParams lp = Ui.lp(-2, -2);
        lp.setMarginStart(Ui.dp(this, 14));
        clockRow.addView(dates, lp);
        top.addView(clockRow);
        weather = Ui.text(this, "", 15, Ui.WHITE);
        weather.setFocusable(true);
        weather.setIncludeFontPadding(true);
        weather.setBackground(Ui.focusable(this, 22));
        weather.setPadding(Ui.dp(this, 18), Ui.dp(this, 8), Ui.dp(this, 18), Ui.dp(this, 8));
        weather.setOnClickListener(v -> startActivity(new Intent(this, WeatherActivity.class)));
        Ui.zoomOnFocus(weather, 1.04f);
        lp = Ui.lp(-2, -2);
        lp.topMargin = Ui.dp(this, 14);
        top.addView(weather, lp);
        place(top, Gravity.TOP | Gravity.START, 56, 36, 0, 0, -2);

        TextView gear = Ui.text(this, "⚙  " + T.SETTINGS.in(this), 15, Ui.WHITE);
        gear.setFocusable(true);
        gear.setBackground(Ui.focusable(this, 22));
        gear.setPadding(Ui.dp(this, 18), Ui.dp(this, 11), Ui.dp(this, 18), Ui.dp(this, 11));
        gear.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        Ui.zoomOnFocus(gear, 1.04f);
        place(gear, Gravity.TOP | Gravity.END, 0, 40, 56, 0, -2);
        // Left and right between these two stay on the top line instead of dropping to the nearer apps.
        weather.setId(View.generateViewId());
        gear.setId(View.generateViewId());
        if (arabic) {
            weather.setNextFocusLeftId(gear.getId());
            gear.setNextFocusRightId(weather.getId());
        } else {
            weather.setNextFocusRightId(gear.getId());
            gear.setNextFocusLeftId(weather.getId());
        }
    }

    private void buildBottom() {
        LinearLayout bottom = Ui.row(this, true);
        verse = Ui.row(this, true);
        verse.setGravity(Gravity.CENTER_HORIZONTAL);
        verseAr = Ui.text(this, "", 21, Ui.WHITE);
        verseAr.setTypeface(Ui.quran(this));
        verseAr.setIncludeFontPadding(true);
        verseAr.setTextDirection(View.TEXT_DIRECTION_RTL);
        verseAr.setGravity(Gravity.CENTER);
        verseTr = Ui.text(this, "", 12, Ui.SOFT);
        verseTr.setGravity(Gravity.CENTER);
        verse.setBackground(Ui.glass(this, 20, 0x80101420, 0));
        verse.setPadding(Ui.dp(this, 16), Ui.dp(this, 2), Ui.dp(this, 16), Ui.dp(this, 10));
        verse.addView(verseAr);
        verse.addView(verseTr);
        LinearLayout.LayoutParams lp = Ui.lp(-1, -2);
        lp.bottomMargin = Ui.dp(this, 12);
        bottom.addView(verse, lp);
        prayers = Ui.row(this, false);
        prayers.setBackground(Ui.glass(this, 20, 0x80101420, 0x40FFFFFF));
        prayers.setPadding(Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12));
        bottom.addView(prayers, Ui.lp(-1, -2));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setClipChildren(false);
        hs.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
        dock = Ui.row(this, false);
        dock.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        hs.addView(dock);
        lp = Ui.lp(-1, -2);
        lp.topMargin = Ui.dp(this, 6);
        bottom.addView(hs, lp);
        place(bottom, Gravity.BOTTOM, 56, 0, 56, 16, -1);
    }

    private void place(View v, int gravity, int start, int top, int end, int bottom, int width) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, -2, gravity);
        lp.setMarginStart(Ui.dp(this, start));
        lp.setMarginEnd(Ui.dp(this, end));
        lp.topMargin = Ui.dp(this, top);
        lp.bottomMargin = Ui.dp(this, bottom);
        ui.addView(v, lp);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (arabic != Prefs.arabic(this)) {
            recreate();
            return;
        }
        resumed = true;
        Ui.awake(this);
        drawDock(null);
        Adhan.schedule(this);
        setHidden(false);
        armHide();
        tick();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        handler.removeCallbacks(hide);
        handler.removeCallbacks(tick);
        handler.removeCallbacks(count);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        unregisterReceiver(packages);
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setHidden(false);
        armHide();
        dock.getChildAt(0).requestFocus();
    }

    private void tick() {
        handler.removeCallbacks(tick);
        if (!resumed) return;
        drawTime();
        // Every minute when all is well; every 20 seconds while the weather is still missing.
        if (ticks % 3 == 0 || Data.weather(this) == null) load();
        ticks++;
        handler.postDelayed(tick, 20_000 - System.currentTimeMillis() % 20_000 + 50);
    }

    private void load() {
        Data.refresh(this, () -> {
            if (isDestroyed()) return;
            drawTime();
            if (hidden) drawLine();
        });
    }

    private void drawTime() {
        long now = System.currentTimeMillis();
        clock.setText(Ui.date(this, "h:mm", now));
        ampm.setText(Ui.date(this, "a", now));
        date.setText(Ui.date(this, arabic ? "EEEE d MMMM yyyy" : "EEEE, MMMM d, yyyy", now));
        IslamicCalendar h = new IslamicCalendar();
        h.setCalculationType(IslamicCalendar.CalculationType.ISLAMIC_UMALQURA);
        h.setTimeInMillis(now);
        hijri.setText(h.get(IslamicCalendar.DAY_OF_MONTH) + " " + (arabic ? HIJRI_AR : HIJRI_EN)[h.get(IslamicCalendar.MONTH)]
                + " " + h.get(IslamicCalendar.YEAR) + (arabic ? " هـ" : " AH"));
        verse.setVisibility(Prefs.of(this).getBoolean("verse", true) ? View.VISIBLE : View.GONE);
        String[] t = Verse.today();
        verseAr.setText(t[2]);
        verseTr.setText(arabic ? t[1] : "“" + t[3] + "”  –  " + t[0]);
        drawPrayers(now);
        drawWeather();
    }

    private void drawPrayers(long now) {
        prayers.removeAllViews();
        long[] d = Adhan.day(this, 0);
        int next = -1;
        if (d != null) for (int i = 5; i >= 0; i--) if (i != Prayer.SUNRISE && d[i] > now) next = i;
        if (d != null && next < 0) {
            long[] tomorrow = Adhan.day(this, 1);
            if (tomorrow != null) {
                d = tomorrow;
                next = Prayer.FAJR;
            }
        }
        for (int i = 0; i < 6; i++) {
            LinearLayout c = Ui.row(this, true);
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            c.addView(Ui.text(this, Adhan.NAMES[i].in(this), 13, i == next ? Ui.GOLD : Ui.SOFT));
            TextView v = Ui.text(this, d == null ? "--:--" : Ui.time(this, d[i]), 18, i == next ? Ui.GOLD : Ui.WHITE);
            if (i == next) v.setTypeface(null, Typeface.BOLD);
            v.setPadding(0, Ui.dp(this, 5), 0, 0);
            c.addView(v);
            prayers.addView(c, new LinearLayout.LayoutParams(0, -2, 1));
        }
    }

    private void drawWeather() {
        JSONObject w = Data.weather(this);
        JSONObject c = w == null ? null : w.optJSONObject("current");
        if (c == null) {
            weather.setText((Data.failed ? T.OFFLINE : Prefs.hasPlace(this) ? T.LOADING : T.FINDING).in(this));
            return;
        }
        int code = c.optInt("weather_code");
        weather.setText(Data.icon(code, c.optInt("is_day", 1) == 1) + "  " + Prefs.city(this) + "   "
                + Ui.ltr(Math.round(c.optDouble("temperature_2m")) + (Prefs.of(this).getBoolean("weather_f", false) ? "°F" : "°C")) + "   " + Data.sky(code).in(this));
    }

    private void drawDock(String focus) {
        View had = dock.findFocus();
        Object keep = focus != null ? focus : had != null ? had.getTag() : null;
        dock.removeAllViews();
        for (String pkg : Prefs.apps(this)) {
            Apps.App a = Apps.load(this, pkg);
            if (a == null) continue;
            FrameLayout t = add(Apps.tile(this, a, null), pkg);
            t.setOnClickListener(v -> open(pkg));
            t.setOnLongClickListener(v -> {
                menu(a);
                return true;
            });
        }
        FrameLayout plus = add(Apps.tile(this, null, T.ADD_APPS.in(this)), "+");
        plus.setOnClickListener(v -> startActivity(new Intent(this, AppsActivity.class)));
        if (keep != null) {
            View v = dock.findViewWithTag(keep);
            (v != null ? v : dock.getChildAt(0)).requestFocus();
        }
    }

    private FrameLayout add(FrameLayout t, String tag) {
        t.setTag(tag);
        t.setFocusable(true);
        t.setOnFocusChangeListener((v, f) -> {
            Apps.frame(t, f, this);
            v.animate().scaleX(f ? 1.07f : 1).scaleY(f ? 1.07f : 1).setDuration(130).start();
        });
        LinearLayout.LayoutParams lp = Ui.lp(Ui.dp(this, 112), Ui.dp(this, 63));
        lp.setMarginEnd(Ui.dp(this, 14));
        dock.addView(t, lp);
        return t;
    }

    private void open(String pkg) {
        Intent i = Apps.launchIntent(this, pkg);
        if (i != null) startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void menu(Apps.App a) {
        String[] items = {T.OPEN.in(this), T.MOVE_BACK.in(this), T.MOVE_NEXT.in(this), T.REMOVE.in(this)};
        new AlertDialog.Builder(this).setTitle(a.label).setItems(items, (d, w) -> {
            if (w == 0) {
                open(a.pkg);
                return;
            }
            List<String> l = Prefs.apps(this);
            int i = l.indexOf(a.pkg);
            if (i < 0) return;
            l.remove(i);
            if (w == 1) l.add(Math.max(0, i - 1), a.pkg);
            if (w == 2) l.add(Math.min(l.size(), i + 1), a.pkg);
            Prefs.setApps(this, l);
            drawDock(a.pkg);
        }).show();
    }

    private void armHide() {
        handler.removeCallbacks(hide);
        handler.postDelayed(hide, HIDE_MS);
    }

    private void setHidden(boolean h) {
        if (hidden == h) return;
        hidden = h;
        ui.animate().alpha(h ? 0 : 1).setDuration(350).start();
        left.animate().alpha(h ? 1 : 0).setDuration(350).start();
        foot.animate().alpha(h ? 1 : 0).setDuration(350).start();
        handler.removeCallbacks(count);
        if (h) {
            page = 0;
            drawLine();
            drawNews();
            count();
        }
    }

    /** Counts down to the next prayer while everything else is hidden. */
    private void count() {
        long now = System.currentTimeMillis();
        long[] n = Adhan.next(this, now);
        left.setVisibility(n == null ? View.GONE : View.VISIBLE);
        if (n != null) {
            // Wanders a little each minute, so a screen that stays on does not burn the same spot.
            long m = now / 60_000;
            left.setTranslationX(-Ui.dp(this, m * 5 % 12));
            left.setTranslationY(Ui.dp(this, m * 3 % 8));
            long s = (n[1] - now + 999) / 1000;
            leftName.setText(String.format(Locale.ROOT, T.TIME_LEFT.in(this), Adhan.NAMES[(int) n[0]].in(this)));
            leftTime.setText(String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60));
        }
        foot.setTranslationX(Ui.dp(this, now / 60_000 * 5 % 13 - 6));
        foot.setTranslationY(-Ui.dp(this, now / 60_000 * 3 % 8));
        if (pages.size() > 1 && Math.abs(now - pageAt) > 10_000) {
            page = (page + 1) % pages.size();
            showPage();
        }
        if (headlines.size() > 1 && Math.abs(now - newsAt) > 10_000) {
            headline++;
            showNews();
        }
        News.refresh(this, () -> { if (hidden && resumed && !isDestroyed()) drawNews(); });
        Market.refresh(this, false, () -> { if (hidden && resumed && !isDestroyed()) drawLine(); });
        handler.postDelayed(count, 1000 - now % 1000 + 5);
    }

    /** Weather, stocks and crypto under the idle picture; more than fits one line takes turns. */
    private void drawLine() {
        List<View> all = new ArrayList<>();
        JSONObject w = Prefs.of(this).getBoolean("idle_weather", true) ? Data.weather(this) : null;
        JSONObject c = w == null ? null : w.optJSONObject("current");
        if (c != null) {
            int code = c.optInt("weather_code");
            all.add(item(Data.icon(code, c.optInt("is_day", 1) == 1) + " " + Ui.ltr(Math.round(c.optDouble("temperature_2m"))
                    + (Prefs.of(this).getBoolean("weather_f", false) ? "°F" : "°C")), Data.sky(code).in(this), Ui.SOFT));
        }
        for (boolean crypto : new boolean[]{false, true}) {
            for (Market.Quote q : Market.quotes(this, crypto)) {
                int color = q.change >= 0.005 ? 0xFF7BE495 : q.change <= -0.005 ? 0xFFFF8F8F : Ui.SOFT;
                all.add(item(Market.name(this, q.symbol) + "  " + Ui.ltr(Market.price(q, crypto)), Ui.ltr(Market.change(q)), color));
            }
        }
        pages.clear();
        int room = getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 96), used = room + 1;
        for (View v : all) {
            v.measure(0, 0);
            if (used + v.getMeasuredWidth() > room) {
                pages.add(new ArrayList<>());
                used = 0;
            }
            pages.get(pages.size() - 1).add(v);
            used += v.getMeasuredWidth();
        }
        if (page >= pages.size()) page = 0;
        showPage();
    }

    private void showPage() {
        pageAt = System.currentTimeMillis();
        line.removeAllViews();
        line.setVisibility(pages.isEmpty() ? View.GONE : View.VISIBLE);
        if (!pages.isEmpty()) for (View v : pages.get(page)) line.addView(v);
    }

    /** One headline at a time, above the line. */
    private void drawNews() {
        headlines = News.headlines(this);
        headline = 0;
        showNews();
    }

    private void showNews() {
        newsAt = System.currentTimeMillis();
        String name = News.name(this);
        boolean show = name != null && !headlines.isEmpty();
        news.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        SpannableString s = new SpannableString(name + "   " + headlines.get(headline % headlines.size()));
        s.setSpan(new ForegroundColorSpan(Ui.GOLD), 0, name.length(), 0);
        news.setText(s);
    }

    private View item(String name, String value, int color) {
        LinearLayout r = Ui.row(this, false);
        r.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        r.addView(Ui.text(this, name, 14, Ui.WHITE));
        TextView v = Ui.text(this, value, 13, color);
        LinearLayout.LayoutParams lp = Ui.lp(-2, -2);
        lp.setMarginStart(Ui.dp(this, 6));
        r.addView(v, lp);
        return r;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        armHide();
        // The press that brings the screen back is used up whole, from down to up, so it cannot open an app.
        if (hidden && e.getAction() == KeyEvent.ACTION_DOWN) {
            swallow = e.getKeyCode();
            setHidden(false);
            return true;
        }
        if (swallow == e.getKeyCode()) {
            if (e.getAction() == KeyEvent.ACTION_UP) swallow = -1;
            return true;
        }
        if (e.getKeyCode() == KeyEvent.KEYCODE_MENU && e.getAction() == KeyEvent.ACTION_UP) {
            View f = dock.findFocus();
            if (f != null && !"+".equals(f.getTag())) f.performLongClick();
            else startActivity(new Intent(this, SettingsActivity.class));
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public void onBackPressed() { setHidden(true); }
}

package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;

final class Ui {
    static final int GOLD = 0xFFFFD27A, WHITE = 0xFFFFFFFF, SOFT = 0xCCFFFFFF;

    private Ui() {}

    static Context localized(Context base) {
        Configuration cfg = new Configuration(base.getResources().getConfiguration());
        cfg.setLocale(Prefs.locale(base));
        return base.createConfigurationContext(cfg);
    }

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static TextView text(Context c, String s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setTextDirection(Prefs.arabic(c) ? View.TEXT_DIRECTION_RTL : View.TEXT_DIRECTION_LTR);
        t.setShadowLayer(dp(c, 3), 0, dp(c, 1), 0xCC000000);
        return t;
    }

    static Typeface quran(Context c) { return Typeface.createFromAsset(c.getAssets(), "amiri.ttf"); }

    static GradientDrawable glass(Context c, float radius, int fill, int edge) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radius));
        g.setStroke(dp(c, 1), edge);
        return g;
    }

    static StateListDrawable focusable(Context c, float radius) {
        GradientDrawable f = glass(c, radius, 0x59FFFFFF, WHITE);
        f.setStroke(dp(c, 2), WHITE);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, f);
        s.addState(new int[]{android.R.attr.state_selected}, f);
        s.addState(new int[]{}, glass(c, radius, 0x66101420, 0x40FFFFFF));
        return s;
    }

    static void zoomOnFocus(View v, float scale) {
        v.setOnFocusChangeListener((x, f) -> x.animate().scaleX(f ? scale : 1).scaleY(f ? scale : 1).setDuration(130).start());
    }

    static LinearLayout row(Context c, boolean vertical) {
        // Children wrap by default; a plain vertical LinearLayout would stretch them to full width.
        LinearLayout l = new LinearLayout(c) {
            @Override
            protected LayoutParams generateDefaultLayoutParams() { return new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT); }
        };
        l.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        l.setGravity(vertical ? Gravity.START : Gravity.CENTER_VERTICAL);
        l.setClipChildren(false);
        l.setClipToPadding(false);
        return l;
    }

    static LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }

    /** While one of our screens is up, the TV's own screensaver and sleep stay away. */
    static void awake(Activity a) {
        if (Prefs.of(a).getBoolean("awake", true)) a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    static FrameLayout page(Activity a, boolean dim) {
        awake(a);
        FrameLayout root = new FrameLayout(a);
        root.setLayoutDirection(Prefs.arabic(a) ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        ImageView bg = new ImageView(a);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        java.io.File own = new java.io.File(a.getExternalFilesDir(null), "wallpaper.jpg");
        android.graphics.Bitmap b = own.isFile() ? android.graphics.BitmapFactory.decodeFile(own.getPath()) : null;
        if (b != null) bg.setImageBitmap(b);
        else bg.setImageResource(R.drawable.sakina_background);
        root.addView(bg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (dim) {
            View v = new View(a);
            v.setBackgroundColor(0xB8000008);
            root.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        a.setContentView(root);
        return root;
    }

    /** Holds a number and its unit together, left to right, inside Arabic text. */
    static String ltr(String s) { return "‎" + s + "‎"; }

    static String time(Context c, long ms) { return new SimpleDateFormat("h:mm a", Prefs.locale(c)).format(new Date(ms)); }

    static String date(Context c, String pattern, long ms) { return new SimpleDateFormat(pattern, Prefs.locale(c)).format(new Date(ms)); }
}

package com.gathin.tvhome;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class Apps {
    static final class App {
        String pkg, label;
        Drawable banner, icon;
    }

    /** The IPTV player packed in the same install; it shows in the list like any other app. */
    private static final String PLAYER = "com.kj.glassiptv.PlayerActivity";

    private Apps() {}

    static Intent launchIntent(Context c, String pkg) {
        if (pkg.equals(c.getPackageName())) {
            return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER).setClassName(c, PLAYER)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        PackageManager pm = c.getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        return i != null ? i : pm.getLaunchIntentForPackage(pkg);
    }

    /** Every app on this device that can be opened. */
    static List<App> installed(Context c) {
        PackageManager pm = c.getPackageManager();
        List<App> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String cat : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(cat), 0)) {
                if (!seen.add(r.activityInfo.packageName)) continue;
                App a = load(c, r.activityInfo.packageName);
                if (a != null) out.add(a);
            }
        }
        Collator order = Collator.getInstance(Prefs.locale(c));
        out.sort((x, y) -> order.compare(x.label, y.label));
        return out;
    }

    static App load(Context c, String pkg) {
        PackageManager pm = c.getPackageManager();
        try {
            Intent i = launchIntent(c, pkg);
            if (i == null) return null;
            App a = new App();
            a.pkg = pkg;
            a.label = pkg.equals(c.getPackageName()) ? pm.getActivityInfo(i.getComponent(), 0).loadLabel(pm).toString()
                    : pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString();
            try { a.banner = pm.getActivityBanner(i); } catch (Exception ignored) { }
            if (a.banner == null) try { a.banner = pm.getApplicationBanner(pkg); } catch (Exception ignored) { }
            a.icon = pm.getActivityIcon(i);
            return a;
        } catch (Exception e) {
            return null;
        }
    }

    /** A tile that always fits its picture and name; a null app makes the "+" tile. */
    static FrameLayout tile(Context c, App a, String plusLabel) {
        FrameLayout t = new FrameLayout(c);
        t.setBackground(Ui.glass(c, 12, 0xD9181C26, 0x40FFFFFF));
        t.setClipToOutline(true);
        t.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(c, 12)); }
        });
        if (a != null && a.banner != null) {
            ImageView i = new ImageView(c);
            i.setImageDrawable(a.banner);
            i.setScaleType(ImageView.ScaleType.CENTER_CROP);
            t.addView(i, new FrameLayout.LayoutParams(-1, -1));
            return t;
        }
        LinearLayout in = Ui.row(c, true);
        in.setGravity(Gravity.CENTER);
        in.setPadding(Ui.dp(c, 6), Ui.dp(c, 2), Ui.dp(c, 6), Ui.dp(c, 2));
        if (a != null) {
            ImageView i = new ImageView(c);
            i.setImageDrawable(a.icon);
            in.addView(i, Ui.lp(Ui.dp(c, 30), Ui.dp(c, 30)));
        } else {
            in.addView(Ui.text(c, "+", 26, Ui.WHITE));
        }
        TextView n = Ui.text(c, a != null ? a.label : plusLabel, 11, Ui.WHITE);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        n.setGravity(Gravity.CENTER);
        n.setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 2));
        in.addView(n, Ui.lp(-1, -2));
        t.addView(in, new FrameLayout.LayoutParams(-1, -1));
        return t;
    }

    static void frame(FrameLayout t, boolean focused, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(Ui.dp(c, 12));
        g.setStroke(Ui.dp(c, 3), Ui.WHITE);
        t.setForeground(focused ? g : null);
    }
}

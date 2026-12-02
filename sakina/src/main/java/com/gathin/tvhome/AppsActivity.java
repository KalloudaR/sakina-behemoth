package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.List;

/** The list of everything installed; OK adds an app to the home screen or takes it off. */
public class AppsActivity extends Activity {
    @Override
    protected void attachBaseContext(Context base) { super.attachBaseContext(Ui.localized(base)); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout root = Ui.page(this, true);
        LinearLayout col = Ui.row(this, true);
        col.setPadding(Ui.dp(this, 48), Ui.dp(this, 28), Ui.dp(this, 48), 0);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));
        col.addView(Ui.text(this, T.ADD_APPS.in(this), 26, Ui.WHITE));
        TextView hint = Ui.text(this, T.ADD_HINT.in(this), 13, Ui.SOFT);
        hint.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 10));
        col.addView(hint);
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 30));
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(5);
        grid.setClipChildren(false);
        scroll.addView(grid, new ViewGroup.LayoutParams(-1, -2));
        Context app = getApplicationContext();
        new Thread(() -> {
            List<Apps.App> all = Apps.installed(app);
            runOnUiThread(() -> { if (!isDestroyed()) fill(grid, all); });
        }).start();
    }

    private void fill(GridLayout grid, List<Apps.App> all) {
        List<String> chosen = Prefs.apps(this);
        for (Apps.App a : all) {
            LinearLayout cell = Ui.row(this, true);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            FrameLayout t = Apps.tile(this, a, null);
            TextView check = Ui.text(this, "✓", 15, 0xFF101420);
            check.setShadowLayer(0, 0, 0, 0);
            check.setGravity(Gravity.CENTER);
            check.setBackground(Ui.glass(this, 12, Ui.GOLD, Ui.GOLD));
            check.setVisibility(chosen.contains(a.pkg) ? View.VISIBLE : View.GONE);
            FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24), Gravity.TOP | Gravity.END);
            cp.setMargins(Ui.dp(this, 5), Ui.dp(this, 5), Ui.dp(this, 5), 0);
            t.addView(check, cp);
            t.setFocusable(true);
            t.setOnFocusChangeListener((v, f) -> {
                Apps.frame(t, f, this);
                v.animate().scaleX(f ? 1.08f : 1).scaleY(f ? 1.08f : 1).setDuration(130).start();
            });
            t.setOnClickListener(v -> {
                List<String> now = Prefs.apps(this);
                if (!now.remove(a.pkg)) now.add(a.pkg);
                Prefs.setApps(this, now);
                check.setVisibility(now.contains(a.pkg) ? View.VISIBLE : View.GONE);
            });
            cell.addView(t, Ui.lp(Ui.dp(this, 150), Ui.dp(this, 84)));
            TextView n = Ui.text(this, a.label, 12, Ui.SOFT);
            n.setSingleLine(true);
            n.setEllipsize(TextUtils.TruncateAt.END);
            n.setGravity(Gravity.CENTER);
            n.setPadding(0, Ui.dp(this, 9), 0, 0);
            n.setVisibility(a.banner != null ? View.VISIBLE : View.INVISIBLE);
            cell.addView(n, Ui.lp(Ui.dp(this, 150), -2));
            GridLayout.LayoutParams gp = new GridLayout.LayoutParams();
            gp.setMargins(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 10));
            grid.addView(cell, gp);
        }
        if (grid.getChildCount() > 0) ((ViewGroup) grid.getChildAt(0)).getChildAt(0).requestFocus();
    }
}

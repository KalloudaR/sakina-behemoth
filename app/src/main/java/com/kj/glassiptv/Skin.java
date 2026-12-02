package com.kj.glassiptv;

import android.app.Activity;
import android.content.Context;
import android.content.res.TypedArray;

/** Color skins. The palettes live in res/values/skins.xml (generated); this picks and applies one. */
final class Skin {
    final String key, name, blurb;
    final int style;

    private Skin(String key, String name, String blurb, int style) {
        this.key = key;
        this.name = name;
        this.blurb = blurb;
        this.style = style;
    }

    static final Skin[] ALL = {
            new Skin("glass", "Glass Blue", "the original", R.style.AppTheme),
            new Skin("frost", "Frosted Glass", "see-through panels over the TV", R.style.Skin_Frost),
            new Skin("aurora", "Aurora", "deep purple", R.style.Skin_Aurora),
            new Skin("emerald", "Emerald", "dark green", R.style.Skin_Emerald),
            new Skin("sunset", "Sunset", "warm orange", R.style.Skin_Sunset),
            new Skin("cinema", "Cinema", "pure black & red", R.style.Skin_Cinema),
            new Skin("graphite", "Graphite Gold", "charcoal & gold", R.style.Skin_Graphite),
    };

    static Skin current(Context c) {
        String k = Prefs.app(c).getString("skin", "glass");
        for (Skin s : ALL) if (s.key.equals(k)) return s;
        return ALL[0];
    }

    static void set(Context c, Skin s) {
        Prefs.app(c).edit().putString("skin", s.key).commit();
    }

    /** Call first thing in onCreate, before super.onCreate / setContentView. */
    static void apply(Activity a) {
        a.setTheme(current(a).style);
        RefreshRate.start(a);
    }

    /** The skin's window background, for screens built in code. */
    static android.graphics.drawable.Drawable background(Context c) {
        TypedArray ta = c.obtainStyledAttributes(new int[]{R.attr.skBgDrawable});
        try {
            return ta.getDrawable(0);
        } finally {
            ta.recycle();
        }
    }

    /** A skin color (R.attr.skAccent…) for views painted in code. */
    static int color(Context c, int attr) {
        TypedArray ta = c.obtainStyledAttributes(new int[]{attr});
        try {
            return ta.getColor(0, 0xFF3D8BFF);
        } finally {
            ta.recycle();
        }
    }
}

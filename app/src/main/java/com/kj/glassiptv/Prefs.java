package com.kj.glassiptv;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    static final String DEFAULT_UA = "GlassIPTV/1.0 (Linux; Android 7.1.2)";

    static final String TYPE = "type";          // "xtream" or "m3u"
    static final String SERVER = "server";
    static final String USER = "user";
    static final String PASS = "pass";
    static final String M3U = "m3u";
    static final String EPG = "epg";            // optional XMLTV override
    static final String FORMAT = "format";      // "ts" or "m3u8"
    static final String UA = "ua";
    static final String SHIFT = "epg_shift";    // hours
    static final String LAST = "last_channel";
    static final String GROUP = "group";
    static final String FAVS = "favs";
    static final String RECENTS = "recents";
    static final String ACCOUNT = "account";
    static final String SERVER_TZ = "server_tz";      // provider time zone, for replay links
    static final String MAX_CONNS = "max_conns";      // streams the plan allows at once
    static final String TMDB = "tmdb_key";            // the user's own TMDB key, for "where to watch"

    private Prefs() {}

    /** Settings of the active IPTV provider (login, favourites, …). */
    static SharedPreferences get(Context c) {
        return Providers.prefs(c, Providers.active(c));
    }

    /** App-wide settings shared by all providers (skin, TMDB key). */
    static SharedPreferences app(Context c) {
        return c.getApplicationContext().getSharedPreferences("app", Context.MODE_PRIVATE);
    }
}

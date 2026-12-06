package com.kj.glassiptv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;

/**
 * "Free channels" in Playlist settings: points Behemoth at a Free-TV/IPTV playlist
 * (https://github.com/Free-TV/IPTV, a public community list of channels their broadcasters offer free).
 * Behemoth only stores the link; it doesn't host, check or choose the channels.
 *
 * Every Free-TV list names ~100 guide files in its header and Behemoth would take the first (Albania's),
 * so each choice brings its own guide file from epgshare01, or "none" where that guide matched few of the
 * list's channels (checked 2026-12-06 by channel id and name).
 */
final class FreeChannels {
    interface Picked {
        void picked(String playlistUrl, String guideUrl);
    }

    private static final String LISTS = "https://raw.githubusercontent.com/Free-TV/IPTV/master/";
    private static final String GUIDES = "https://epgshare01.online/epgshare01/epg_ripper_";

    /** Label, playlist file in the Free-TV repo, guide file (null = no guide). */
    private static final String[][] CHOICES = {
            {"Arabic news", "playlists/playlist_zz_news_ar.m3u8", null},
            {"English news", "playlists/playlist_zz_news_en.m3u8", null},
            {"Saudi Arabia", "playlists/playlist_saudi_arabia.m3u8", null},
            {"United Arab Emirates", "playlists/playlist_united_arab_emirates.m3u8", "AE1"},
            {"Qatar", "playlists/playlist_qatar.m3u8", null},
            {"Egypt", "playlists/playlist_egypt.m3u8", null},
            {"Lebanon", "playlists/playlist_lebanon.m3u8", null},
            {"Iraq", "playlists/playlist_iraq.m3u8", null},
            {"Turkey", "playlists/playlist_turkey.m3u8", "TR1"},
            {"USA", "playlists/playlist_usa.m3u8", "US2"},
            {"UK", "playlists/playlist_uk.m3u8", "UK1"},
            {"Canada", "playlists/playlist_canada.m3u8", "CA2"},
            {"Ireland", "playlists/playlist_ireland.m3u8", null},
            {"Australia", "playlists/playlist_australia.m3u8", null},
            {"India", "playlists/playlist_india.m3u8", "IN1"},
            {"France", "playlists/playlist_france.m3u8", "FR1"},
            {"Germany", "playlists/playlist_germany.m3u8", "DE1"},
            {"Spain", "playlists/playlist_spain.m3u8", "ES1"},
            {"Italy", "playlists/playlist_italy.m3u8", "IT1"},
            {"Netherlands", "playlists/playlist_netherlands.m3u8", "NL1"},
            {"Mexico", "playlists/playlist_mexico.m3u8", null},
            {"Brazil", "playlists/playlist_brazil.m3u8", null},
            {"Documentaries (English)", "playlists/playlist_zz_documentaries_en.m3u8", null},
            {"Documentaries (Arabic)", "playlists/playlist_zz_documentaries_ar.m3u8", null},
            {"Every country (2,000+ channels, no guide)", "playlist.m3u8", null},
    };

    private static final String SEEN_NOTE = "free_channels_note";

    private FreeChannels() {}

    static void pick(Activity a, Picked cb) {
        SharedPreferences app = Prefs.app(a);
        if (!app.getBoolean(SEEN_NOTE, false)) {
            new AlertDialog.Builder(a)
                    .setTitle("Free channels")
                    .setMessage("These lists come from Free-TV/IPTV, a public community project that collects channels "
                            + "their broadcasters stream for free.\n\nBehemoth only adds the link. It doesn't run or check "
                            + "the channels: some may not work, or only work in their own country.\n\n"
                            + "This replaces the playlist of this provider. To keep yours too, add a provider first "
                            + "(menu → Provider → Add another provider).")
                    .setPositiveButton("Choose a list", (d, w) -> {
                        app.edit().putBoolean(SEEN_NOTE, true).apply();
                        list(a, cb);
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        } else list(a, cb);
    }

    private static void list(Activity a, Picked cb) {
        String[] labels = new String[CHOICES.length];
        for (int i = 0; i < CHOICES.length; i++) labels[i] = CHOICES[i][0];
        new AlertDialog.Builder(a)
                .setTitle("Free channels – choose a list")
                .setItems(labels, (d, i) -> cb.picked(LISTS + CHOICES[i][1],
                        CHOICES[i][2] == null ? "none" : GUIDES + CHOICES[i][2] + ".xml.gz"))
                .setNegativeButton("Cancel", null)
                .show();
    }
}

package com.kj.glassiptv;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import android.util.Log;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

import java.util.Locale;

/** Movies and episodes: seek bar, audio/subtitle tracks, resume position, next episode. */
@OptIn(markerClass = UnstableApi.class)
public class VodPlayerActivity extends Activity {
    static final String EXTRA_URLS = "urls", EXTRA_TITLES = "titles", EXTRA_KEYS = "keys",
            EXTRA_INDEX = "index", EXTRA_START = "start", EXTRA_SERIES_ID = "seriesId",
            EXTRA_ALT_URL = "altUrl";

    /** Replays: a second link style to try if the first gets no answer. */
    private String altUrl;
    private boolean everReady;
    private final Runnable tryAlt = this::switchToAlt;

    private void switchToAlt() {
        if (altUrl == null || everReady || player == null) return;
        Log.w("GlassIPTV", "replay: no answer from link style 1, trying style 2");
        urls = new String[]{altUrl};
        altUrl = null;
        pv.setPlayer(null);
        player.release();
        build();
        load(0, 0);
    }

    private String[] urls, titles, keys;
    private int index;
    private long startPos;
    private String seriesId;
    private ExoPlayer player;
    private PlayerView pv;
    private TextView titleView, msg, skipView;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable saver = new Runnable() {
        @Override
        public void run() {
            savePosition();
            h.postDelayed(this, 10_000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        Skin.apply(this);
        super.onCreate(b);
        setContentView(R.layout.activity_vod_player);
        pv = findViewById(R.id.vplayer);
        titleView = findViewById(R.id.v_ptitle);
        msg = findViewById(R.id.v_pmsg);
        skipView = findViewById(R.id.v_skip);
        urls = getIntent().getStringArrayExtra(EXTRA_URLS);
        titles = getIntent().getStringArrayExtra(EXTRA_TITLES);
        keys = getIntent().getStringArrayExtra(EXTRA_KEYS);
        index = getIntent().getIntExtra(EXTRA_INDEX, 0);
        startPos = getIntent().getLongExtra(EXTRA_START, 0);
        seriesId = getIntent().getStringExtra(EXTRA_SERIES_ID);
        altUrl = getIntent().getStringExtra(EXTRA_ALT_URL);
        isReplay = altUrl != null;
        if (urls == null || urls.length == 0) {
            finish();
            return;
        }
        pv.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) v -> {
            titleView.setVisibility(v == View.VISIBLE ? View.VISIBLE : View.GONE);
            if (v != View.VISIBLE) skimming = false;
        });
        backBtn = pv.findViewById(androidx.media3.ui.R.id.exo_rew);
        fwdBtn = pv.findViewById(androidx.media3.ui.R.id.exo_ffwd);
        playBtn = pv.findViewById(androidx.media3.ui.R.id.exo_play_pause);
        backBtn.setOnClickListener(v -> skip(-1, 0));
        fwdBtn.setOnClickListener(v -> skip(1, 0));
        pv.setShowNextButton(urls.length > 1);
        pv.setShowPreviousButton(urls.length > 1);
        pv.setResizeMode(PictureSize.resizeMode(PictureSize.get(this, "vod")));
        // Controls shown while a title is still loading would otherwise stay up for good.
        pv.setControllerAutoShow(false);
        pv.setControllerShowTimeoutMs(5000);
    }

    /** Hide the controls 5 s after the last key press, once the title is actually playing. */
    private final Runnable hideControls = new Runnable() {
        @Override
        public void run() {
            if (player == null) return;
            if (player.isPlaying()) pv.hideController();
            else h.postDelayed(this, 2000);
        }
    };

    private View backBtn, fwdBtn, playBtn;
    /** The controls are just coming up: Play/Pause is the place to start. */
    private boolean fresh;
    private final Runnable settled = () -> fresh = false;
    /** The library asks for focus while its buttons are still hidden, which leaves the remote without any. */
    private final Runnable takeFocus = () -> {
        View f = getCurrentFocus();
        if (f == null || !f.isShown() || fresh && f.getParent() != playBtn.getParent()) playBtn.requestFocus();
    };
    /** Left/Right were used to skip with the controls hidden: they go on skipping until another key is pressed. */
    private boolean skimming;
    /** This press only brings the controls up; its release must not reach a button. */
    private boolean opening;
    /** Where the presses so far lead to; the jump itself waits for a short pause between presses. */
    private long target = -1;
    private final Runnable jump = () -> {
        commitSkip();
        hideSkipSoon();
    };
    private final Runnable hideSkip = () -> skipView.setVisibility(View.GONE);

    private void commitSkip() {
        h.removeCallbacks(jump);
        if (target >= 0 && player != null) player.seekTo(target);
        target = -1;
    }

    private void hideSkipSoon() {
        h.removeCallbacks(hideSkip);
        h.postDelayed(hideSkip, 1500);
    }

    /** Back 10 s or forward 30 s; held down, the steps grow. */
    private void skip(int dir, int repeat) {
        if (player == null) return;
        if (repeat > 0 && repeat % 3 != 0) return;  // a held key repeats about 20 times a second
        if (!player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
            boolean loading = player.getPlaybackState() != Player.STATE_READY;
            skipView.setText(loading ? "Still loading…" : "This title can't be skipped through");
            skipView.setVisibility(View.VISIBLE);
            hideSkipSoon();
            return;
        }
        long from = target >= 0 ? target : player.getCurrentPosition();
        long step = (dir < 0 ? 10_000L : 30_000L) * (repeat > 90 ? 4 : repeat > 30 ? 2 : 1);
        long dur = player.getDuration();
        long to = Math.max(0, from + dir * step);
        if (dur > 0) to = Math.min(to, Math.max(from, dur - 5000));
        target = to;
        skipView.setText((dir < 0 ? "Back to  " : "Forward to  ") + clock(to) + (dur > 0 ? "  of  " + clock(dur) : ""));
        skipView.setVisibility(View.VISIBLE);
        h.removeCallbacks(hideSkip);
        h.removeCallbacks(jump);
        h.postDelayed(jump, 450);
    }

    private static String clock(long ms) {
        long t = (ms + 500) / 1000;
        return t >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60)
                : String.format(Locale.US, "%d:%02d", t / 60, t % 60);
    }

    private void showControlsBriefly() {
        if (!pv.isControllerFullyVisible()) fresh = true;
        pv.showController();
        h.removeCallbacks(takeFocus);
        h.removeCallbacks(settled);
        h.postDelayed(takeFocus, 60);
        h.postDelayed(takeFocus, 400);
        h.postDelayed(settled, 420);
        h.removeCallbacks(hideControls);
        h.postDelayed(hideControls, 5000);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (urls == null || player != null) return;
        IpadServer.tvTakes(this, "*");
        build();
        if (altUrl != null && !everReady) {
            // Replay: find out which link style this provider answers before handing it to the player.
            msg.setText("Opening the recording…");
            msg.setVisibility(View.VISIBLE);
            probeThenLoad();
        } else {
            // Give the live stream that was just closed a moment to leave the provider's connection count.
            h.postDelayed(() -> {
                if (player != null) load(index, startPos);
            }, 700);
        }
        h.postDelayed(saver, 10_000);
    }

    private boolean forceHls;
    /** Catch-up recordings (set when a second link style was passed in). */
    private boolean isReplay;

    private void probeThenLoad() {
        final String[] cands = {urls[0], altUrl};
        final String ua = currentAgent();
        new Thread(() -> {
            try {
                Thread.sleep(700);  // let the live stream's connection close first
            } catch (InterruptedException ignored) {
                return;
            }
            String pick = null;
            boolean hls = false;
            for (int i = 0; i < cands.length && pick == null; i++) {
                int r = ReplayProbe.probe(this, prov(), i + 1, cands[i], ua);
                if (r > 0) {
                    pick = cands[i];
                    hls = r == ReplayProbe.HLS;
                } else {
                    try {
                        Thread.sleep(900);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                }
            }
            final String chosen = pick;
            final boolean asHls = hls;
            h.post(() -> {
                if (player == null || isFinishing()) return;
                if (chosen == null) {
                    msg.setText("This recording isn't available from your provider.\nTry an earlier or later time slot.\n\nPress BACK to return.");
                    msg.setVisibility(View.VISIBLE);
                    return;
                }
                urls = new String[]{chosen};
                altUrl = null;
                forceHls = asHls;
                load(0, 0);
            });
        }, "replay-probe").start();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if ("*".equals(IpadServer.tvOn)) IpadServer.tvOn = null;
        commitSkip();
        h.removeCallbacksAndMessages(null);
        skipView.setVisibility(View.GONE);
        if (player != null) {
            savePosition();
            startPos = player.getCurrentPosition();
            index = Math.max(0, player.getCurrentMediaItemIndex());
            pv.setPlayer(null);
            player.release();
            player = null;
        }
    }

    private void build() {
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(currentAgent())
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(20000);
        DefaultLoadControl lc = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(30000, 120000, 2500, 5000)
                .setTargetBufferBytes(96 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        player = new ExoPlayer.Builder(this, new DefaultRenderersFactory(this).setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER))
                // DefaultDataSource adds file:// support (recordings on USB / internal storage).
                .setMediaSourceFactory(new DefaultMediaSourceFactory(isReplay || noLength ? UnknownLengthDataSource.wrap(http)
                        : new androidx.media3.datasource.DefaultDataSource.Factory(this, http)))
                .setLoadControl(lc)
                .setSeekBackIncrementMs(10_000)
                .setSeekForwardIncrementMs(30_000)
                .build();
        RefreshRate.attach(this, player);
        player.addListener(new Player.Listener() {
            @Override
            public void onMediaItemTransition(MediaItem item, int reason) {
                int i = player.getCurrentMediaItemIndex();
                target = -1;
                h.removeCallbacks(jump);
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && i - 1 >= 0 && i - 1 < keys.length) {
                    Resume.save(VodPlayerActivity.this, keys[i - 1], 1, 1);  // previous episode played to the end
                }
                if (i >= 0 && i < titles.length) {
                    titleView.setText(titles[i]);
                    if (seriesId != null) Resume.lastEpisode(VodPlayerActivity.this, seriesId, keys[i].substring(1));
                }
            }

            @Override
            public void onRenderedFirstFrame() {
                everReady = true;
                h.removeCallbacks(tryAlt);
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    everReady = true;
                    msg.setVisibility(View.GONE);
                    String ua = currentAgent();
                    if (!ua.equals(Providers.prefs(VodPlayerActivity.this, prov()).getString(VOD_UA, ""))) {
                        Log.w("GlassIPTV", "vod plays with agent #" + uaIndex);
                        Providers.prefs(VodPlayerActivity.this, prov()).edit().putString(VOD_UA, ua).apply();
                    }
                }
                if (state == Player.STATE_ENDED) {
                    savePosition();
                    finish();
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException e) {
                int code = httpCode(e);
                Log.w("GlassIPTV", "vod error " + e.getErrorCodeName() + (code > 0 ? " http " + code : "") + " with agent #" + uaIndex);
                if (altUrl != null && !everReady) {
                    h.removeCallbacks(tryAlt);
                    h.post(tryAlt);
                    return;
                }
                // Panels answer with an empty page now and then (the last stream still counted), and some files
                // can't be read from their end: try again, the last time without jumping there for the length.
                int ec = e.errorCode;
                if (!everReady && !isReplay && emptyTries < 3 && urls[0].startsWith("http")
                        && (ec == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
                        || ec == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                        || ec == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)) {
                    emptyTries++;
                    if (ec == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) noLength = true;
                    msg.setText("Retrying…");
                    msg.setVisibility(View.VISIBLE);
                    rebuildSoon(2500);
                    return;
                }
                // Some panels only serve movies to particular player identities: try the next one.
                if ((code == 401 || code == 403) && uaIndex + 1 < agents().length) {
                    uaIndex++;
                    msg.setText("Retrying…");
                    msg.setVisibility(View.VISIBLE);
                    rebuildSoon(1200);
                    return;
                }
                msg.setText(code == 406 || code == 404
                        ? "This title isn't available from your provider right now\n(new releases are often listed before they can be played).\n\nPress BACK and pick another title."
                        : "This title could not be played.\n" + explain(e) + "\n\nPress BACK to return.");
                msg.setVisibility(View.VISIBLE);
            }
        });
        pv.setPlayer(player);
    }

    private int emptyTries;
    private boolean noLength;

    private void rebuildSoon(long wait) {
        int i = Math.max(0, player.getCurrentMediaItemIndex());
        long pos = Math.max(0, player.getCurrentPosition());
        h.postDelayed(() -> {
            if (player == null) return;
            pv.setPlayer(null);
            player.release();
            build();
            load(i, pos);
        }, wait);
    }

    private static final String VOD_UA = "vod_ua";
    private int uaIndex = -1;

    /** The user's agent first, then identities that IPTV panels commonly allow for movies. */
    private String[] agents() {
        return new String[]{Providers.agent(this, prov()), "VLC/3.0.20 LibVLC/3.0.20", "IPTVSmartersPlayer",
                "okhttp/4.12.0", "Mozilla/5.0 (Linux; Android 7.1.2; AFTMM) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"};
    }

    /** The provider that serves this title (keys look like "mp2:123"). */
    private String prov() {
        return keys == null || keys.length == 0 || keys[0].isEmpty() ? Providers.FIRST : Providers.owner(keys[0].substring(1));
    }

    private String currentAgent() {
        String[] a = agents();
        if (uaIndex < 0) {
            String saved = Providers.prefs(this, prov()).getString(VOD_UA, "");
            uaIndex = 0;
            for (int i = 0; i < a.length; i++) if (a[i].equals(saved)) uaIndex = i;
        }
        return a[Math.min(uaIndex, a.length - 1)];
    }

    private static int httpCode(Throwable t) {
        for (int i = 0; t != null && i < 6; i++, t = t.getCause()) {
            if (t instanceof HttpDataSource.InvalidResponseCodeException) {
                HttpDataSource.InvalidResponseCodeException x = (HttpDataSource.InvalidResponseCodeException) t;
                // Diagnostics without credentials: which host answered, its headers' names/values except cookies, and the body text.
                StringBuilder sb = new StringBuilder("vod refused by host=").append(x.dataSpec.uri.getHost())
                        .append(":").append(x.dataSpec.uri.getPort()).append(" path-start=")
                        .append(x.dataSpec.uri.getPathSegments().isEmpty() ? "" : x.dataSpec.uri.getPathSegments().get(0));
                for (java.util.Map.Entry<String, java.util.List<String>> h : x.headerFields.entrySet()) {
                    if (h.getKey() == null || h.getKey().toLowerCase(Locale.ROOT).contains("cookie")) continue;
                    sb.append(" | ").append(h.getKey()).append("=").append(h.getValue());
                }
                String body = new String(x.responseBody, java.nio.charset.StandardCharsets.UTF_8).replaceAll("\\s+", " ");
                sb.append(" | body=").append(body.length() > 300 ? body.substring(0, 300) : body);
                Log.w("GlassIPTV", sb.toString());
                return x.responseCode;
            }
        }
        return -1;
    }

    private void load(int start, long pos) {
        for (int i = 0; i < urls.length; i++) {
            MediaItem.Builder mb = new MediaItem.Builder().setUri(urls[i]);
            if (forceHls || urls[i].toLowerCase(Locale.ROOT).contains(".m3u8")) mb.setMimeType(MimeTypes.APPLICATION_M3U8);
            player.addMediaItem(mb.build());
        }
        player.seekTo(start, Math.max(0, pos));
        player.prepare();
        player.play();
        titleView.setText(titles[Math.min(start, titles.length - 1)]);
        showControlsBriefly();
    }

    private void savePosition() {
        if (player == null) return;
        int i = player.getCurrentMediaItemIndex();
        if (i < 0 || i >= keys.length) return;
        long dur = player.getDuration();
        Resume.save(this, keys[i], player.getCurrentPosition(), dur < 0 ? 0 : dur);
    }

    private static String explain(PlaybackException e) {
        switch (e.errorCode) {
            case PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS:
                return "The provider refused it (removed, or your connection limit is reached).";
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES:
                return "This device cannot decode its video or audio format (DTS audio is a common cause).";
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED:
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED:
                return "The file format could not be read.";
            default:
                return e.getErrorCodeName().replace("ERROR_CODE_", "").replace('_', ' ').toLowerCase(Locale.ROOT);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_MENU) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                int m = PictureSize.cycle(this, "vod");
                pv.setResizeMode(PictureSize.resizeMode(m));
                msg.setText("Picture size: " + PictureSize.name(m) + "\n(☰ again to change)");
                msg.setVisibility(View.VISIBLE);
                h.postDelayed(() -> msg.setVisibility(View.GONE), 2500);
            }
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && k != KeyEvent.KEYCODE_BACK) {
            h.removeCallbacks(hideControls);
            h.postDelayed(hideControls, 5000);
        }
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean side = k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT;
        if (down && !side) skimming = false;
        // The remote's own rewind / fast-forward keys.
        if (k == KeyEvent.KEYCODE_MEDIA_REWIND || k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
            if (down) {
                skip(k == KeyEvent.KEYCODE_MEDIA_REWIND ? -1 : 1, e.getRepeatCount());
                showControlsBriefly();
            }
            return true;
        }
        // With the controls hidden, Left/Right skip back 10 s / forward 30 s instead of only showing them.
        if (player != null && side && (skimming || !pv.isControllerFullyVisible())) {
            if (down) {
                skimming = true;
                skip(k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1, e.getRepeatCount());
                showControlsBriefly();
            }
            return true;
        }
        // Play / pause on the remote; and any other key that is only meant to bring the controls up.
        if (k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || k == KeyEvent.KEYCODE_MEDIA_PLAY || k == KeyEvent.KEYCODE_MEDIA_PAUSE) {
            if (down && e.getRepeatCount() == 0 && player != null) {
                boolean play = k == KeyEvent.KEYCODE_MEDIA_PLAY || k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && !player.getPlayWhenReady();
                player.setPlayWhenReady(play);
                showControlsBriefly();
            }
            return true;
        }
        if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER
                || k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (down && e.getRepeatCount() == 0) opening = !pv.isControllerFullyVisible();
            if (opening) {
                if (down && e.getRepeatCount() == 0) showControlsBriefly();
                if (!down) opening = false;
                return true;
            }
        }
        // OK on the skip buttons, also held down.
        View f = getCurrentFocus();
        if ((k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) && f != null && (f == backBtn || f == fwdBtn)
                && pv.isControllerFullyVisible()) {
            if (down) {
                skip(f == backBtn ? -1 : 1, e.getRepeatCount());
                showControlsBriefly();
            }
            return true;
        }
        // BACK with the controls showing just hides them; a second BACK leaves.
        if (k == KeyEvent.KEYCODE_BACK && pv.isControllerFullyVisible() && player != null && player.isPlaying()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) pv.hideController();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }
}

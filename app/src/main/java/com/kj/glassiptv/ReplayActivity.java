package com.kj.glassiptv;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

/**
 * Catch-up player. It starts at the chosen programme and keeps going through the programmes after it,
 * up to a couple of minutes behind live; LIVE (or skipping past that point) goes back to the live channel.
 * Recording servers only start a replay at a whole minute and give no usable length,
 * so skipping re-requests the recording from the new minute instead of seeking inside the stream.
 */
@OptIn(markerClass = UnstableApi.class)
public class ReplayActivity extends Activity {
    static final String EXTRA_CHANNEL = "channel", EXTRA_START = "start", EXTRA_END = "end", EXTRA_TITLE = "title";
    /** Result extra: the channel to go back to live. */
    static final String RESULT_LIVE = "live";
    private static final String TAG = "GlassIPTV";
    private static final long MIN = 60_000L;
    /** How far behind live a replay can get: the last minutes are still being recorded. */
    private static final long LIVE_LAG = 2 * MIN;
    /** Longest piece of recording asked for at once; when it ends the next piece is asked for. */
    private static final long PIECE = 4 * 60 * MIN;

    /** The channel picked (its guide and its live stream) and the one the recording comes from (may be another version). */
    private Channel home, ch;
    /** The programme on screen now; it moves on as the replay runs into the next programme. */
    private long progStart, progEnd;
    /** Clock time the current stream started at, and where to continue after a pause/return. */
    private long segStart, resumeAt = -1;
    /** Which link style the provider answers (0 = /timeshift/ path, 1 = timeshift.php); -1 = not probed. */
    private int style = -1;
    private boolean hls;
    private long pendingTarget = -1;
    private boolean pendingLive;
    private boolean pausedByUser;
    private long pausedAt;
    /** Controls row has the focus (◀ ▶ move between buttons); otherwise ◀ ▶ skip straight away. */
    private boolean controls;
    /** A key whose press opened the controls must not have its release press the button that got focus. */
    private int swallowUp = -1;
    /** Pieces that ended almost at once, one after another: the server has nothing more. */
    private int shortEnds;
    private long pieceAt;

    private ExoPlayer player;
    private PlayerView pv;
    private View bar, controlRow;
    private TextView title, pos, range, msg, hint, playBtn;
    private View[] buttons;
    private ProgressBar prog;
    private final Handler h = new Handler(Looper.getMainLooper());

    private final Runnable applySkip = () -> {
        long t = pendingTarget;
        boolean live = pendingLive;
        pendingTarget = -1;
        pendingLive = false;
        if (live) goLive();
        else if (t >= 0) playAt(t);
    };
    private final Runnable hideBar = () -> {
        if (!pausedByUser) hideBarNow();
    };
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            followProgramme();
            updateBar();
            h.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        Skin.apply(this);
        super.onCreate(b);
        setContentView(R.layout.activity_replay);
        pv = findViewById(R.id.r_player);
        bar = findViewById(R.id.r_bar);
        controlRow = findViewById(R.id.r_controls);
        title = findViewById(R.id.r_title);
        pos = findViewById(R.id.r_pos);
        range = findViewById(R.id.r_range);
        prog = findViewById(R.id.r_prog);
        msg = findViewById(R.id.r_msg);
        hint = findViewById(R.id.r_hint);
        playBtn = findViewById(R.id.r_play);
        pv.setFocusable(false);

        buttons = new View[]{findViewById(R.id.r_b10), findViewById(R.id.r_b1), playBtn,
                findViewById(R.id.r_f1), findViewById(R.id.r_f10), findViewById(R.id.r_live)};
        buttons[0].setOnClickListener(v -> skip(-10 * MIN));
        buttons[1].setOnClickListener(v -> skip(-MIN));
        playBtn.setOnClickListener(v -> togglePause());
        buttons[3].setOnClickListener(v -> skip(MIN));
        buttons[4].setOnClickListener(v -> skip(10 * MIN));
        buttons[5].setOnClickListener(v -> goLive());
        setButtonsFocusable(false);

        home = ch = Repo.get(this).byId(getIntent().getStringExtra(EXTRA_CHANNEL));
        if (ch != null) pv.setResizeMode(PictureSize.resizeMode(PictureSize.get(this, ch.id)));
        progStart = getIntent().getLongExtra(EXTRA_START, 0);
        progEnd = getIntent().getLongExtra(EXTRA_END, 0);
        if (ch == null || progStart <= 0 || progEnd <= progStart) {
            finish();
            return;
        }
        title.setText(getIntent().getStringExtra(EXTRA_TITLE));
        range.setText(Fmt.range(this, progStart, progEnd));
        segStart = progStart;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (ch == null || player != null) return;
        IpadServer.tvTakes(this, "*");
        build();
        h.post(tick);
        long t = resumeAt >= 0 ? resumeAt : progStart;
        if (style < 0) probeThenPlay(t);
        else playAt(t);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if ("*".equals(IpadServer.tvOn)) IpadServer.tvOn = null;
        h.removeCallbacksAndMessages(null);
        if (player != null) {
            resumeAt = position();
            pv.setPlayer(null);
            player.release();
            player = null;
        }
    }

    private void build() {
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(Providers.agent(this, ch == null ? Providers.FIRST : ch.prov))
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(20000);
        DefaultLoadControl lc = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(30000, 90000, 2500, 5000)
                .setTargetBufferBytes(64 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        player = new ExoPlayer.Builder(this, new DefaultRenderersFactory(this).setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER))
                .setMediaSourceFactory(new DefaultMediaSourceFactory(UnknownLengthDataSource.wrap(http)))
                .setLoadControl(lc)
                .build();
        RefreshRate.attach(this, player);
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) msg.setVisibility(View.GONE);
                if (state == Player.STATE_ENDED) pieceEnded();
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException e) {
                Log.w(TAG, "replay error " + e.getErrorCodeName());
                showMsg("The recording stopped.\nPress OK to try again from " + Fmt.hm(ReplayActivity.this, position())
                        + ", or BACK to exit.");
                pausedByUser = true;
                showBar();
            }
        });
        pv.setPlayer(player);
    }

    /** The piece of recording that was asked for has played out: ask for the next one, or go live. */
    private void pieceEnded() {
        long p = position();
        if (p >= latest() - MIN) {
            goLive();
            return;
        }
        // A piece that ends within seconds, twice running, means the server has no more: don't loop on it.
        if (SystemClock.uptimeMillis() - pieceAt < 20_000) shortEnds++;
        else shortEnds = 0;
        if (shortEnds >= 2) {
            showMsg("The recording ends at " + Fmt.hm(this, p) + ".\nPress ● LIVE for the live channel, or BACK to exit.");
            pausedByUser = true;
            showControls();
            h.post(() -> buttons[5].requestFocus());
            return;
        }
        playAt(p);
    }

    private static boolean rest(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            return false;
        }
    }

    /** Other channels with recordings that carry the same programmes: same guide id, or same name but for the quality. */
    private java.util.List<Channel> versions() {
        java.util.ArrayList<Channel> l = new java.util.ArrayList<>();
        String n = Epg.norm(ch.name);
        long oldest = System.currentTimeMillis() - progStart;
        for (Channel c : Repo.get(this).channels) {
            if (c.id.equals(ch.id) || c.streamId.isEmpty() || oldest > c.archiveDays * 24L * 3_600_000L) continue;
            boolean sameGuide = c.prov.equals(ch.prov) && !c.epgId.isEmpty() && c.epgId.equalsIgnoreCase(ch.epgId);
            if (sameGuide || (!n.isEmpty() && n.equals(Epg.norm(c.name)))) l.add(c);
            if (l.size() >= 6) break;
        }
        return l;
    }

    private void probeThenPlay(long t) {
        showMsg("Opening the recording…");
        final String[] cands = Vod.catchupUrls(this, ch, new Programme(progStart, progEnd, "", ""));
        final String ua = Providers.agent(this, ch == null ? Providers.FIRST : ch.prov);
        new Thread(() -> {
            try {
                Thread.sleep(700);  // let the live stream's connection close first (1-connection plans)
            } catch (InterruptedException ignored) {
                return;
            }
            int found = -1;
            boolean asHls = false;
            final java.util.HashSet<String> dead = new java.util.HashSet<>();
            Channel from = ch;
            for (int i = 0; i < cands.length && found < 0; i++) {
                int r = ReplayProbe.probe(this, ch.prov, i + 1, cands[i], ua, dead);
                if (r > 0) {
                    found = i;
                    asHls = r == ReplayProbe.HLS;
                } else if (!rest(900)) return;
            }
            // Versions of the same channel (HD, SD, 4K, other provider) are often recorded on other servers.
            if (found < 0) for (Channel c : versions()) {
                h.post(() -> showMsg("No answer – trying the recording of\n" + c.name + "…"));
                String u = Vod.catchupUrls(this, c, new Programme(progStart, progEnd, "", ""))[0];
                int r = ReplayProbe.probe(this, c.prov, 1, u, Providers.agent(this, c.prov), dead);
                if (r > 0) {
                    found = 0;
                    asHls = r == ReplayProbe.HLS;
                    from = c;
                    break;
                }
                if (!rest(700) || isFinishing()) return;
            }
            final int s = found;
            final boolean isHls = asHls;
            final Channel source = from;
            h.post(() -> {
                if (player == null || isFinishing()) return;
                if (s < 0) {
                    showMsg(dead.isEmpty()
                            ? "This recording isn't available from your provider.\nTry an earlier or later time slot.\n\nPress BACK to return."
                            : "The provider's recording server for this channel isn't answering right now.\n"
                            + "Live TV and other channels' recordings may still work – try again later.\n\nPress BACK to return.");
                    return;
                }
                if (source != ch) {
                    ch = source;
                    pv.setPlayer(null);
                    player.release();
                    build();  // the other version may be another provider's
                }
                style = s;
                hls = isHls;
                playAt(t);
            });
        }, "replay-probe").start();
    }

    /** Latest moment a replay can start: a couple of minutes behind live (still being recorded). */
    private long latest() {
        return System.currentTimeMillis() - LIVE_LAG;
    }

    /** Earliest moment the channel still keeps. */
    private long oldest() {
        int days = Math.max(1, ch.archiveDays);
        return System.currentTimeMillis() - days * 24L * 3_600_000L + 5 * MIN;
    }

    private long clamp(long t) {
        return Math.max(Math.min(oldest(), progStart), Math.min(t, latest()));
    }

    /** Clock time currently on screen. */
    private long position() {
        if (pendingTarget >= 0) return pendingTarget;
        if (player == null || player.getCurrentMediaItem() == null) return segStart;
        return segStart + Math.max(0, player.getCurrentPosition());
    }

    private void playAt(long t) {
        if (player == null || style < 0) return;
        long target = clamp(t);
        long seg = target - (target % MIN);
        segStart = seg;
        pieceAt = SystemClock.uptimeMillis();
        pausedByUser = false;
        msg.setVisibility(View.GONE);
        long end = Math.min(System.currentTimeMillis(), seg + PIECE);
        String url = Vod.catchupUrls(this, ch, new Programme(seg, Math.max(seg + MIN, end), "", ""))[style];
        boolean hadStream = player.getMediaItemCount() > 0;
        player.stop();
        player.clearMediaItems();
        followProgramme();
        showBar();
        h.postDelayed(() -> {
            if (player == null) return;
            MediaItem.Builder mb = new MediaItem.Builder().setUri(url);
            if (hls) mb.setMimeType(MimeTypes.APPLICATION_M3U8);
            player.setMediaItem(mb.build());
            player.prepare();
            player.play();
        }, hadStream ? 600 : 0);
    }

    private void skip(long delta) {
        if (style < 0 || player == null) return;
        long base = pendingTarget >= 0 ? pendingTarget : position();
        long raw = base + delta;
        pendingLive = delta > 0 && raw >= latest();  // forward past the last recorded minute: back to live
        pendingTarget = clamp(raw);
        showBar();
        h.removeCallbacks(applySkip);
        h.postDelayed(applySkip, 900);  // several quick presses become one jump
    }

    private void togglePause() {
        if (player == null || style < 0) return;
        if (pausedByUser) {
            // A long pause lets the provider drop the connection: re-request from where we stopped.
            if (SystemClock.uptimeMillis() - pausedAt > 15_000 || player.getPlaybackState() == Player.STATE_IDLE) playAt(position());
            else {
                pausedByUser = false;
                player.play();
                msg.setVisibility(View.GONE);
            }
        } else {
            player.pause();
            pausedByUser = true;
            pausedAt = SystemClock.uptimeMillis();
        }
        showBar();
    }

    /** Back to the live channel this replay belongs to. */
    private void goLive() {
        setResult(RESULT_OK, new Intent().putExtra(RESULT_LIVE, home.id));
        finish();
    }

    /** When the replay runs into the next programme (or is skipped to another), show that one. */
    private void followProgramme() {
        long p = position();
        if (p >= progStart && p < progEnd) return;
        Programme[] a = Repo.get(this).epg.get(home);
        int i = a == null ? -1 : Epg.indexAt(a, p);
        if (i >= 0 && a[i].stop > p) {
            progStart = a[i].start;
            progEnd = a[i].stop;
            title.setText("↺  " + home.name + "  ·  " + a[i].title + "  ·  " + Fmt.day(a[i].start));
        } else {  // no guide for this time: half-hour slots
            progStart = p - (p % (30 * MIN));
            progEnd = progStart + 30 * MIN;
            title.setText("↺  " + home.name + "  ·  " + Fmt.day(p));
        }
        range.setText(Fmt.range(this, progStart, progEnd));
    }

    private void showMsg(String s) {
        msg.setText(s);
        msg.setVisibility(View.VISIBLE);
    }

    private void setButtonsFocusable(boolean on) {
        for (View b : buttons) b.setFocusable(on);
    }

    private void showBar() {
        bar.setVisibility(View.VISIBLE);
        title.setVisibility(View.VISIBLE);
        updateBar();
        bumpBar();
    }

    private void bumpBar() {
        h.removeCallbacks(hideBar);
        h.postDelayed(hideBar, controls ? 8000 : 5000);
    }

    /** OK: bring up the buttons with the focus on pause / play. */
    private void showControls() {
        controls = true;
        setButtonsFocusable(true);
        hint.setText("◀ ▶  choose      OK  press      ▲ ▼  hide buttons      BACK  hide");
        showBar();
        playBtn.requestFocus();
    }

    private void leaveControls() {
        controls = false;
        View f = getCurrentFocus();
        if (f != null) f.clearFocus();
        setButtonsFocusable(false);
        hint.setText("◀ ▶  1 minute      ▲ ▼  or  ⏪ ⏩  10 minutes      OK  controls      BACK  exit");
    }

    private void hideBarNow() {
        leaveControls();
        bar.setVisibility(View.GONE);
        title.setVisibility(View.GONE);
    }

    private void updateBar() {
        if (bar.getVisibility() != View.VISIBLE) return;
        long p = position();
        String state = pausedByUser ? "❚❚  " : pendingTarget >= 0 ? "»  " : "↺  ";
        long behind = (System.currentTimeMillis() - p) / MIN;
        String lag = pendingLive ? "   ·   back to live"
                : behind >= 60 ? "   ·   " + behind / 60 + " h " + behind % 60 + " min behind live"
                : "   ·   " + Math.max(1, behind) + " min behind live";
        pos.setText(state + Fmt.hm(this, p) + lag);
        prog.setProgress((int) Math.max(0, Math.min(1000, (p - progStart) * 1000 / Math.max(1, progEnd - progStart))));
        playBtn.setText(pausedByUser ? "▶" : "❚❚");
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE) {
            return super.dispatchKeyEvent(e);
        }
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && e.getRepeatCount() == 0;
        if (first) swallowUp = -1;
        else if (!down && k == swallowUp) {
            swallowUp = -1;
            return true;
        }
        // BACK with the buttons up just hides them; otherwise it leaves.
        if (k == KeyEvent.KEYCODE_BACK) {
            if (controls && vis(bar)) {
                if (first) hideBarNow();
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if (down) bumpBar();
        switch (k) {
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (down) skip(10 * MIN);
                return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (down) skip(-10 * MIN);
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (first) togglePause();
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (first) {
                    int m = PictureSize.cycle(this, ch.id);
                    pv.setResizeMode(PictureSize.resizeMode(m));
                    showMsg("Picture size: " + PictureSize.name(m));
                    h.postDelayed(() -> msg.setVisibility(View.GONE), 2500);
                }
                return true;
            default:
                break;
        }
        if (controls && vis(bar)) {
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (first) leaveControls();
                return true;
            }
            return super.dispatchKeyEvent(e);  // ◀ ▶ move between the buttons, OK presses one
        }
        if (controls) leaveControls();  // the bar timed out
        if (!down) return true;
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                skip(MIN);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                skip(-MIN);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                skip(10 * MIN);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                skip(-10 * MIN);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (first) {
                    swallowUp = k;
                    // After an error the recording waits: OK tries again from where it stopped.
                    if (pausedByUser && msg.getVisibility() == View.VISIBLE && player != null
                            && player.getPlaybackState() == Player.STATE_IDLE) playAt(position());
                    else showControls();
                }
                return true;
            default:
                showBar();
                return true;
        }
    }

    private static boolean vis(View v) {
        return v.getVisibility() == View.VISIBLE;
    }
}

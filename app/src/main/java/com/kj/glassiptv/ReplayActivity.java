package com.kj.glassiptv;

import android.app.Activity;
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
 * Catch-up player. Recording servers only start a replay at a whole minute and give no usable length,
 * so skipping re-requests the recording from the new minute instead of seeking inside the stream.
 */
@OptIn(markerClass = UnstableApi.class)
public class ReplayActivity extends Activity {
    static final String EXTRA_CHANNEL = "channel", EXTRA_START = "start", EXTRA_END = "end", EXTRA_TITLE = "title";
    private static final String TAG = "GlassIPTV";
    private static final long MIN = 60_000L;

    private Channel ch;
    private long progStart, progEnd;
    /** Clock time the current stream started at, and where to continue after a pause/return. */
    private long segStart, resumeAt = -1;
    /** Which link style the provider answers (0 = /timeshift/ path, 1 = timeshift.php); -1 = not probed. */
    private int style = -1;
    private boolean hls;
    private long pendingTarget = -1;
    private boolean pausedByUser;
    private long pausedAt;

    private ExoPlayer player;
    private PlayerView pv;
    private View bar;
    private TextView title, pos, range, msg;
    private ProgressBar prog;
    private final Handler h = new Handler(Looper.getMainLooper());

    private final Runnable applySkip = () -> {
        long t = pendingTarget;
        pendingTarget = -1;
        if (t >= 0) playAt(t);
    };
    private final Runnable hideBar = () -> {
        if (!pausedByUser) {
            bar.setVisibility(View.GONE);
            title.setVisibility(View.GONE);
        }
    };
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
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
        title = findViewById(R.id.r_title);
        pos = findViewById(R.id.r_pos);
        range = findViewById(R.id.r_range);
        prog = findViewById(R.id.r_prog);
        msg = findViewById(R.id.r_msg);
        pv.setFocusable(false);

        ch = Repo.get(this).byId(getIntent().getStringExtra(EXTRA_CHANNEL));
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
                if (state == Player.STATE_ENDED) finish();
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException e) {
                Log.w(TAG, "replay error " + e.getErrorCodeName());
                showMsg("The recording stopped.\nPress OK to try again from " + Fmt.hm(ReplayActivity.this, position())
                        + ", or BACK to exit.");
                pausedByUser = true;
            }
        });
        pv.setPlayer(player);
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

    /** Latest moment a replay can start: the programme end, but not the last minute (still being recorded). */
    private long latest() {
        return Math.max(progStart, Math.min(progEnd - 30_000, System.currentTimeMillis() - 2 * MIN));
    }

    private long clamp(long t) {
        return Math.max(progStart, Math.min(t, latest()));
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
        pausedByUser = false;
        String url = Vod.catchupUrls(this, ch, new Programme(seg, progEnd, "", ""))[style];
        boolean hadStream = player.getMediaItemCount() > 0;
        player.stop();
        player.clearMediaItems();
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
        pendingTarget = clamp(position() + delta);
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

    private void showMsg(String s) {
        msg.setText(s);
        msg.setVisibility(View.VISIBLE);
    }

    private void showBar() {
        bar.setVisibility(View.VISIBLE);
        title.setVisibility(View.VISIBLE);
        updateBar();
        h.removeCallbacks(hideBar);
        h.postDelayed(hideBar, 5000);
    }

    private void updateBar() {
        if (bar.getVisibility() != View.VISIBLE) return;
        long p = position();
        String state = pausedByUser ? "❚❚  " : pendingTarget >= 0 ? "»  " : "↺  ";
        pos.setText(state + Fmt.hm(this, p));
        prog.setProgress((int) Math.max(0, Math.min(1000, (p - progStart) * 1000 / Math.max(1, progEnd - progStart))));
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE
                || k == KeyEvent.KEYCODE_BACK) {
            return super.dispatchKeyEvent(e);
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                skip(MIN);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                skip(-MIN);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                skip(10 * MIN);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                skip(-10 * MIN);
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (e.getRepeatCount() == 0) {
                    int m = PictureSize.cycle(this, ch.id);
                    pv.setResizeMode(PictureSize.resizeMode(m));
                    showMsg("Picture size: " + PictureSize.name(m));
                    h.postDelayed(() -> msg.setVisibility(View.GONE), 2500);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (e.getRepeatCount() == 0) togglePause();
                return true;
            default:
                showBar();
                return true;
        }
    }
}

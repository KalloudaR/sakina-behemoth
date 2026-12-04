package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.util.Locale;

/** A card over whatever is on, with the adhan; other sound pauses until it ends. */
public class AdhanActivity extends Activity {
    private static final int REMIND_PLAY_MS = 12_500;  // to the end of the first phrase (13.5 s into the recording)
    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaPlayer player;
    private AudioManager audio;
    private boolean shown;
    private final AudioManager.OnAudioFocusChangeListener focus = change -> { };

    @Override
    protected void attachBaseContext(Context base) { super.attachBaseContext(Ui.localized(base)); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        begin();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        begin();
    }

    private void begin() {
        handler.removeCallbacksAndMessages(null);
        if (player != null) player.release();
        boolean remind = getIntent().getBooleanExtra("remind", false);
        show(remind);
        audio = getSystemService(AudioManager.class);
        audio.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            File own = new File(getExternalFilesDir(null), "azan.mp3");
            if (own.isFile()) player.setDataSource(own.getPath());
            else player.setDataSource(this, Uri.parse("android.resource://" + getPackageName() + "/" + R.raw.adhan));
            player.setOnCompletionListener(m -> finish());
            player.setOnErrorListener((m, w, e) -> {
                Log.w("GlassTV", "adhan error " + w);
                finish();
                return true;
            });
            player.prepare();
            if (remind) {
                // Past the quiet opening of the recording.
                player.seekTo(1000);
                for (int k = 0; k <= 20; k++) {  // a short fade over the echo, after the voice has stopped
                    float v = 1 - k / 20f;
                    handler.postDelayed(() -> { if (player != null) player.setVolume(v, v); }, REMIND_PLAY_MS - 600 + k * 30);
                }
                handler.postDelayed(this::finish, REMIND_PLAY_MS);
            }
            player.start();
            Log.i("GlassTV", (remind ? "reminder" : "adhan") + " playing, " + (remind ? REMIND_PLAY_MS : player.getDuration()) / 1000 + " s");
        } catch (Exception e) {
            Log.w("GlassTV", "adhan failed", e);
            handler.postDelayed(this::finish, 10000);
        }
    }

    private void show(boolean remind) {
        FrameLayout root = new FrameLayout(this);
        root.setLayoutDirection(Prefs.arabic(this) ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        LinearLayout card = Ui.row(this, false);
        card.setPadding(Ui.dp(this, 32), Ui.dp(this, 22), Ui.dp(this, 32), Ui.dp(this, 22));
        card.setBackground(Ui.glass(this, 28, 0xE6101420, 0x66FFFFFF));
        TextView call = Ui.text(this, "ٱللَّهُ أَكْبَرُ", 42, Ui.GOLD);
        call.setTypeface(Ui.quran(this));
        call.setIncludeFontPadding(true);
        call.setTextDirection(View.TEXT_DIRECTION_RTL);
        card.addView(call);
        LinearLayout info = Ui.row(this, true);
        LinearLayout.LayoutParams lp = Ui.lp(-2, -2);
        lp.setMarginStart(Ui.dp(this, 36));
        card.addView(info, lp);
        info.addView(Ui.text(this, (remind ? T.REMIND_TITLE : T.ADHAN_TITLE).in(this), 13, Ui.SOFT));
        int p = Math.max(0, Math.min(5, getIntent().getIntExtra("prayer", Prayer.MAGHRIB)));
        long at = getIntent().getLongExtra("at", System.currentTimeMillis());
        TextView name = Ui.text(this, remind ? String.format(Locale.ROOT, T.IN_MINUTES.in(this), Adhan.NAMES[p].in(this), minutes(at)) : Adhan.NAMES[p].in(this) + "   " + Ui.time(this, at), 26, Ui.WHITE);
        name.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        info.addView(name);
        info.addView(Ui.text(this, T.DISMISS.in(this), 12, Ui.SOFT));
        FrameLayout.LayoutParams at2 = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        at2.topMargin = Ui.dp(this, 40);
        root.addView(card, at2);
        setContentView(root);
    }

    private static long minutes(long at) { return Math.max(1, Math.round((at - System.currentTimeMillis()) / 60000.0)); }

    @Override
    public boolean onKeyDown(int k, KeyEvent e) {
        if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
            finish();
            return true;
        }
        return super.onKeyDown(k, e);
    }

    @Override
    protected void onResume() { super.onResume(); shown = true; }

    @Override
    protected void onStop() { super.onStop(); if (shown) finish(); }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (player != null) player.release();
        player = null;
        if (audio != null) audio.abandonAudioFocus(focus);
    }
}

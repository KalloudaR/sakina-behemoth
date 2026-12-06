package com.kj.glassiptv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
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
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Several live channels at once: picture-in-picture, 2 side by side, or a 2×2 grid. */
@OptIn(markerClass = UnstableApi.class)
public class MultiViewActivity extends Activity {
    static final String EXTRA_CHANNEL = "channel", EXTRA_GROUP = "group", EXTRA_MODE = "mode", RESULT_CHANNEL = "result_channel";
    static final int PIP = 0, SPLIT = 1, QUAD = 2;
    private static final String MODE = "multiview_mode";

    private final class Slot {
        FrameLayout box;
        PlayerView pv;
        TextView label;
        ExoPlayer player;
        Channel ch;
    }

    private Repo repo;
    private FrameLayout root;
    private final Slot[] slots = new Slot[4];
    private int mode = SPLIT, sel;
    private View picker, menu;
    private TextView pickerTitle, note;
    private LinearLayout menuList;
    private RecyclerView pickerRv, groupRv;
    private final GroupAdapter gra = new GroupAdapter();
    private List<String> groups = new ArrayList<>();
    private int groupIdx;
    private List<Channel> pickList = new ArrayList<>();
    private final PickAdapter pa = new PickAdapter();
    private float d;

    @Override
    protected void onCreate(Bundle b) {
        Skin.apply(this);
        super.onCreate(b);
        repo = Repo.get(this);
        d = getResources().getDisplayMetrics().density;
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        for (int i = 0; i < 4; i++) slots[i] = makeSlot(i);
        buildOverlays();
        setContentView(root);

        groups = repo.groupNames();
        String g = getIntent().getStringExtra(EXTRA_GROUP);
        groupIdx = Math.max(0, groups.indexOf(g == null ? Repo.G_ALL : g));
        Channel first = repo.byId(getIntent().getStringExtra(EXTRA_CHANNEL));
        slots[0].ch = first;
        sel = first == null ? 0 : 1;
        mode = getIntent().getIntExtra(EXTRA_MODE, Prefs.app(this).getInt(MODE, SPLIT));
        if (mode < PIP || mode > QUAD) mode = SPLIT;
        applyLayout();
        int max = maxStreams();
        if (max == 1) showNote("Your plan allows 1 stream at a time – the provider may refuse a second screen.");
        else if (mode == QUAD && max > 0 && max < 4) showNote("Your plan allows " + max + " streams at a time – some screens may be refused.");
        root.post(this::openPicker);
    }

    @Override
    protected void onResume() {
        super.onResume();
        IpadServer.tvTakes(this, "*");
        for (Slot s : slots) if (s.ch != null && visible(s) && s.player == null) start(s);
        updateAudio();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if ("*".equals(IpadServer.tvOn)) IpadServer.tvOn = null;
        for (Slot s : slots) stop(s);
    }

    // ------------------------------------------------------------------ slots

    private Slot makeSlot(int i) {
        Slot s = new Slot();
        s.box = new FrameLayout(this);
        s.box.setBackgroundColor(0xFF05070B);
        s.pv = new PlayerView(this);
        s.pv.setUseController(false);
        s.pv.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS);
        s.pv.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        s.pv.setFocusable(false);
        // Later slots can sit on top of slot 0 (picture-in-picture): their video surface must be above it.
        if (i > 0 && s.pv.getVideoSurfaceView() instanceof SurfaceView) {
            ((SurfaceView) s.pv.getVideoSurfaceView()).setZOrderMediaOverlay(true);
        }
        s.box.addView(s.pv, new FrameLayout.LayoutParams(-1, -1));
        s.label = new TextView(this);
        s.label.setTextColor(Color.WHITE);
        s.label.setTextSize(14);
        s.label.setShadowLayer(6, 0, 0, Color.BLACK);
        s.label.setPadding(dp(10), dp(6), dp(10), dp(6));
        s.box.addView(s.label, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));
        root.addView(s.box);
        return s;
    }

    private boolean visible(Slot s) {
        return s.box.getVisibility() == View.VISIBLE;
    }

    private int count() {
        return mode == QUAD ? 4 : 2;
    }

    private void applyLayout() {
        int w = getResources().getDisplayMetrics().widthPixels, h = getResources().getDisplayMetrics().heightPixels;
        for (int i = 0; i < 4; i++) {
            Slot s = slots[i];
            FrameLayout.LayoutParams lp;
            if (i >= count()) {
                s.box.setVisibility(View.GONE);
                stop(s);
                continue;
            }
            if (mode == PIP) {
                lp = i == 0 ? new FrameLayout.LayoutParams(-1, -1)
                        : new FrameLayout.LayoutParams(w * 3 / 10, w * 3 / 10 * 9 / 16, Gravity.BOTTOM | Gravity.END);
                if (i == 1) lp.setMargins(0, 0, dp(28), dp(28));
            } else if (mode == SPLIT) {
                lp = new FrameLayout.LayoutParams(w / 2, w / 2 * 9 / 16, Gravity.CENTER_VERTICAL | (i == 0 ? Gravity.START : Gravity.END));
            } else {
                lp = new FrameLayout.LayoutParams(w / 2, h / 2, (i < 2 ? Gravity.TOP : Gravity.BOTTOM) | (i % 2 == 0 ? Gravity.START : Gravity.END));
            }
            s.box.setLayoutParams(lp);
            s.box.setVisibility(View.VISIBLE);
            if (s.ch != null && s.player == null) start(s);
        }
        if (sel >= count()) sel = 0;
        // Keep the overlays above the video boxes.
        picker.bringToFront();
        menu.bringToFront();
        note.bringToFront();
        refreshLabels();
        updateAudio();
    }

    private void refreshLabels() {
        for (int i = 0; i < 4; i++) {
            Slot s = slots[i];
            boolean on = i == sel;
            s.label.setText(s.ch == null ? "Press OK for the channel list" : s.ch.number + "  " + s.ch.name + (on ? "   🔊" : ""));
            GradientDrawable border = new GradientDrawable();
            border.setColor(Color.TRANSPARENT);
            border.setStroke(dp(on ? 4 : 1), on ? Skin.color(this, R.attr.skAccent) : 0x33FFFFFF);
            s.box.setForeground(border);
        }
    }

    private void start(Slot s) {
        stop(s);
        if (s.ch == null) return;
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(Providers.agent(this, s.ch.prov)).setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(12000).setReadTimeoutMs(8000);
        // Default TS parsing (the mid-GOP start options hang the Fire TV hardware decoder).
        DefaultExtractorsFactory ex = new DefaultExtractorsFactory();
        // Smaller buffers than full screen: several streams share the stick's memory.
        DefaultLoadControl lc = new DefaultLoadControl.Builder().setBufferDurationsMs(8000, 20000, 2000, 4000).build();
        ExoPlayer p = new ExoPlayer.Builder(this, new DefaultRenderersFactory(this).setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER))
                .setMediaSourceFactory(new DefaultMediaSourceFactory(http, ex)).setLoadControl(lc).build();
        final Slot slot = s;
        p.addListener(new Player.Listener() {
            @Override
            public void onPlayerError(@NonNull PlaybackException e) {
                Log.w("GlassIPTV", "multiview slot error " + e.getErrorCodeName());
                String why;
                switch (e.errorCode) {
                    case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
                    case PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES:
                        why = "Not enough video decoders on this device for this many screens";
                        break;
                    case PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS:
                        why = "Refused by the provider (connection limit reached?)";
                        break;
                    default:
                        why = "Stream unavailable";
                }
                slot.label.setText((slot.ch == null ? "" : slot.ch.name + "\n") + why);
            }
        });
        MediaItem.Builder mb = new MediaItem.Builder().setUri(s.ch.url);
        if (s.ch.url.toLowerCase(Locale.ROOT).contains(".m3u8")) mb.setMimeType(MimeTypes.APPLICATION_M3U8);
        p.setMediaItem(mb.build());
        s.pv.setPlayer(p);
        p.prepare();
        p.play();
        s.player = p;
    }

    private void stop(Slot s) {
        if (s.player != null) {
            s.pv.setPlayer(null);
            s.player.release();
            s.player = null;
        }
    }

    private void updateAudio() {
        for (int i = 0; i < 4; i++) if (slots[i].player != null) slots[i].player.setVolume(i == sel ? 1f : 0f);
    }

    private void select(int i) {
        if (i < 0 || i >= count() || i == sel) return;
        sel = i;
        refreshLabels();
        updateAudio();
    }

    private void move(int k) {
        if (mode == PIP || mode == SPLIT) {
            if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_UP) select(0);
            else select(1);
            return;
        }
        int r = sel / 2, c = sel % 2;
        if (k == KeyEvent.KEYCODE_DPAD_LEFT) c = 0;
        if (k == KeyEvent.KEYCODE_DPAD_RIGHT) c = 1;
        if (k == KeyEvent.KEYCODE_DPAD_UP) r = 0;
        if (k == KeyEvent.KEYCODE_DPAD_DOWN) r = 1;
        select(r * 2 + c);
    }

    // ------------------------------------------------------------------ overlays

    private void buildOverlays() {
        // Channel picker (left side).
        LinearLayout pk = new LinearLayout(this);
        pk.setOrientation(LinearLayout.VERTICAL);
        // Denser than the other panels: the screens' own names sit right behind this list.
        pk.setBackgroundColor(Glass.panel(this) & 0xFFFFFF | 0xD8000000);
        pk.setPadding(dp(10), dp(18), dp(10), 0);
        pickerTitle = new TextView(this);
        pickerTitle.setTextColor(Color.WHITE);
        pickerTitle.setTextSize(16);
        pickerTitle.setPadding(dp(10), 0, dp(10), dp(10));
        pickerTitle.setShadowLayer(6, 0, 0, Color.BLACK);
        pk.addView(pickerTitle);
        TextView hint = new TextView(this);
        hint.setText("◀  groups      ▶  channels      OK  watch here      ☰  2 / 4 / PiP      BACK  close");
        hint.setTextColor(0xFFD5DBE4);
        hint.setTextSize(13);
        hint.setShadowLayer(6, 0, 0, Color.BLACK);
        hint.setPadding(dp(10), 0, dp(10), dp(10));
        pk.addView(hint);
        LinearLayout cols = new LinearLayout(this);
        groupRv = new RecyclerView(this);
        groupRv.setLayoutManager(new LinearLayoutManager(this));
        groupRv.setAdapter(gra);
        groupRv.setItemAnimator(null);
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(dp(270), -1);
        gl.rightMargin = dp(12);
        cols.addView(groupRv, gl);
        pickerRv = new RecyclerView(this);
        pickerRv.setLayoutManager(new LinearLayoutManager(this));
        pickerRv.setAdapter(pa);
        pickerRv.setItemAnimator(null);
        cols.addView(pickerRv, new LinearLayout.LayoutParams(0, -1, 1));
        pk.addView(cols, new LinearLayout.LayoutParams(-1, -1));
        picker = pk;
        picker.setVisibility(View.GONE);
        root.addView(picker, new FrameLayout.LayoutParams(dp(700), -1, Gravity.START));

        // Options menu (right side).
        LinearLayout mn = new LinearLayout(this);
        mn.setOrientation(LinearLayout.VERTICAL);
        mn.setBackgroundColor(Glass.panel(this));
        mn.setPadding(dp(20), dp(30), dp(20), 0);
        TextView t = new TextView(this);
        t.setText("Multi-view");
        t.setTextColor(Color.WHITE);
        t.setTextSize(22);
        t.setPadding(dp(16), 0, 0, dp(12));
        mn.addView(t);
        menuList = new LinearLayout(this);
        menuList.setOrientation(LinearLayout.VERTICAL);
        mn.addView(menuList);
        menu = mn;
        menu.setVisibility(View.GONE);
        root.addView(menu, new FrameLayout.LayoutParams(dp(360), -1, Gravity.END));

        note = new TextView(this);
        note.setTextColor(Color.WHITE);
        note.setTextSize(15);
        note.setBackgroundResource(R.drawable.card_bg);
        note.setPadding(dp(18), dp(10), dp(18), dp(10));
        note.setVisibility(View.GONE);
        FrameLayout.LayoutParams nl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        nl.topMargin = dp(20);
        root.addView(note, nl);
    }

    private void showNote(String s) {
        note.setText(s);
        note.setVisibility(View.VISIBLE);
        note.bringToFront();
        note.removeCallbacks(hideNote);
        note.postDelayed(hideNote, 6000);
    }

    private final Runnable hideNote = () -> note.setVisibility(View.GONE);

    private void openPicker() {
        groups = repo.groupNames();
        groupIdx = Math.max(0, Math.min(groupIdx, groups.size() - 1));
        if (repo.group(groups.get(groupIdx)).isEmpty()) groupIdx = Math.max(0, groups.indexOf(Repo.G_ALL));
        gra.notifyDataSetChanged();
        loadPickGroup();
        picker.setVisibility(View.VISIBLE);
        picker.bringToFront();
        hideNote.run();
        ((LinearLayoutManager) groupRv.getLayoutManager()).scrollToPositionWithOffset(groupIdx, dp(140));
        if (pickList.isEmpty()) focus(groupRv, groupIdx);
        else focus(pickerRv, currentRow());
    }

    private void openRecent() {
        groupIdx = Math.max(0, groups.indexOf(Repo.G_RECENT));
        openPicker();
    }

    private void closePicker() {
        root.removeCallbacks(browse);
        picker.setVisibility(View.GONE);
        showNote("◀ ▶  choose a screen        OK  channel list        ☰  2 / 4 / PiP and options");
    }

    /** Where the channel that is on this screen sits in the list. */
    private int currentRow() {
        Channel cur = slots[sel].ch;
        for (int k = 0; cur != null && k < pickList.size(); k++) if (pickList.get(k).id.equals(cur.id)) return k;
        return 0;
    }

    private void loadPickGroup() {
        String g = groups.get(groupIdx);
        pickList = new ArrayList<>(repo.group(g));
        pa.notifyDataSetChanged();
        gra.notifyItemRangeChanged(0, groups.size(), "sel");
        pickerTitle.setText("Screen " + (sel + 1) + "   ·   " + g + "   ·   " + pickList.size());
        if (!pickList.isEmpty()) ((LinearLayoutManager) pickerRv.getLayoutManager()).scrollToPositionWithOffset(currentRow(), dp(120));
    }

    private void focus(RecyclerView rv, int pos) {
        RecyclerView.Adapter<?> ad = rv.getAdapter();
        if (ad == null || pos < 0 || pos >= ad.getItemCount()) return;
        ((LinearLayoutManager) rv.getLayoutManager()).scrollToPositionWithOffset(pos, Math.max(0, rv.getHeight() / 2 - dp(40)));
        focusWhenLaidOut(rv, pos, 8);
    }

    private void focusWhenLaidOut(RecyclerView rv, int pos, int tries) {
        rv.postDelayed(() -> {
            if (picker.getVisibility() != View.VISIBLE) return;
            RecyclerView.ViewHolder vh = rv.isComputingLayout() || rv.hasPendingAdapterUpdates()
                    ? null : rv.findViewHolderForAdapterPosition(pos);
            if (vh != null && vh.itemView.isAttachedToWindow()) vh.itemView.requestFocus();
            else if (tries > 0) focusWhenLaidOut(rv, pos, tries - 1);
        }, 40);
    }

    /** The group the remote rests on, shown in the channel column after a short pause. */
    private int browsing = -1;
    private final Runnable browse = () -> {
        if (!groupRv.hasFocus() || browsing < 0 || browsing >= groups.size() || browsing == groupIdx) return;
        groupIdx = browsing;
        loadPickGroup();
    };

    private void toChannels(int group) {
        root.removeCallbacks(browse);
        if (group >= 0 && group < groups.size() && group != groupIdx) {
            groupIdx = group;
            loadPickGroup();
        }
        if (pickList.isEmpty()) showNote(groups.get(groupIdx) + " is empty");
        else focus(pickerRv, currentRow());
    }

    /** Up and Down go round in both columns; Left and Right change column. */
    private boolean pickerKey(int k, boolean down) {
        boolean inGroups = groupRv.hasFocus();
        RecyclerView rv = inGroups ? groupRv : pickerRv;
        View f = rv.getFocusedChild();
        int pos = f == null ? -1 : rv.getChildAdapterPosition(f), n = inGroups ? groups.size() : pickList.size();
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (down && !inGroups) focus(groupRv, groupIdx);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down && inGroups) toChannels(pos);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (pos == 0) {
                    if (down) focus(rv, n - 1);
                    return true;
                }
                return pos < 0;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (pos == n - 1) {
                    if (down) focus(rv, 0);
                    return true;
                }
                return pos < 0;
            default:
                return false;
        }
    }

    private void pick(Channel c) {
        Slot s = slots[sel];
        s.ch = c;
        closePicker();
        start(s);
        refreshLabels();
        updateAudio();
    }

    private void showMenu() {
        note.removeCallbacks(hideNote);
        hideNote.run();
        menuList.removeAllViews();
        addMenu("Channel list for screen " + (sel + 1), this::openPicker);
        addMenu("Recent channels for screen " + (sel + 1), this::openRecent);
        addMenu((mode == SPLIT ? "✓   " : "       ") + "2 screens side by side", () -> setMode(SPLIT));
        addMenu((mode == QUAD ? "✓   " : "       ") + "4 screens  (2 × 2)", () -> setMode(QUAD));
        addMenu((mode == PIP ? "✓   " : "       ") + "Picture-in-picture", () -> setMode(PIP));
        if (mode == PIP) addMenu("Swap big and small picture", this::swap);
        if (slots[sel].ch != null) addMenu("Full screen: " + slots[sel].ch.name, this::finishWithSelected);
        addMenu("Close multi-view", this::finishWithSelected);
        menu.setVisibility(View.VISIBLE);
        menu.bringToFront();
        menuList.getChildAt(2 + (mode == SPLIT ? 0 : mode == QUAD ? 1 : 2)).requestFocus();  // the layout on now
    }

    private void addMenu(String label, Runnable r) {
        TextView tv = (TextView) getLayoutInflater().inflate(R.layout.item_menu, menuList, false);
        tv.setText(label);
        tv.setOnClickListener(v -> {
            menu.setVisibility(View.GONE);
            r.run();
        });
        menuList.addView(tv);
    }

    /** Streams allowed at once (all providers' plans added up in the combined view); 0 = not known. */
    private int maxStreams() {
        int sum = 0;
        for (String id : Providers.activeIds(this)) {
            int n = Providers.prefs(this, id).getInt(Prefs.MAX_CONNS, 0);
            if (n <= 0) return 0;
            sum += n;
        }
        return sum;
    }

    private void setMode(int m) {
        mode = m;
        Prefs.app(this).edit().putInt(MODE, m).apply();
        applyLayout();
        if (m == QUAD) {
            int max = maxStreams();
            if (max > 0 && max < 4) showNote("Your plan allows " + max + " streams at a time – some screens may be refused.");
        }
    }

    private void swap() {
        Channel a = slots[0].ch;
        slots[0].ch = slots[1].ch;
        slots[1].ch = a;
        start(slots[0]);
        start(slots[1]);
        refreshLabels();
        updateAudio();
    }

    private void finishWithSelected() {
        Channel c = slots[sel].ch != null ? slots[sel].ch : slots[0].ch;
        if (c != null) setResult(RESULT_OK, new Intent().putExtra(RESULT_CHANNEL, c.id));
        finish();
    }

    // ------------------------------------------------------------------ keys

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE) {
            return super.dispatchKeyEvent(e);
        }
        boolean first = e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0;
        if (picker.getVisibility() == View.VISIBLE) {
            if (k == KeyEvent.KEYCODE_BACK) {
                if (first) closePicker();
                return true;
            }
            if (k == KeyEvent.KEYCODE_MENU) {  // the layouts and options
                if (first) {
                    closePicker();
                    showMenu();
                }
                return true;
            }
            if (pickerKey(k, e.getAction() == KeyEvent.ACTION_DOWN)) return true;
            return super.dispatchKeyEvent(e);
        }
        if (menu.getVisibility() == View.VISIBLE) {
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_MENU) {
                if (first) menu.setVisibility(View.GONE);
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (first) move(k);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (first) openPicker();
                return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (first) openRecent();
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (first) showMenu();
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (first) finishWithSelected();
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    private int dp(float v) {
        return Math.round(v * d);
    }

    private final class GroupAdapter extends RecyclerView.Adapter<GroupAdapter.VH> {
        final class VH extends RecyclerView.ViewHolder {
            final TextView name, count;

            VH(View v) {
                super(v);
                name = v.findViewById(R.id.g_name);
                count = v.findViewById(R.id.g_count);
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            VH vh = new VH(getLayoutInflater().inflate(R.layout.item_group, parent, false));
            vh.itemView.setOnClickListener(x -> toChannels(vh.getBindingAdapterPosition()));
            vh.itemView.setOnFocusChangeListener((x, has) -> {
                if (!has) return;
                browsing = vh.getBindingAdapterPosition();
                root.removeCallbacks(browse);
                root.postDelayed(browse, 300);
            });
            return vh;
        }

        @Override
        public void onBindViewHolder(@NonNull VH vh, int pos) {
            String g = groups.get(pos);
            vh.name.setText(g);
            vh.count.setText(String.valueOf(repo.group(g).size()));
            vh.itemView.setActivated(pos == groupIdx);
        }

        @Override
        public int getItemCount() {
            return groups.size();
        }
    }

    private final class PickAdapter extends RecyclerView.Adapter<PickAdapter.VH> {
        final class VH extends RecyclerView.ViewHolder {
            final TextView num, name, now;
            final ImageView logo;
            Channel c;

            VH(View v) {
                super(v);
                num = v.findViewById(R.id.c_num);
                name = v.findViewById(R.id.c_name);
                now = v.findViewById(R.id.c_now);
                logo = v.findViewById(R.id.c_logo);
                v.findViewById(R.id.c_prog).setVisibility(View.GONE);
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            View v = getLayoutInflater().inflate(R.layout.item_channel, parent, false);
            VH vh = new VH(v);
            v.setOnClickListener(x -> {
                if (vh.c != null) pick(vh.c);
            });
            return vh;
        }

        @Override
        public void onBindViewHolder(@NonNull VH vh, int pos) {
            Channel c = pickList.get(pos);
            vh.c = c;
            vh.num.setText(String.valueOf(c.number));
            vh.name.setText(c.name);
            Programme p = repo.epg.now(c, System.currentTimeMillis());
            vh.now.setText(p == null ? "" : p.title);
            vh.now.setVisibility(p == null ? View.GONE : View.VISIBLE);
            if (c.logo.isEmpty()) {
                Glide.with(MultiViewActivity.this).clear(vh.logo);
                vh.logo.setImageDrawable(null);
            } else Glide.with(MultiViewActivity.this).load(c.logo).fitCenter().into(vh.logo);
        }

        @Override
        public int getItemCount() {
            return pickList.size();
        }
    }
}

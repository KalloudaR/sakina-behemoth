package com.kj.glassiptv;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Tracks;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import android.util.Log;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ts.TsExtractor;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

@OptIn(markerClass = UnstableApi.class)
public class PlayerActivity extends Activity implements Repo.Listener, RecordService.Listener {
    private Repo repo;
    private SharedPreferences sp;
    private String provId;
    private final Handler h = new Handler(Looper.getMainLooper());

    private ExoPlayer player;
    private PlayerView pv;
    private View banner, panel, guide, menu, details;
    private TextView status, note, numEntry, bName, bNow, bNext, bClock, groupTitle;
    private TextView dTitle, dTime, dDesc, dNext, gChannel, gTitle, gTime, gDesc;
    private ImageView bLogo;
    private ProgressBar bProg;
    private RecyclerView groupsRv, channelsRv, progsRv;
    /** ▶ on a channel in the list: its programmes, to replay an earlier one or record a later one. */
    private View panelGroups, panelInfo, progsBox;
    private TextView progsTitle, progsDesc;
    private Channel progsCh;
    private List<Programme> progsList = new ArrayList<>();
    private final ProgAdapter pa = new ProgAdapter();
    private static final int REQ_REPLAY = 41;
    private LinearLayout menuList;
    private EpgGridView grid;
    private RecentStrip recent;

    private Channel cur, prev, focused;
    private String curGroup;
    private List<String> groupList = new ArrayList<>();
    private java.util.Set<String> hidG = new HashSet<>();  // groups hidden with "Hide & reorder groups"
    private List<Channel> allSrc, allCache;               // "All channels" without the hidden groups
    private List<Channel> panelList = new ArrayList<>();
    private final GroupAdapter ga = new GroupAdapter();
    private final ChannelAdapter ca = new ChannelAdapter();
    private boolean started;
    private int retries;
    private long backAt;
    private final StringBuilder digits = new StringBuilder();
    private String pendingGroup;
    private long groupKeyAt;
    private android.widget.EditText liveSearch;
    private String searchQ;  // while the channel list shows search results: what was searched, else null
    private java.util.Map<String, Programme> searchWhy = new java.util.HashMap<>();
    private int searchGen;
    private boolean focusResults;
    private final java.util.concurrent.ExecutorService searchBg = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final ArrayList<SavedSearch.Hit> pendingNews = new ArrayList<>();
    private Intro intro;  // the fire intro while it plays; live TV starts when it ends  // when ◀ opened the channel list: a quick second ◀ opens the ☰ menu
    private int swallowUp = -1;
    private static final String TAG = "GlassIPTV";
    private long stateSince, renderedAt;
    private int watchdogFixes;
    private long pausedAt = -10_000;

    private final Runnable hideBanner = () -> banner.setVisibility(View.GONE);
    private final Runnable hidePanelR = () -> {
        if (TvKeyboard.showing()) bumpPanel();  // still typing a search
        else hidePanel();
    };
    private final Runnable hideNote = () -> note.setVisibility(View.GONE);
    private final Runnable tuneDigits = this::tuneDigits;
    private final Runnable applyGroup = () -> {
        if (pendingGroup != null && !pendingGroup.equals(curGroup) && !isLibrary(pendingGroup) && !G_EDIT.equals(pendingGroup)
                && !G_SEARCH.equals(pendingGroup)) setGroup(pendingGroup, false);
    };
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refreshTimes();
            h.postDelayed(this, 30_000);
        }
    };

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        Skin.apply(this);
        super.onCreate(b);
        repo = Repo.get(this);
        sp = Prefs.get(this);
        provId = Providers.active(this);
        setContentView(R.layout.activity_player);

        pv = findViewById(R.id.player);
        pv.setFocusable(false);
        pv.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        status = findViewById(R.id.status);
        note = findViewById(R.id.note);
        numEntry = findViewById(R.id.num_entry);
        banner = findViewById(R.id.banner);
        bLogo = findViewById(R.id.b_logo);
        bName = findViewById(R.id.b_name);
        bNow = findViewById(R.id.b_now);
        bNext = findViewById(R.id.b_next);
        bClock = findViewById(R.id.b_clock);
        bProg = findViewById(R.id.b_prog);
        panel = findViewById(R.id.panel);
        groupsRv = findViewById(R.id.groups);
        channelsRv = findViewById(R.id.channels);
        progsRv = findViewById(R.id.progs);
        panelGroups = findViewById(R.id.panel_groups);
        panelInfo = findViewById(R.id.panel_info);
        progsBox = findViewById(R.id.panel_progs);
        progsTitle = findViewById(R.id.progs_title);
        progsDesc = findViewById(R.id.progs_desc);
        groupTitle = findViewById(R.id.group_title);
        details = findViewById(R.id.details);
        dTitle = findViewById(R.id.d_title);
        dTime = findViewById(R.id.d_time);
        dDesc = findViewById(R.id.d_desc);
        dNext = findViewById(R.id.d_next);
        guide = findViewById(R.id.guide);
        grid = findViewById(R.id.grid);
        gChannel = findViewById(R.id.g_channel);
        // These single lines scroll in a loop when they're too long (marquee in activity_player.xml).
        for (TextView t : new TextView[]{bName, bNow, bNext, dNext, gChannel}) t.setSelected(true);
        gTitle = findViewById(R.id.g_title);
        gTime = findViewById(R.id.g_time);
        gDesc = findViewById(R.id.g_desc);
        menu = findViewById(R.id.menu);
        menuList = findViewById(R.id.menu_list);
        liveSearch = findViewById(R.id.live_search);
        liveSearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b2, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b2, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                if (searchQ == null) return;
                h.removeCallbacks(liveSearchR);
                h.postDelayed(liveSearchR, 350);
                bumpPanel();
            }
        });
        liveSearch.setOnEditorActionListener((v, id, ev) -> {
            liveSearchDone();
            return true;
        });
        // OK opens the keyboard (with ★ Save); ▼ goes to the results, ◀ to the groups.
        TvKeyboard.attach(this, liveSearch, (v, k, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            bumpPanel();
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (!panelList.isEmpty()) focusPos(channelsRv, 0);
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                focusPos(groupsRv, groupList.indexOf(G_SEARCH));
                return true;
            }
            return k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_RIGHT;
        }, this::liveSearchDone, true);
        // A damaged feed makes the library log hundreds of warnings a second, which costs time and buries ours.
        androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_ERROR);
        if (IpadServer.enabled(this)) IpadService.start(this);
        applyGlass();

        groupsRv.setLayoutManager(new LinearLayoutManager(this));
        groupsRv.setAdapter(ga);
        groupsRv.setItemAnimator(null);
        channelsRv.setLayoutManager(new LinearLayoutManager(this));
        channelsRv.setAdapter(ca);
        channelsRv.setItemAnimator(null);
        progsRv.setLayoutManager(new LinearLayoutManager(this));
        progsRv.setAdapter(pa);
        progsRv.setItemAnimator(null);

        grid.setup(repo, new EpgGridView.Callback() {
            @Override
            public void onPick(Channel c, Programme p, long s, long e) {
                long now = System.currentTimeMillis();
                if (e <= now) {
                    // No guide data for this time: replay the highlighted half hour itself.
                    replay(c, p != null ? p : new Programme(s, e, "Recording", ""));
                    return;
                }
                if (s > now) {
                    toggleRecording(c, p, s, e);
                    return;
                }
                if (cur != null && cur.id.equals(c.id)) hideGuide();
                else play(c);
            }

            @Override
            public void onSelect(Channel c, Programme p, long s, long e) {
                showGuideInfo(c, p, s, e);
            }

            @Override
            public void onMenu(Channel c, Programme p, long s, long e) {
                showProgrammeMenu(c, p, s, e);
            }
        });

        recent = new RecentStrip(this, repo, this::play);
        curGroup = sp.getString(Prefs.GROUP, Repo.G_ALL);
        loadHidden();
        repo.addListener(this);
        RecordService.addListener(this);
        Recorder.rearmAll(this);
        if (b == null && repo.configured() && Intro.on(this)) intro = new Intro(this, this::afterIntro);
        // A newer version on GitHub: ask, but not while recording (installing restarts the app).
        if (b == null) h.postDelayed(() -> {
            if (!isFinishing() && RecordService.active() == null) Update.auto(this, false);
        }, 15_000);
    }

    private void afterIntro() {
        intro = null;
        if (started) begin();
    }

    /** A 1-connection plan can't record and play live at the same time. */
    private boolean recordingBlocksLive() {
        Recorder.Rec r = RecordService.active();
        // A recording from another provider uses that provider's connection, not this one's.
        if (r == null) return false;
        String prov = cur != null ? cur.prov : Providers.activeIds(this).isEmpty() ? Providers.FIRST : Providers.activeIds(this).get(0);
        return (r.provider.isEmpty() || r.provider.equals(prov))
                && Providers.prefs(this, prov).getInt(Prefs.MAX_CONNS, 0) == 1;
    }

    /** The picture comes from the recording that is running, not from a stream of its own. */
    private boolean following;

    /** The channel being recorded, if its picture can be shown from the recording; otherwise null. */
    private Channel recordedChannel() {
        Recorder.Rec r = RecordService.active();
        if (r == null || r.url.toLowerCase(Locale.ROOT).contains(".m3u8")) return null;
        return repo.byId(r.channelId);
    }

    /** To be watched as soon as the recording has stopped. */
    private Channel afterRecording;
    private android.app.AlertDialog recordingAsk;

    /**
     * The recording has the plan's only stream: keep it, or stop it and watch {@code want}?
     * Asked when a recording takes over from another channel, and when another channel is chosen meanwhile.
     */
    private void askRecording(Channel want, boolean starting) {
        Recorder.Rec r = RecordService.active();
        if (r == null || isFinishing()) return;
        if (recordingAsk != null) recordingAsk.dismiss();
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("●  Recording " + r.channelName + " until " + Fmt.hm(this, r.recordUntil()))
                .setMessage("Your plan allows 1 stream at a time, so only the channel being recorded can be watched meanwhile.")
                .setPositiveButton("Keep recording", null)
                .setNegativeButton("■ Stop it, watch " + want.name, (x, w) -> {
                    Recorder.Rec now = RecordService.active();
                    if (now == null || now.id != r.id) return;  // ended while this was open
                    afterRecording = want;
                    Recorder.cancel(this, now.id);
                    note("Stopping the recording – what was recorded is kept in Recordings", false);
                })
                .create();
        recordingAsk = d;
        d.setOnDismissListener(x -> {
            if (recordingAsk == d) recordingAsk = null;
        });
        d.show();
        // Whoever is not there to answer keeps the recording.
        if (starting) h.postDelayed(() -> {
            if (d.isShowing()) d.dismiss();
        }, 30_000);
    }

    private void showRecordingStatus() {
        Recorder.Rec r = RecordService.active();
        if (r == null) return;
        if (recordedChannel() != null) return;  // its picture is shown instead
        if (vis(guide) || vis(menu) || vis(panel)) {  // the card would cover them
            hideStatus();
            return;
        }
        showStatus("●  Recording " + r.channelName + " until " + Fmt.hm(this, r.recordUntil())
                + "\nYour plan allows 1 stream at a time, so live TV is paused until it finishes."
                + "\n\n☰ → Stop recording to watch now, or ☰ → Recordings.");
        status.setTag("rec");
    }

    /** Shows or hides the recording card as the guide and the menus close and open. */
    private void recordingCard() {
        if (RecordService.active() != null && recordingBlocksLive()) showRecordingStatus();
    }

    @Override
    public void onRecordingChanged(Recorder.Rec active) {
        if (!started) return;
        if (active != null && recordingBlocksLive()) {
            Channel c = recordedChannel();
            if (c == null) {
                h.removeCallbacks(connect);
                releasePlayer();
                showRecordingStatus();
            } else if (!following || cur == null || !cur.id.equals(c.id)) {
                if (cur == null || cur.id.equals(c.id)) {
                    note("●  Recording " + active.channelName + " until " + Fmt.hm(this, active.recordUntil()), false);
                }
                hideStatus();
                pv.setKeepContentOnPlayerReset(true);  // the last picture stays until the recording's begins
                if (cur != null) prepare(cur);
                else play(c);
            }
        } else if (active == null && (following || player == null && !yielded || "rec".equals(status.getTag()))) {
            // Otherwise live TV went on beside the recording, and still does.
            hideStatus();
            if (recordingAsk != null) recordingAsk.dismiss();
            pv.setKeepContentOnPlayerReset(true);
            Channel want = afterRecording;
            afterRecording = null;
            following = false;
            if (want != null) play(want);
            else if (cur != null) prepare(cur);
        }
        if (vis(guide)) grid.refresh();
    }

    /** OK on a programme that hasn't started: schedule it, or cancel it if already scheduled. */
    private void toggleRecording(Channel c, Programme p, long s, long e) {
        Recorder.Rec existing = Recorder.at(this, c.id, s, e);
        if (existing != null) {
            Recorder.cancel(this, existing.id);
            note("Recording cancelled: " + existing.title, false);
        } else if (p == null) {
            recordTimed(c, null, s, e);  // no guide here: choose the times
        } else {
            record(c, p != null ? p.title : c.name, s, e);
        }
        grid.refresh();
    }

    /** Records from {@code s}, or at once if that has passed; says why when it can't. */
    private void record(Channel c, String title, long s, long e) {
        String problem = Recorder.clashText(this, s, e);
        if (problem != null) {
            note("Can't record " + title + ": " + problem, true);
            return;
        }
        boolean now = s <= System.currentTimeMillis();
        String where = Recorder.onUsb(this) ? "the USB drive" : "internal storage";
        Recorder.schedule(this, c, title, s, e);
        note(now ? "●  Recording " + title + " until " + Fmt.hm(this, e + Recorder.POST) + " to " + where
                : "●  Will record " + title + "  ·  " + Fmt.day(s) + " " + Fmt.range(this, s, e) + "\n   to " + where, false);
    }

    private void recordTimed(Channel c, String title, long s, long e) {
        List<Channel> l = vis(guide) ? grid.list() : zapList();
        if (indexOf(l, c) < 0) l = java.util.Collections.singletonList(c);
        new TimedRecord(this, l, c, title, s, e, (ch, t, from, to) -> {
            record(ch, t, from, to);
            grid.refresh();
        }).show();
    }

    /** ☰ in the guide: what can be done with the highlighted programme. */
    private void showProgrammeMenu(Channel c, Programme p, long s, long e) {
        long now = System.currentTimeMillis();
        String name = p != null ? p.title : c.name;
        menuList.removeAllViews();
        if (e > now && s <= now) addMenu("▶  Watch " + c.name, () -> {
            if (cur != null && cur.id.equals(c.id)) hideGuide();
            else play(c);
        });
        if (e <= now && c.archiveDays > 0) addMenu("↺  Replay " + name, () -> replay(c, p != null ? p : new Programme(s, e, "Recording", "")));
        if (e > now) {
            // Without a guide there is no programme to record: only the times.
            Recorder.Rec rec = Recorder.at(this, c.id, s, e);
            if (rec == null && p != null) addMenu(s <= now ? "●  Record until " + Fmt.hm(this, e)
                    : "●  Record  " + Fmt.range(this, s, e), () -> {
                record(c, name, s, e);
                grid.refresh();
            });
            if (rec == null) addMenu("⏱  Record, set the times…", () -> recordTimed(c, p != null ? p.title : null, s, e));
            else addMenu(Recorder.isRunning(rec) ? "■  Stop recording" : "✗  Cancel recording", () -> {
                boolean running = Recorder.isRunning(rec);
                Recorder.cancel(this, rec.id);
                note(running ? "Stopping the recording – what was recorded is kept in Recordings" : "Recording cancelled: " + rec.title, false);
                grid.refresh();
            });
        }
        int n = Recorder.list(this).size();
        addMenu("Recordings" + (n > 0 ? "  (" + n + ")" : ""), () -> startActivity(new Intent(this, RecordingsActivity.class)));
        addMenu("Main menu   ›", () -> {
            hideGuide();
            showMenu();
        });
        openMenu(e > now && s <= now ? 1 : 0);  // on now: OK already watches, so ☰ offers recording first
    }

    private void recordNow() {
        Channel c = cur;
        if (c == null) return;
        long now = System.currentTimeMillis();
        Programme p = repo.epg.now(c, now);
        menuList.removeAllViews();
        if (p != null) addMenu("●  " + p.title + "  (until " + Fmt.hm(this, p.stop) + ")", () -> record(c, p.title, p.start, p.stop));
        addMenu("⏱  Set start and end time…", () -> recordTimed(c, null, now, now + 60 * 60_000L));
        for (int m : new int[]{30, 60, 120, 180}) {
            addMenu("●  " + (m < 60 ? m + " minutes" : m == 60 ? "1 hour" : m / 60 + " hours"), () -> {
                long t = System.currentTimeMillis();
                record(c, p != null ? p.title : c.name, t, t + m * 60_000L);
            });
        }
        addMenu("‹   Back", this::showMenu);
        openMenu(0);
    }

    @Override
    protected void onStart() {
        super.onStart();
        syncProvider();
        started = true;
        if (!repo.configured()) {
            // Reuse an existing setup screen: a second one could not open the phone setup page's port.
            startActivity(new Intent(this, SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
            return;
        }
        repo.start();
        if (cur == null) cur = pickInitial();
        if (intro == null) begin();
    }

    private void begin() {
        if (cur == null) cur = pickInitial();
        if (cur != null) {
            prepare(cur);
            showBanner();
        } else {
            showStatus("Loading channels…");
        }
        h.removeCallbacks(tick);
        h.postDelayed(tick, 30_000);
        h.removeCallbacks(watchdog);
        h.postDelayed(watchdog, 2000);
    }

    @Override
    public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        // No keyboard over the picture. A moment later: the system learns of the focus after this call.
        if (has) getWindow().getDecorView().postDelayed(() -> {
            // Not while the search box has the Fire TV keyboard ("⌨ Fire TV" on ours).
            if (hasWindowFocus() && !(getCurrentFocus() instanceof android.widget.EditText)) TvKeyboard.hideSystem(this);
        }, 300);
        if (has && !pendingNews.isEmpty()) {
            h.removeCallbacks(newsR);
            h.postDelayed(newsR, 1500);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Close the live stream before the next screen (movie, replay, multi-view) opens its own:
        // one-connection plans refuse or stall overlapping streams.
        pausedAt = SystemClock.uptimeMillis();
        started = false;
        if (recordingAsk != null) recordingAsk.dismiss();
        afterRecording = null;
        h.removeCallbacks(tick);
        h.removeCallbacks(watchdog);
        h.removeCallbacks(connect);
        h.removeCallbacks(savedCheck);
        releasePlayer();
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncProvider();
        h.removeCallbacks(savedCheck);
        h.postDelayed(savedCheck, 60_000);
        if (!started && repo.configured()) {
            started = true;
            if (intro != null) return;
            if (cur == null) cur = pickInitial();
            if (cur != null) prepare(cur);
            h.removeCallbacks(tick);
            h.postDelayed(tick, 30_000);
            h.removeCallbacks(watchdog);
            h.postDelayed(watchdog, 2000);
        }
    }

    @Override
    protected void onStop() {
        if (intro != null) {
            intro.cancel();
            intro = null;
        }
        super.onStop();
        started = false;
        h.removeCallbacks(tick);
        h.removeCallbacks(watchdog);
        releasePlayer();
    }

    @Override
    protected void onDestroy() {
        repo.removeListener(this);
        RecordService.removeListener(this);
        h.removeCallbacksAndMessages(null);
        releasePlayer();
        super.onDestroy();
    }

    /** The provider can change while this screen is in the background (Back out of a new one): follow it. */
    private void syncProvider() {
        String id = Providers.active(this);
        if (id.equals(provId)) return;
        provId = id;
        sp = Prefs.get(this);
        cur = prev = focused = null;
        curGroup = sp.getString(Prefs.GROUP, Repo.G_ALL);
        loadHidden();
    }

    private Channel pickInitial() {
        Channel c = repo.byId(sp.getString(Prefs.LAST, ""));
        if (c != null) return c;
        List<Channel> l = chans(curGroup);
        if (!l.isEmpty()) return l.get(0);
        return repo.channels.isEmpty() ? null : repo.channels.get(0);
    }

    // ------------------------------------------------------------------ repo events

    @Override
    public void onChannels() {
        syncProvider();
        Channel upd = cur == null ? null : repo.byId(cur.id);
        if (upd == null) upd = pickInitial();
        boolean changed = upd != null && (cur == null || !cur.url.equals(upd.url));
        cur = upd;
        if (started && changed && intro == null) {
            hideStatus();
            prepare(cur);
            showBanner();
        }
        if (vis(panel)) {
            groupList = buildGroupList();
            ga.notifyDataSetChanged();
            setGroup(groupList.contains(curGroup) ? curGroup : Repo.G_ALL, false);
        }
        if (vis(guide)) grid.refresh();
    }

    @Override
    public void onEpg() {
        refreshTimes();
        if (vis(guide)) grid.refresh();
    }

    @Override
    public void onStatus(String msg, boolean error) {
        if (!started) return;
        if (error && repo.channels.isEmpty()) showStatus(msg + "\n\nPress ☰ (Menu) for Settings.");
        else note(msg, error);
    }

    // ------------------------------------------------------------------ playback

    private DefaultHttpDataSource.Factory http;

    private void ensurePlayer() {
        if (player != null) return;
        http = new DefaultHttpDataSource.Factory()
                .setUserAgent(cur == null ? Prefs.DEFAULT_UA : Providers.agent(this, cur.prov))
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(12000)
                // A live stream that stops sending is dead: notice in 8 s and reconnect, not 20 s.
                .setReadTimeoutMs(8000);
        // Default TS parsing: the "non-IDR keyframe" / "detect access units" options start decoding mid-GOP,
        // which hung the Fire TV Stick's hardware decoder (picture frozen, sound playing on).
        DefaultExtractorsFactory ex = new DefaultExtractorsFactory();
        // FFmpeg audio first: many channels carry MP2 or AC3 sound that Fire TV's own decoders
        // don't hand to apps, which played as picture with silence.
        DefaultRenderersFactory rf = new DefaultRenderersFactory(this).setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);
        // IPTV over Wi-Fi is bursty: start after ~3 s of video and refill 6 s after a stall, keep up to
        // a minute, and let time (not the default ~13 MB cap) decide so 4K/8K channels get a real buffer.
        DefaultLoadControl lc = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(30000, 60000, 2500, 6000)
                .setTargetBufferBytes(64 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        player = new ExoPlayer.Builder(this, rf)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(http, ex))
                .setLoadControl(lc)
                .build();
        RefreshRate.attach(this, player);
        player.addListener(new Player.Listener() {
            @Override
            public void onTracksChanged(@NonNull Tracks tracks) {
                StringBuilder sb = new StringBuilder();
                for (Tracks.Group g : tracks.getGroups()) {
                    if (g.getType() != C.TRACK_TYPE_AUDIO) continue;
                    for (int i = 0; i < g.length; i++) {
                        sb.append(g.getTrackFormat(i).sampleMimeType).append(g.isTrackSupported(i) ? " ok" : " UNSUPPORTED")
                                .append(g.isTrackSelected(i) ? " (playing)" : "").append("; ");
                    }
                }
                Log.w(TAG, "audio on " + (cur == null ? "?" : cur.name) + ": " + (sb.length() == 0 ? "no audio track" : sb));
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                stateSince = SystemClock.uptimeMillis();
                if (state == Player.STATE_READY) {
                    retries = 0;
                    pv.setKeepContentOnPlayerReset(false);
                    if (player != null && player.getPlayWhenReady()) hideStatus();  // a picture is showing: no message is left over
                } else if (state == Player.STATE_ENDED) {
                    retry(null);
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException e) {
                if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && player != null) {
                    player.seekToDefaultPosition();
                    player.prepare();
                    return;
                }
                retry(e);
            }
        });
        pv.setPlayer(player);
    }

    private final Runnable connect = this::connectNow;

    /** An iPad took over the plan's only connection; the next key press takes it back. */
    private boolean yielded;
    private final Runnable yieldToIpad = () -> {
        if (player == null || !started) return;
        h.removeCallbacks(connect);
        releasePlayer();
        yielded = true;
        showStatus("Watching on the iPad.\n\nPress OK to watch here instead.");
    };

    /**
     * Single-connection IPTV plans: the provider counts the old stream until its socket is closed, and
     * stalls a new one that overlaps it. So stop the old stream first and connect a moment later.
     */
    private void prepare(Channel c) {
        if (c == null) return;
        ensurePlayer();
        yielded = false;
        h.removeCallbacks(connect);
        boolean hadStream = player.getMediaItemCount() > 0 && player.getPlaybackState() != Player.STATE_IDLE;
        if (hadStream) player.stop();
        renderedAt = stateSince = SystemClock.uptimeMillis();
        // Also wait when coming back from a movie/replay/multi-view screen that just closed its stream.
        boolean returning = SystemClock.uptimeMillis() - pausedAt < 3000;
        h.postDelayed(connect, hadStream || returning ? 600 : 0);
    }

    private void connectNow() {
        if (player == null || cur == null || !started) return;
        if (recordingBlocksLive()) {
            Channel c = recordedChannel();
            if (c == null) showRecordingStatus();
            else follow(c);
            return;
        }
        following = false;
        if ("rec".equals(status.getTag())) hideStatus();  // it ended while another screen was in front
        IpadServer.tvTakes(this, cur.prov);
        IpadServer.tvYield = yieldToIpad;
        pv.setResizeMode(PictureSize.resizeMode(PictureSize.get(this, cur.id)));
        MediaItem.Builder mb = new MediaItem.Builder().setUri(cur.url);
        if (cur.url.toLowerCase(Locale.ROOT).contains(".m3u8")) mb.setMimeType(MimeTypes.APPLICATION_M3U8);
        http.setUserAgent(Providers.agent(this, cur.prov));  // the channel may be another provider's than the last one
        player.setMediaItem(mb.build());
        player.prepare();
        player.play();
        renderedAt = stateSince = SystemClock.uptimeMillis();
    }

    /** Shows the channel being recorded from the recording's file. */
    private void follow(Channel c) {
        if (IpadServer.tvYield == yieldToIpad) {  // closing this picture would not free the connection
            IpadServer.tvYield = null;
            IpadServer.tvOn = null;
        }
        if (!cur.id.equals(c.id)) {
            prev = cur;
            cur = c;
            showBanner();
            askRecording(prev, true);
            if (vis(panel)) ca.notifyItemRangeChanged(0, ca.getItemCount(), "dyn");
            if (vis(guide)) grid.invalidate();
        }
        if ("rec".equals(status.getTag())) hideStatus();
        following = true;
        pv.setResizeMode(PictureSize.resizeMode(PictureSize.get(this, c.id)));
        player.setMediaSource(new ProgressiveMediaSource.Factory(RecordingDataSource.factory(c.id),
                () -> new Extractor[]{new TsExtractor()})
                .createMediaSource(MediaItem.fromUri(RecordingDataSource.URI)));
        player.prepare();
        player.play();
        renderedAt = stateSince = SystemClock.uptimeMillis();
    }

    private void play(Channel c) {
        if (c == null) return;
        Recorder.Rec rec = RecordService.active();
        Channel on = recordedChannel();
        if (following && started && on != null && cur != null && cur.id.equals(on.id) && player != null
                && (rec.provider.isEmpty() || rec.provider.equals(c.prov))
                && Providers.prefs(this, c.prov).getInt(Prefs.MAX_CONNS, 0) == 1) {
            showBanner();
            if (!c.id.equals(on.id)) askRecording(c, false);
            return;
        }
        if (cur != null && !cur.id.equals(c.id)) prev = cur;
        cur = c;
        retries = 0;
        watchdogFixes = 0;
        sp.edit().putString(Prefs.LAST, c.id).apply();
        repo.addRecent(c.id);
        hideStatus();
        if (started) prepare(c);
        showBanner();
        if (vis(panel)) ca.notifyItemRangeChanged(0, ca.getItemCount(), "dyn");
        if (vis(guide)) grid.invalidate();
    }

    /**
     * Live IPTV streams can get stuck without an error: picture frozen while sound plays on, or
     * buffering forever on a connection that went quiet. Check every 2 s and reconnect quietly.
     */
    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            h.postDelayed(this, 2000);
            if (player == null || cur == null || !started) return;
            long now = SystemClock.uptimeMillis();
            int state = player.getPlaybackState();
            if (state == Player.STATE_BUFFERING && player.getPlayWhenReady() && now - stateSince > 20000) {
                if (watchdogFixes == 0) explainStall();
                if (watchdogFixes >= 2) {
                    // Keep looking for it, so a feed that comes back is picked up without a key press.
                    if (now - stateSince > 30000) {
                        logStall();
                        freshStart();
                    }
                    if (status.getVisibility() != View.VISIBLE) {
                        showRetryStatus(cur.name + " isn't sending any picture right now.\nThe provider's feed for this channel may be down."
                                + "\n\nStill trying every 30 seconds. Or try another channel (the HD/SD version of this one).");
                    }
                    return;
                }
                watchdogFixes++;
                logStall();
                Log.w(TAG, "watchdog: buffering for " + (now - stateSince) / 1000 + " s, reconnecting (" + watchdogFixes + ")");
                if (watchdogFixes == 1) reconnect();
                else freshStart();
                return;
            }
            // No "frozen picture" check: Fire OS reports neither decoder counters nor per-frame callbacks
            // to apps, so any such check misfires and reconnects a channel that is playing fine.
        }
    };

    /** What the player has and is waiting for: tells a silent feed from a damaged one. */
    private void logStall() {
        StringBuilder sb = new StringBuilder();
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            for (int i = 0; i < g.length; i++) if (g.isTrackSelected(i)) sb.append(g.getTrackFormat(i).sampleMimeType).append(' ');
        }
        Log.w(TAG, "stalled on " + cur.name + ": position " + player.getCurrentPosition() + " buffered " + player.getBufferedPosition()
                + " total " + player.getTotalBufferedDuration() + " ms, loading " + player.isLoading() + ", playing " + sb);
    }

    /** A stream that never starts on a 1-connection plan usually means the connection is taken. */
    private void explainStall() {
        final Channel c = cur;
        if (c == null || following) return;
        repo.checkConnections(c.prov, (active, max) -> {
            Log.w(TAG, "connections in use " + active + " of " + max);
            if (cur != c || max <= 0 || active < max) return;
            showRetryStatus("All " + max + (max == 1 ? " connection" : " connections") + " of your plan " + (max == 1 ? "is" : "are")
                    + " in use.\nAnother device may be watching, or the provider has not released the last stream yet"
                    + " (this can take a few minutes).\n\nRetrying automatically…");
        });
    }

    /** Like leaving and reopening the app: new player and decoders, not just a new connection. */
    private void freshStart() {
        releasePlayer();
        pausedAt = renderedAt = stateSince = SystemClock.uptimeMillis();  // let the old connection close first
        if (cur != null) prepare(cur);
    }

    private void reconnect() {
        renderedAt = SystemClock.uptimeMillis();
        stateSince = renderedAt;
        if (cur != null && player != null) prepare(cur);
    }

    private void retry(PlaybackException e) {
        if (cur == null || !started) return;
        if (following) {
            Log.w(TAG, "following the recording: " + (e == null ? "its end" : e.getErrorCodeName()));
            // The recording ended or went on in another file.
            if (retries++ < 20) h.postDelayed(() -> {
                if (player != null && started) prepare(cur);
            }, 500);
            else showRetryStatus(cur.name + " is recording, but its picture can't be shown right now.");
            return;
        }
        Log.w(TAG, "retry " + (retries + 1) + ": " + (e == null ? "stream ended" : e.getErrorCodeName()));
        if (retries < 4) {
            retries++;
            showRetryStatus("Reconnecting to " + cur.name + "…");
            final Channel c = cur;
            h.postDelayed(() -> {
                if (cur == c && player != null) prepare(c);
            }, 1500L * retries);
        } else {
            showRetryStatus(cur.name + " is not available right now\n" + explain(e)
                    + "\n\nTry another channel, or ☰ → Settings → stream format.");
        }
    }

    private static String explain(PlaybackException e) {
        if (e == null) return "The stream stopped.";
        switch (e.errorCode) {
            case PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS:
                return "The provider refused the stream (offline, or your connection limit is reached).";
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:
                return "Could not reach the stream server.";
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED:
            case PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED:
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED:
                return "The stream format could not be read.";
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES:
                return "This device cannot decode the channel's video/audio format.";
            default:
                return e.getErrorCodeName().replace("ERROR_CODE_", "").replace('_', ' ').toLowerCase(Locale.ROOT);
        }
    }

    private void releasePlayer() {
        if (IpadServer.tvYield == yieldToIpad) {
            IpadServer.tvYield = null;
            IpadServer.tvOn = null;
        }
        if (player != null) {
            pv.setPlayer(null);
            player.release();
            player = null;
        }
    }

    private void togglePause() {
        if (player == null || cur == null) return;
        if (player.isPlaying()) {
            player.pause();
            showStatus("❚❚  Paused");
        } else {
            hideStatus();
            // A recording goes on from where it was paused; live TV from now.
            if (following && player.getPlaybackState() == Player.STATE_READY) player.play();
            else prepare(cur);
        }
    }

    private List<Channel> zapList() {
        List<Channel> l = chans(curGroup);
        if (l.isEmpty() || (cur != null && indexOf(l, cur) < 0)) l = repo.channels;
        return l;
    }

    /** Watched lately, the latest first, without the one that is on. */
    private List<Channel> recentChannels() {
        ArrayList<Channel> l = new ArrayList<>();
        if (prev != null && cur != null && !prev.id.equals(cur.id) && repo.byId(prev.id) != null) l.add(repo.byId(prev.id));
        for (Channel c : repo.group(Repo.G_RECENT)) if ((cur == null || !c.id.equals(cur.id)) && indexOf(l, c) < 0) l.add(c);
        return l;
    }

    private void lastChannel() {
        List<Channel> l = recentChannels();
        if (l.isEmpty()) note("No earlier channel yet", false);
        else play(l.get(0));
    }

    private void showRecent() {
        List<Channel> l = recentChannels();
        if (l.isEmpty()) {
            note("No earlier channels yet", false);
            return;
        }
        hideBannerNow();
        hidePanel();
        hideMenu();
        recent.show(l);
    }

    private void zap(int dir) {
        List<Channel> l = zapList();
        int n = l.size();
        if (n == 0) return;
        int i = indexOf(l, cur);
        play(l.get(i < 0 ? 0 : ((i + dir) % n + n) % n));
    }

    private static int indexOf(List<Channel> l, Channel c) {
        if (c == null) return -1;
        for (int i = 0; i < l.size(); i++) if (l.get(i).id.equals(c.id)) return i;
        return -1;
    }

    // ------------------------------------------------------------------ keys

    private static boolean vis(View v) {
        return v.getVisibility() == View.VISIBLE;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE
                || k == KeyEvent.KEYCODE_HOME || k == KeyEvent.KEYCODE_POWER) {
            return super.dispatchKeyEvent(e);
        }
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && e.getRepeatCount() == 0;

        // A key whose press opened an overlay must not have its release "click" the row that just got focus.
        if (first) {
            swallowUp = -1;
        } else if (k == swallowUp) {
            if (!down) swallowUp = -1;
            return true;
        }
        if (intro != null) {  // any button skips the intro
            if (first) {
                swallowUp = k;
                intro.end();
            }
            return true;
        }

        if (recent.showing()) {
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || k == KeyEvent.KEYCODE_MENU) {
                if (first) recent.hide();
                return true;
            }
            if (k == KeyEvent.KEYCODE_MEDIA_REWIND) {
                if (first) {
                    recent.hide();
                    lastChannel();
                }
                return true;
            }
            recent.bump();
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) return true;
            return super.dispatchKeyEvent(e);
        }
        if (vis(guide) && !vis(menu)) {
            if (k == KeyEvent.KEYCODE_BACK) {
                if (first) hideGuide();
                return true;
            }
            if (k == KeyEvent.KEYCODE_MENU) {
                if (first) grid.menuSel();
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if (vis(menu)) {
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_MENU) {
                if (first) hideMenu();
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if (vis(panel)) {
            if (k == KeyEvent.KEYCODE_BACK) {
                if (first) {
                    if (vis(progsBox)) closeProgs(true);
                    else hidePanel();
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_MENU) {
                if (first) toggleFav(focused);
                return true;
            }
            // ◀ steps left one press at a time: channels, then groups, then the ☰ menu (the rows handle it).
            bumpPanel();
            return super.dispatchKeyEvent(e);
        }

        if (!down) return true;
        if (first) swallowUp = k;
        if (yielded && cur != null && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
            hideStatus();
            prepare(cur);
            return true;
        }
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                if (first) zap(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                if (first) zap(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (first) showPanel();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:  // ▶ jumps back to the channel watched before
                if (first) lastChannel();
                return true;
            case KeyEvent.KEYCODE_GUIDE:
                if (first) showGuide();
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (first) showMenu();
                return true;
            case KeyEvent.KEYCODE_INFO:
                if (first) showBanner();
                return true;
            case KeyEvent.KEYCODE_LAST_CHANNEL:
                if (first) lastChannel();
                return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (first) lastChannel();
                return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (first) showRecent();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (first) togglePause();
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (first) {
                    long now = System.currentTimeMillis();
                    if (vis(banner)) hideBannerNow();
                    else if (now - backAt < 2500) finish();
                    else {
                        backAt = now;
                        note("Press BACK again to exit", false);
                    }
                }
                return true;
            default:
                if (k >= KeyEvent.KEYCODE_0 && k <= KeyEvent.KEYCODE_9) {
                    if (first) digit(k - KeyEvent.KEYCODE_0);
                    return true;
                }
                return super.dispatchKeyEvent(e);
        }
    }

    private void digit(int dg) {
        if (digits.length() >= 5) digits.setLength(0);
        digits.append(dg);
        numEntry.setText(digits);
        numEntry.setVisibility(View.VISIBLE);
        h.removeCallbacks(tuneDigits);
        h.postDelayed(tuneDigits, 1800);
    }

    private void tuneDigits() {
        numEntry.setVisibility(View.GONE);
        try {
            int n = Integer.parseInt(digits.toString());
            for (Channel c : repo.channels) {
                if (c.number == n) {
                    play(c);
                    break;
                }
            }
        } catch (Exception ignored) {
            // empty or too long: ignore
        }
        digits.setLength(0);
    }

    // ------------------------------------------------------------------ status / notes / banner

    private void showStatus(String s) {
        status.setTag(null);
        status.setText(s);
        status.setVisibility(View.VISIBLE);
    }

    /** A status that playback recovering should clear by itself. */
    private void showRetryStatus(String s) {
        showStatus(s);
        status.setTag("retry");
    }

    private void hideStatus() {
        status.setVisibility(View.GONE);
        status.setTag(null);
    }

    private void note(String s, boolean error) {
        note.setText(s);
        note.setTextColor(error ? 0xFFFF8A80 : 0xFFE6EBF2);
        note.setVisibility(View.VISIBLE);
        h.removeCallbacks(hideNote);
        h.postDelayed(hideNote, error ? 8000 : 3500);
    }

    private void showBanner() {
        if (cur == null || vis(panel) || vis(guide) || vis(menu) || recent.showing()) return;
        fillBanner();
        banner.setVisibility(View.VISIBLE);
        h.removeCallbacks(hideBanner);
        h.postDelayed(hideBanner, 5000);
    }

    private void hideBannerNow() {
        h.removeCallbacks(hideBanner);
        banner.setVisibility(View.GONE);
    }

    private void fillBanner() {
        if (cur == null) return;
        long now = System.currentTimeMillis();
        bName.setText(cur.number + "   " + cur.name + provLabel(cur) + (following && RecordService.active() != null ? "   ●  REC" : ""));
        loadLogo(bLogo, cur.logo);
        Programme p = repo.epg.now(cur, now), nx = repo.epg.next(cur, now);
        if (p != null) {
            bNow.setText(Fmt.range(this, p.start, p.stop) + "    " + p.title);
            bProg.setVisibility(View.VISIBLE);
            bProg.setProgress(progress(p, now));
        } else {
            bNow.setText("No programme information");
            bProg.setVisibility(View.INVISIBLE);
        }
        bNext.setText(nx != null ? "Next   " + Fmt.hm(this, nx.start) + "    " + nx.title : "");
        bClock.setText(Fmt.hm(this, now));
    }

    /** In the combined view: whose channel it is. */
    private String provLabel(Channel c) {
        return repo.combined() ? "   ·   " + Providers.name(this, c.prov) : "";
    }

    private static int progress(Programme p, long now) {
        return (int) Math.max(0, Math.min(1000, (now - p.start) * 1000 / Math.max(1, p.stop - p.start)));
    }

    private void loadLogo(ImageView iv, String url) {
        if (url == null || url.isEmpty()) {
            Glide.with(this).clear(iv);
            iv.setImageDrawable(null);
        } else {
            Glide.with(this).load(url).fitCenter().into(iv);
        }
    }

    private void refreshTimes() {
        if (vis(banner)) fillBanner();
        if (vis(panel)) {
            ca.notifyItemRangeChanged(0, ca.getItemCount(), "dyn");
            if (focused != null) updateDetails(focused);
        }
        if (vis(guide)) grid.invalidate();
    }

    // ------------------------------------------------------------------ channel list panel

    static final String G_MOVIES = "🎬  Movies", G_SERIES = "📺  Series", G_STREAM = "▶  Streaming apps & search", G_EDIT = "✎  Hide & reorder groups",
            G_SEARCH = "🔍  Search channels & shows";

    private static boolean isLibrary(String g) {
        return G_MOVIES.equals(g) || G_SERIES.equals(g) || G_STREAM.equals(g);
    }

    /** Every group, before hiding and reordering. */
    private List<String> allGroups() {
        List<String> l = new ArrayList<>(repo.groupNames());
        l.add(0, G_STREAM);
        if (Vod.supported(this)) {
            l.add(0, G_SERIES);
            l.add(0, G_MOVIES);
        }
        return l;
    }

    private List<String> buildGroupList() {
        loadHidden();
        List<String> l = GroupEdit.arrange(this, GroupEdit.LIVE, allGroups());
        l.add(0, G_SEARCH);
        l.add(G_EDIT);
        return l;
    }

    private void loadHidden() {
        hidG = GroupEdit.hidden(this, GroupEdit.LIVE);
        allSrc = allCache = null;
    }

    /** A group's channels; "All channels" leaves out the hidden groups. */
    private List<Channel> chans(String g) {
        List<Channel> l = repo.group(g);
        if (!Repo.G_ALL.equals(g) || hidG.isEmpty()) return l;
        if (l != allSrc) {
            ArrayList<Channel> f = new ArrayList<>(l.size());
            for (Channel c : l) if (!hidG.contains(c.group)) f.add(c);
            allCache = f;
            allSrc = l;
        }
        return allCache;
    }

    private void editGroups() {
        hidePanel();
        hideMenu();
        GroupEdit.open(this, GroupEdit.LIVE, "channel groups", allGroups(), Collections.singleton(Repo.G_ALL), this::showPanel);
    }

    private void openStreaming() {
        startActivity(new Intent(this, StreamingActivity.class));
    }

    private void openLibrary(boolean series) {
        if (!Vod.supported(this)) {
            note("Movies & Series need an Xtream Codes login (Settings)", true);
            return;
        }
        startActivity(new Intent(this, LibraryActivity.class).putExtra(LibraryActivity.EXTRA_SERIES, series));
    }

    private void showPanel() {
        hideBannerNow();
        hideMenu();
        groupList = buildGroupList();
        if (!groupList.contains(curGroup)) curGroup = Repo.G_ALL;
        ga.notifyDataSetChanged();
        panel.setVisibility(View.VISIBLE);
        setGroup(curGroup, true);
        if (panelList.isEmpty()) focusPos(groupsRv, groupList.indexOf(curGroup));
        bumpPanel();
    }

    private void hidePanel() {
        h.removeCallbacks(hidePanelR);
        h.removeCallbacks(applyGroup);
        closeProgs(false);
        panel.setVisibility(View.GONE);
    }

    private void bumpPanel() {
        h.removeCallbacks(hidePanelR);
        h.postDelayed(hidePanelR, 30_000);
    }

    private void setGroup(String g, boolean focusChannels) {
        closeProgs(false);
        endLiveSearch();
        curGroup = g;
        sp.edit().putString(Prefs.GROUP, g).apply();
        panelList = new ArrayList<>(chans(g));
        ca.notifyDataSetChanged();
        if (panelList.isEmpty()) {
            groupTitle.setText(Repo.G_FAV.equals(g) ? "No favorites yet – press ☰ on a channel to add it" : g + " is empty");
            details.setVisibility(View.INVISIBLE);
        } else {
            groupTitle.setText(g + "   ·   " + panelList.size());
        }
        ga.notifyItemRangeChanged(0, groupList.size(), "sel");
        int i = indexOf(panelList, cur);
        if (focusChannels && !panelList.isEmpty()) focusPos(channelsRv, Math.max(0, i));
        else if (!panelList.isEmpty()) ((LinearLayoutManager) channelsRv.getLayoutManager()).scrollToPositionWithOffset(Math.max(0, i), dp(120));
    }

    private void openGroup(String g) {
        h.removeCallbacks(applyGroup);
        if (g == null) return;
        if (G_STREAM.equals(g)) {
            openStreaming();
            return;
        }
        if (G_EDIT.equals(g)) {
            editGroups();
            return;
        }
        if (G_SEARCH.equals(g)) {
            openLiveSearch(true);
            return;
        }
        if (isLibrary(g)) {
            openLibrary(G_SERIES.equals(g));
            return;
        }
        if (!g.equals(curGroup) || panelList.isEmpty()) setGroup(g, true);
        else if (!panelList.isEmpty()) focusPos(channelsRv, Math.max(0, indexOf(panelList, cur)));
    }

    private void focusPos(RecyclerView rv, int pos) {
        RecyclerView.Adapter<?> ad = rv.getAdapter();
        if (ad == null || pos < 0 || pos >= ad.getItemCount()) return;
        LinearLayoutManager lm = (LinearLayoutManager) rv.getLayoutManager();
        lm.scrollToPositionWithOffset(pos, Math.max(0, rv.getHeight() / 2 - dp(40)));
        focusWhenLaidOut(rv, pos, 8);
    }

    /** After a scroll or data change the row exists only after the next layout pass; retry briefly. */
    private void focusWhenLaidOut(RecyclerView rv, int pos, int tries) {
        rv.postDelayed(() -> {
            RecyclerView.ViewHolder vh = rv.isComputingLayout() || rv.hasPendingAdapterUpdates()
                    ? null : rv.findViewHolderForAdapterPosition(pos);
            if (vh != null && vh.itemView.isAttachedToWindow()) vh.itemView.requestFocus();
            else if (tries > 0) focusWhenLaidOut(rv, pos, tries - 1);
        }, 40);
    }

    private void onChannelFocused(Channel c) {
        focused = c;
        bumpPanel();
        updateDetails(c);
    }

    private void updateDetails(Channel c) {
        long now = System.currentTimeMillis();
        Programme p = repo.epg.now(c, now), nx = repo.epg.next(c, now);
        details.setVisibility(View.VISIBLE);
        if (p != null) {
            dTitle.setText(p.title);
            dTime.setText(Fmt.range(this, p.start, p.stop) + "   ·   " + Math.max(1, (p.stop - now) / 60000) + " min left" + provLabel(c));
            dDesc.setText(p.desc);
            dDesc.setVisibility(p.desc.isEmpty() ? View.GONE : View.VISIBLE);
        } else {
            dTitle.setText(c.name);
            dTime.setText("No programme information" + provLabel(c));
            dDesc.setVisibility(View.GONE);
        }
        dNext.setText(nx != null ? "Next   " + Fmt.hm(this, nx.start) + "   " + nx.title : "");
        dNext.setVisibility(nx != null ? View.VISIBLE : View.GONE);
    }

    private void toggleFav(Channel c) {
        if (c == null) return;
        boolean added = repo.toggleFav(c.id);
        note(added ? "★  " + c.name + " added to Favorites" : c.name + " removed from Favorites", false);
        if (!vis(panel)) return;
        if (searchQ == null && Repo.G_FAV.equals(curGroup)) {
            int i = indexOf(panelList, c);
            setGroup(curGroup, false);
            if (!panelList.isEmpty()) focusPos(channelsRv, Math.min(Math.max(i, 0), panelList.size() - 1));
            else focusPos(groupsRv, groupList.indexOf(curGroup));
        } else {
            ca.notifyItemRangeChanged(0, ca.getItemCount(), "dyn");
        }
        ga.notifyItemRangeChanged(0, groupList.size(), "count");
    }

    private final class GroupAdapter extends RecyclerView.Adapter<GroupAdapter.VH> {
        final class VH extends RecyclerView.ViewHolder {
            final TextView name, count;
            String g;

            VH(View v) {
                super(v);
                name = v.findViewById(R.id.g_name);
                count = v.findViewById(R.id.g_count);
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            View v = getLayoutInflater().inflate(R.layout.item_group, parent, false);
            VH vh = new VH(v);
            v.setOnFocusChangeListener((x, has) -> {
                // Only browse groups when the user moved here with the D-pad; Android's automatic
                // focus when the panel opens must not switch the channel list.
                if (has && vh.g != null && SystemClock.uptimeMillis() - groupKeyAt < 1000) {
                    bumpPanel();
                    pendingGroup = vh.g;
                    h.removeCallbacks(applyGroup);
                    h.postDelayed(applyGroup, 300);
                }
            });
            v.setOnClickListener(x -> openGroup(vh.g));
            v.setOnKeyListener((x, k, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                groupKeyAt = SystemClock.uptimeMillis();
                int p = vh.getBindingAdapterPosition();
                if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (G_SEARCH.equals(vh.g) && searchQ != null) {  // to the results, or the box
                        if (!panelList.isEmpty()) focusPos(channelsRv, 0);
                        else liveSearch.requestFocus();
                    } else openGroup(vh.g);
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_LEFT) {  // nothing further left: ◀ opens the ☰ menu
                    if (e.getRepeatCount() == 0) {
                        swallowUp = k;
                        showMenu();
                    }
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_UP && p == 0) {
                    focusPos(groupsRv, getItemCount() - 1);
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_DOWN && p == getItemCount() - 1) {
                    focusPos(groupsRv, 0);
                    return true;
                }
                return false;
            });
            return vh;
        }

        @Override
        public void onBindViewHolder(@NonNull VH vh, int pos) {
            String g = groupList.get(pos);
            vh.g = g;
            vh.name.setText(g);
            vh.count.setText(G_EDIT.equals(g) || G_SEARCH.equals(g) ? "" : isLibrary(g) ? "›" : String.valueOf(chans(g).size()));
            vh.itemView.setActivated(g.equals(searchQ != null ? G_SEARCH : curGroup));
        }

        @Override
        public int getItemCount() {
            return groupList.size();
        }
    }

    private final class ChannelAdapter extends RecyclerView.Adapter<ChannelAdapter.VH> {
        final class VH extends RecyclerView.ViewHolder {
            final TextView num, name, now, star;
            final ImageView logo;
            final ProgressBar prog;
            Channel c;

            VH(View v) {
                super(v);
                num = v.findViewById(R.id.c_num);
                name = v.findViewById(R.id.c_name);
                now = v.findViewById(R.id.c_now);
                star = v.findViewById(R.id.c_star);
                logo = v.findViewById(R.id.c_logo);
                prog = v.findViewById(R.id.c_prog);
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            View v = getLayoutInflater().inflate(R.layout.item_channel, parent, false);
            VH vh = new VH(v);
            v.setOnFocusChangeListener((x, has) -> {
                // Long names and titles of the highlighted row scroll so they can be read (marquee in item_channel.xml).
                vh.name.setSelected(has);
                vh.now.setSelected(has);
                if (has && vh.c != null) onChannelFocused(vh.c);
            });
            v.setOnClickListener(x -> {
                if (vh.c == null) return;
                if (cur != null && cur.id.equals(vh.c.id)) hidePanel();
                else play(vh.c);
            });
            v.setOnLongClickListener(x -> {
                toggleFav(vh.c);
                return true;
            });
            v.setOnKeyListener((x, k, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                int p = vh.getBindingAdapterPosition();
                if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                    focusPos(groupsRv, groupList.indexOf(searchQ != null ? G_SEARCH : curGroup));
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (e.getRepeatCount() == 0) openProgs(vh.c);
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_UP && p == 0) {
                    if (searchQ != null) liveSearch.requestFocus();  // back to the search box
                    else focusPos(channelsRv, getItemCount() - 1);
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_DOWN && p == getItemCount() - 1) {
                    focusPos(channelsRv, 0);
                    return true;
                }
                return false;
            });
            return vh;
        }

        @Override
        public void onBindViewHolder(@NonNull VH vh, int pos) {
            bind(vh, pos, true);
        }

        @Override
        public void onBindViewHolder(@NonNull VH vh, int pos, @NonNull List<Object> payloads) {
            bind(vh, pos, payloads.isEmpty());
        }

        private void bind(VH vh, int pos, boolean full) {
            Channel c = panelList.get(pos);
            if (full || vh.c != c) {
                vh.num.setText(String.valueOf(c.number));
                vh.name.setText(c.archiveDays > 0 ? c.name + "   ↺" : c.name);
                loadLogo(vh.logo, c.logo);
            }
            vh.c = c;
            long now = System.currentTimeMillis();
            Programme p = repo.epg.now(c, now);
            Programme why = searchQ == null ? null : searchWhy.get(c.id);
            if (why != null && why.start > now) {  // found by a programme that is on later
                vh.now.setText(Fmt.day(why.start) + "  " + Fmt.hm(PlayerActivity.this, why.start) + "   " + why.title);
                vh.now.setVisibility(View.VISIBLE);
                vh.prog.setVisibility(View.GONE);
            } else if (p != null) {
                vh.now.setText(p.title);
                vh.now.setVisibility(View.VISIBLE);
                vh.prog.setVisibility(View.VISIBLE);
                vh.prog.setProgress(progress(p, now));
            } else {
                vh.now.setVisibility(View.GONE);
                vh.prog.setVisibility(View.GONE);
            }
            vh.star.setVisibility(repo.isFav(c.id) ? View.VISIBLE : View.GONE);
            vh.itemView.setActivated(cur != null && cur.id.equals(c.id));
            boolean f = vh.itemView.hasFocus();
            vh.name.setSelected(f);
            vh.now.setSelected(f);
        }

        @Override
        public int getItemCount() {
            return panelList.size();
        }
    }

    // ------------------------------------------------------------------ TV guide

    private void showGuide() {
        showGuide(cur);
    }

    /** Opens the guide on the current group with {@code focus} highlighted. */
    private void showGuide(Channel focus) {
        hidePanel();
        hideBannerNow();
        hideMenu();
        List<Channel> l = chans(curGroup);
        if (l.isEmpty() || indexOf(l, focus) < 0) l = zapList();
        if (l.isEmpty()) return;
        guide.setVisibility(View.VISIBLE);
        recordingCard();
        // See-through guide: the picture stays full size behind it.
        setPreview(!Glass.on(this));
        grid.setData(l, Math.max(0, indexOf(l, focus)));
        grid.requestFocus();
    }

    private void hideGuide() {
        guide.setVisibility(View.GONE);
        setPreview(false);
        recordingCard();
    }

    private void setPreview(boolean small) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) pv.getLayoutParams();
        if (small) {
            lp.width = dp(412);
            lp.height = dp(232);
            lp.gravity = Gravity.TOP | Gravity.END;
        } else {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.gravity = Gravity.NO_GRAVITY;
        }
        pv.setLayoutParams(lp);
    }

    /** Catch-up: play a past programme from the provider's recording. */
    private boolean replay(Channel c, Programme p) {
        long now = System.currentTimeMillis();
        if (p == null) {
            note("No programme information for that time", false);
            return false;
        }
        if (c.archiveDays <= 0 || c.streamId.isEmpty() || !Vod.supported(this, c.prov)) {
            note(c.name + " has no recordings to replay", false);
            return false;
        }
        if (p.start < now - c.archiveDays * 24L * 3_600_000L) {
            note("Too old – " + c.name + " keeps recordings for " + c.archiveDays + (c.archiveDays == 1 ? " day" : " days"), false);
            return false;
        }
        String title = "↺  " + c.name + "  ·  " + (p.title.isEmpty() ? Fmt.range(this, p.start, p.stop) : p.title) + "  ·  " + Fmt.day(p.start);
        // The replay runs on into the programmes after it; its ● LIVE button comes back here with the channel.
        startActivityForResult(new Intent(this, ReplayActivity.class)
                .putExtra(ReplayActivity.EXTRA_CHANNEL, c.id)
                .putExtra(ReplayActivity.EXTRA_START, p.start)
                .putExtra(ReplayActivity.EXTRA_END, p.stop)
                .putExtra(ReplayActivity.EXTRA_TITLE, title), REQ_REPLAY);
        return true;
    }

    /** ● LIVE in a replay: back to that channel live. */
    private void replayEnded(Intent data) {
        Channel c = repo.byId(data.getStringExtra(ReplayActivity.RESULT_LIVE));
        if (c == null) return;
        hideGuide();
        hidePanel();
        if (cur == null || !cur.id.equals(c.id)) play(c);  // onResume starts it
    }

    // ------------------------------------------------------------------ a channel's programmes

    /** ▶ on a channel: its programmes beside the list (earlier ones it still keeps, then the next ones). */
    private void openProgs(Channel c) {
        if (c == null) return;
        Programme[] a = repo.epg.get(c);
        long now = System.currentTimeMillis();
        ArrayList<Programme> l = new ArrayList<>();
        long from = c.archiveDays > 0 ? now - c.archiveDays * 24L * 3_600_000L : now;
        // A channel that keeps recordings but has no guide for some hours still gets them, as blank hourly rows.
        boolean fill = c.archiveDays > 0;
        long cursor = from;
        int later = 0;
        if (a != null) {
            for (Programme p : a) {
                if (p.stop <= from) continue;
                if (fill && p.start > cursor) cursor = blankHours(l, cursor, Math.min(p.start, now), p.start);
                if (p.start > now && ++later > 12) break;
                l.add(p);
                cursor = Math.max(cursor, p.stop);
            }
        }
        if (fill && later <= 12) blankHours(l, cursor, now, Long.MAX_VALUE);
        int focus = -1;
        for (int i = 0; i < l.size() && focus < 0; i++) if (l.get(i).stop > now) focus = i;  // the one on now
        if (l.isEmpty()) {
            note("No programme information for " + c.name, false);
            return;
        }
        progsCh = c;
        progsList = l;
        progsTitle.setText(c.number + "   " + c.name + (c.archiveDays > 0
                ? "   ·   ↺ " + c.archiveDays + (c.archiveDays == 1 ? " day" : " days") + " back" : ""));
        progsDesc.setText("");
        panelGroups.setVisibility(View.GONE);
        panelInfo.setVisibility(View.GONE);
        progsBox.setVisibility(View.VISIBLE);
        pa.notifyDataSetChanged();
        focusPos(progsRv, focus < 0 ? l.size() - 1 : focus);
    }

    /** Adds untitled rows on the clock hours from t until `until` (each ending by `cap`); returns where they stop. */
    private static long blankHours(ArrayList<Programme> l, long t, long until, long cap) {
        final long HOUR = 3_600_000L;
        while (t < until) {
            long next = t - ((t + TimeZone.getDefault().getOffset(t)) % HOUR) + HOUR;  // the next local o'clock
            long end = Math.min(next, cap);
            if (end - t >= 5 * 60_000L) l.add(new Programme(t, end, "", ""));  // skip the guide's little gaps
            t = end;
        }
        return t;
    }

    private void closeProgs(boolean refocus) {
        if (progsBox == null || !vis(progsBox)) return;
        Channel c = progsCh;
        progsCh = null;
        progsBox.setVisibility(View.GONE);
        panelGroups.setVisibility(View.VISIBLE);
        panelInfo.setVisibility(View.VISIBLE);
        if (refocus && c != null && !panelList.isEmpty()) focusPos(channelsRv, Math.max(0, indexOf(panelList, c)));
    }

    private boolean canReplay(Channel c, Programme p, long now) {
        return c.archiveDays > 0 && p.start <= now && p.start >= now - c.archiveDays * 24L * 3_600_000L;
    }

    private final class ProgAdapter extends RecyclerView.Adapter<ProgAdapter.VH> {
        final class VH extends RecyclerView.ViewHolder {
            final TextView t;

            VH(View v) {
                super(v);
                t = (TextView) v;
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            View v = getLayoutInflater().inflate(R.layout.item_menu, parent, false);
            VH vh = new VH(v);
            v.setOnFocusChangeListener((x, has) -> {
                int i = vh.getBindingAdapterPosition();
                if (!has || progsCh == null || i < 0 || i >= progsList.size()) return;
                bumpPanel();
                Programme p = progsList.get(i);
                long now = System.currentTimeMillis();
                String what = p.start <= now && p.stop > now ? "on now – OK to watch live"
                        : p.stop <= now ? (canReplay(progsCh, p, now) ? "OK to watch from here" : "no recording kept")
                        : Recorder.at(PlayerActivity.this, progsCh.id, p.start, p.stop) != null ? "will be recorded – OK to cancel"
                        : "OK to record";
                progsDesc.setText(Fmt.day(p.start) + "   " + Fmt.range(PlayerActivity.this, p.start, p.stop) + "   ·   " + what
                        + (p.desc.isEmpty() ? "" : "\n" + p.desc));
            });
            v.setOnClickListener(x -> {
                int i = vh.getBindingAdapterPosition();
                if (progsCh == null || i < 0 || i >= progsList.size()) return;
                Channel c = progsCh;
                Programme p = progsList.get(i);
                long now = System.currentTimeMillis();
                if (p.start <= now && p.stop > now) {  // on now: the live channel
                    if (cur != null && cur.id.equals(c.id)) hidePanel();
                    else {
                        hidePanel();
                        play(c);
                    }
                } else if (p.stop <= now) {
                    if (replay(c, p)) hidePanel();
                } else {
                    toggleRecording(c, p, p.start, p.stop);
                    notifyItemChanged(i);
                    x.post(() -> { if (x.hasFocus()) x.getOnFocusChangeListener().onFocusChange(x, true); });
                }
            });
            v.setOnKeyListener((x, k, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                int p = vh.getBindingAdapterPosition();
                if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (e.getRepeatCount() == 0) closeProgs(true);
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
                if (k == KeyEvent.KEYCODE_DPAD_UP && p == 0) return true;
                return k == KeyEvent.KEYCODE_DPAD_DOWN && p == getItemCount() - 1;
            });
            return vh;
        }

        @Override
        public void onBindViewHolder(@NonNull VH vh, int pos) {
            Programme p = progsList.get(pos);
            long now = System.currentTimeMillis();
            boolean on = p.start <= now && p.stop > now, past = p.stop <= now;
            boolean replayable = progsCh != null && canReplay(progsCh, p, now);
            String mark = on ? "●  " : past ? (replayable ? "↺  " : "     ")
                    : progsCh != null && Recorder.at(PlayerActivity.this, progsCh.id, p.start, p.stop) != null ? "⏺  " : "     ";
            String day = Fmt.day(p.start);
            vh.t.setText(mark + ("Today".equals(day) ? "" : day + "   ") + (p.title.isEmpty()  // a blank hour: no guide for it
                    ? Fmt.range(PlayerActivity.this, p.start, p.stop) : Fmt.hm(PlayerActivity.this, p.start) + "    " + p.title));
            vh.t.setAlpha(past && !replayable ? 0.5f : 1f);
        }

        @Override
        public int getItemCount() {
            return progsList.size();
        }
    }

    private void showGuideInfo(Channel c, Programme p, long s, long e) {
        long now = System.currentTimeMillis();
        gChannel.setText(c.number + "   " + c.name + (Repo.G_ALL.equals(curGroup) ? "" : "   ·   " + curGroup));
        gTitle.setText(p != null ? p.title : "No programme information");
        String when = Fmt.day(s) + "   " + Fmt.range(this, s, e);
        if (s <= now && e > now) when += Recorder.at(this, c.id, s, e) != null ? "   ·   ● recording   (☰ to stop)" : "   ·   on now   ·   ☰ to record";
        else if (e <= now && c.archiveDays > 0 && s >= now - c.archiveDays * 24L * 3_600_000L) when += "   ·   ↺ press OK to replay";
        else if (s > now) when += Recorder.at(this, c.id, s, e) != null ? "   ·   ● will be recorded (OK to cancel)"
                : p != null ? "   ·   press OK to record" : "   ·   press OK to set a recording";
        gTime.setText(when);
        gDesc.setText(p != null ? p.desc : "");
    }

    // ------------------------------------------------------------------ menu

    private void showMenu() {
        Vod.warm(this);
        hideBannerNow();
        hidePanel();
        menuList.removeAllViews();
        List<Channel> rc = recentChannels();
        if (!rc.isEmpty()) {
            addMenu("↩  Last channel: " + rc.get(0).name, this::lastChannel);
            addMenu("Recent channels", this::showRecent);
        }
        addMenu("TV Guide", this::showGuide);
        addMenu("Channel list", this::showPanel);
        addMenu("Hide & reorder groups", this::editGroups);
        if (Vod.supported(this)) {
            addMenu("Movies", () -> openLibrary(false));
            addMenu("Series", () -> openLibrary(true));
        }
        addMenu("Streaming apps & search", this::openStreaming);
        int ns = SavedSearch.queries(this).size();
        addMenu("Saved searches" + (ns > 0 ? "  (" + ns + ")" : "") + "   ›", this::showSavedMenu);
        Recorder.Rec rec = RecordService.active();
        if (rec != null) addMenu("■  Stop recording " + rec.channelName, () -> {
            Recorder.cancel(this, rec.id);
            note("Stopping the recording – what was recorded is kept in Recordings", false);
        });
        else if (cur != null) addMenu("●  Record now: " + cur.name + "   ›", this::recordNow);
        if (cur != null) addMenu("⏱  Record at a set time…", () -> {
            long t = System.currentTimeMillis();
            recordTimed(cur, null, t + 60 * 60_000L - t % (30 * 60_000L), t + 120 * 60_000L - t % (30 * 60_000L));
        });
        int n = Recorder.list(this).size();
        addMenu("Recordings" + (n > 0 ? "  (" + n + ")" : ""), () -> startActivity(new Intent(this, RecordingsActivity.class)));
        addMenu("Multi-view: 2, 4 or picture-in-picture   ›", this::showMultiMenu);
        final Channel c = cur;
        if (c != null) addMenu(repo.isFav(c.id) ? "Remove " + c.name + " from Favorites" : "Add " + c.name + " to Favorites", () -> toggleFav(c));
        if (c != null) addMenu("Picture size: " + PictureSize.name(PictureSize.get(this, c.id)), () -> {
            int m = PictureSize.cycle(this, c.id);
            pv.setResizeMode(PictureSize.resizeMode(m));
            note("Picture size for " + c.name + ": " + PictureSize.name(m) + "   (☰ again to change)", false);
        });
        addMenu("Reload channels & guide", () -> {
            note("Reloading…", false);
            repo.reload();
        });
        int np = Providers.count(this);
        addMenu("Provider: " + Providers.activeName(this) + (np > 1 ? "   (" + np + " saved)" : "") + "   ›", this::showProviderMenu);
        addMenu("Skin: " + Skin.current(this).name + "   ›", this::showSkinMenu);
        addMenu("See-through menus: " + Glass.NAMES[Glass.level(this)] + "   ›", this::showGlassMenu);
        addMenu("Smooth motion: " + (RefreshRate.on(this) ? "on  (TV at " + Math.round(RefreshRate.now(this)) + " Hz)" : "off"), () -> {
            boolean on = !RefreshRate.on(this);
            RefreshRate.set(this, on);
            note(on ? "Smooth motion on – the screen may go black for a second when the TV switches" : "Smooth motion off", false);
            if (cur != null && started) {
                releasePlayer();  // a new player measures afresh
                prepare(cur);
            }
        });
        addMenu("Intro at start: " + (Intro.on(this) ? "on" : "off"), () -> {
            boolean on = !Intro.on(this);
            Intro.set(this, on);
            note(on ? "The fire intro plays when Behemoth starts – any button skips it" : "Intro off – Behemoth starts straight on TV", false);
        });
        addMenu("iPad & phone" + (IpadServer.enabled(this) ? ": on" : "") + "   ›", this::showIpadMenu);
        if (repo.combined()) addMenu("Settings   ›", this::showSettingsMenu);
        else addMenu("Settings", () -> openSettings(Providers.active(this)));
        addMenu("Check for updates   (you have " + Update.num(Update.have(this)) + ")", () -> Update.check(this, true, false));
        addMenu("Exit", this::finish);
        openMenu(0);
    }

    private void openMenu(int focus) {
        TextView acct = findViewById(R.id.menu_account);
        String a = sp.getString(Prefs.ACCOUNT, "");
        if (repo.combined()) {
            StringBuilder sb = new StringBuilder();
            for (String id : Providers.activeIds(this)) {
                String x = Providers.prefs(this, id).getString(Prefs.ACCOUNT, "");
                if (sb.length() > 0) sb.append('\n');
                sb.append(Providers.name(this, id)).append(x.isEmpty() ? "" : "  ·  " + x);
            }
            a = sb.toString();
        } else if (Providers.count(this) > 1) a = Providers.activeName(this) + (a.isEmpty() ? "" : "  ·  " + a);
        acct.setText(a);
        acct.setVisibility(a.isEmpty() ? View.GONE : View.VISIBLE);
        // On the left, where ◀ ◀ opened it; over the guide on the right, beside the programme chosen.
        FrameLayout.LayoutParams mlp = (FrameLayout.LayoutParams) menu.getLayoutParams();
        int side = vis(guide) ? Gravity.END : Gravity.START;
        if (mlp.gravity != side) {
            mlp.gravity = side;
            menu.setLayoutParams(mlp);
        }
        menu.setVisibility(View.VISIBLE);
        recordingCard();
        View v = menuList.getChildAt(Math.max(0, Math.min(focus, menuList.getChildCount() - 1)));
        if (v != null) v.requestFocus();
    }

    // ------------------------------------------------------------------ providers

    private void showProviderMenu() {
        hideBannerNow();
        hidePanel();
        menuList.removeAllViews();
        String act = Providers.active(this);
        int focus = 0, i = 0;
        if (Providers.count(this) > 1) {
            boolean all = Providers.combined(this);
            i++;
            addMenu((all ? "✓   " : "       ") + "All together (one list)", () -> {
                if (!all) switchProvider(Providers.ALL, "all providers together");
            });
        }
        for (Providers.P p : Providers.list(this)) {
            boolean on = p.id.equals(act);
            if (on) focus = i;
            i++;
            addMenu((on ? "✓   " : "       ") + p.name, () -> {
                if (!on) switchProvider(p.id, p.name);
            });
        }
        addMenu("＋   Add another provider", this::addProvider);
        if (Providers.count(this) > 1 && !Providers.combined(this)) addMenu("✗   Remove " + Providers.activeName(this) + "…", this::confirmRemoveProvider);
        addMenu("‹   Back", this::showMenu);
        openMenu(focus);
    }

    private void switchProvider(String id, String name) {
        h.removeCallbacksAndMessages(null);
        releasePlayer();
        // Keep the channel that is on, where the new view has it too.
        if (cur != null && (Providers.ALL.equals(id) || id.equals(cur.prov))) {
            Providers.prefs(this, id).edit().putString(Prefs.LAST, cur.id).apply();
        }
        Providers.setActive(this, id);
        repo.switchProvider();
        Toast.makeText(this, "Switching to " + name + "…", Toast.LENGTH_SHORT).show();
        recreate();
    }

    private void openSettings(String provider) {
        startActivity(new Intent(this, SetupActivity.class).putExtra(SetupActivity.EXTRA_PROVIDER, provider)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
    }

    /** Combined view: whose settings? */
    private void showSettingsMenu() {
        menuList.removeAllViews();
        for (String id : Providers.activeIds(this)) addMenu("Settings of " + Providers.name(this, id), () -> openSettings(id));
        addMenu("‹   Back", this::showMenu);
        openMenu(0);
    }

    private void addProvider() {
        h.removeCallbacksAndMessages(null);
        releasePlayer();
        Providers.add(this);
        repo.switchProvider();
        // The fresh screen sees an empty login and opens Settings (and the phone setup page).
        recreate();
    }

    private void confirmRemoveProvider() {
        String name = Providers.activeName(this);
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Remove " + name + "?")
                .setMessage("Its login, favorites and channel list are deleted from this TV. Your other providers stay.")
                .setPositiveButton("Remove", (d, w) -> {
                    h.removeCallbacksAndMessages(null);
                    releasePlayer();
                    Providers.remove(this, Providers.active(this));
                    repo.switchProvider();
                    recreate();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ------------------------------------------------------------------ skins

    private void showSkinMenu() {
        hideBannerNow();
        hidePanel();
        menuList.removeAllViews();
        Skin cur = Skin.current(this);
        int focus = 0;
        for (int i = 0; i < Skin.ALL.length; i++) {
            Skin s = Skin.ALL[i];
            boolean on = s == cur;
            if (on) focus = i;
            addMenu((on ? "✓   " : "       ") + s.name + "   ·   " + s.blurb, () -> {
                if (on) return;
                Skin.set(this, s);
                // Reopen this screen in the new colors; the channel keeps playing from where it was.
                recreate();
            });
        }
        addMenu("‹   Back", this::showMenu);
        openMenu(focus);
    }

    /** Watching in Safari on an iPad or phone: on/off, the address and the pairing PIN. */
    private void showIpadMenu() {
        hideBannerNow();
        hidePanel();
        menuList.removeAllViews();
        if (!IpadServer.enabled(this)) {
            addMenu("Turn on", () -> {
                IpadServer.enable(this, true);
                showIpadMenu();
            });
        } else {
            String ip = SetupServer.ip();
            addMenu("Safari:  " + (ip == null ? "(no network)" : ip + ":" + IpadServer.PORT), this::showIpadMenu);
            addMenu("PIN:  " + IpadServer.openPairing() + "   (10 min)", this::showIpadMenu);
            int n = IpadServer.paired(this);
            if (n > 0) addMenu("Forget paired devices  (" + n + ")", () -> {
                IpadServer.forgetDevices(this);
                showIpadMenu();
            });
            addMenu("Turn off", () -> {
                IpadServer.enable(this, false);
                showIpadMenu();
            });
        }
        addMenu("‹   Back", this::showMenu);
        openMenu(0);
    }

    private void showGlassMenu() {
        hideBannerNow();
        hidePanel();
        menuList.removeAllViews();
        int cur = Glass.level(this);
        for (int i = 0; i < Glass.NAMES.length; i++) {
            int l = i;
            addMenu((i == cur ? "✓   " : "       ") + Glass.NAMES[i], () -> {
                Glass.set(this, l);
                applyGlass();
                showGlassMenu();  // stays open, so the change can be seen and compared
            });
        }
        addMenu("‹   Back", this::showMenu);
        openMenu(cur);
    }

    /** Backgrounds of everything that opens over the live picture. */
    private void applyGlass() {
        int bg = Glass.panel(this);
        menu.setBackgroundColor(bg);
        findViewById(R.id.panel_groups).setBackgroundColor(bg);
        findViewById(R.id.panel_channels).setBackgroundColor(bg);
        findViewById(R.id.guide_info).setBackgroundColor(bg);
        grid.setBackgroundColor(bg);
        grid.skin();
        if (Glass.on(this)) panel.setBackground(null);
        else panel.setBackgroundResource(R.drawable.panel_bg);
        android.graphics.drawable.GradientDrawable card = new android.graphics.drawable.GradientDrawable();
        card.setColor(Glass.card(this));
        card.setCornerRadius(dp(16));
        card.setStroke(dp(1), 0x22FFFFFF);
        details.setBackground(card);
    }

    private static final int REQ_MULTIVIEW = 7;

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_MULTIVIEW && res == RESULT_OK && data != null) {
            Channel c = repo.byId(data.getStringExtra(MultiViewActivity.RESULT_CHANNEL));
            if (c != null && (cur == null || !c.id.equals(cur.id))) play(c);
        }
        if (req == REQ_REPLAY && res == RESULT_OK && data != null) replayEnded(data);
    }

    private void showMultiMenu() {
        menuList.removeAllViews();
        addMenu("2 channels side by side", () -> multiView(MultiViewActivity.SPLIT));
        addMenu("4 channels  (2 × 2)", () -> multiView(MultiViewActivity.QUAD));
        addMenu("Picture-in-picture  (a small one in the corner)", () -> multiView(MultiViewActivity.PIP));
        addMenu("‹   Back", this::showMenu);
        openMenu(0);
    }

    private void multiView(int mode) {
        startActivityForResult(new Intent(this, MultiViewActivity.class)
                .putExtra(MultiViewActivity.EXTRA_CHANNEL, cur == null ? null : cur.id)
                .putExtra(MultiViewActivity.EXTRA_GROUP, curGroup)
                .putExtra(MultiViewActivity.EXTRA_MODE, mode), REQ_MULTIVIEW);
    }

    // ------------------------------------------------------------------ search and saved searches

    private final Runnable liveSearchR = this::runLiveSearch;

    /** "🔍 Search" in the channel list: the box above the channels, and the keyboard if {@code keyboard}. */
    private void openLiveSearch(boolean keyboard) {
        if (searchQ == null) {
            searchQ = "";
            liveSearch.setText("");
            panelList = new ArrayList<>();
            searchWhy = new java.util.HashMap<>();
            ca.notifyDataSetChanged();
            groupTitle.setText("Channels, and shows in the next 24 hours");
            details.setVisibility(View.INVISIBLE);
            ga.notifyItemRangeChanged(0, groupList.size(), "sel");
        }
        liveSearch.setVisibility(View.VISIBLE);
        liveSearch.requestFocus();
        bumpPanel();
        if (keyboard) TvKeyboard.show(this, liveSearch, this::liveSearchDone, true);
    }

    private void liveSearchDone() {
        h.removeCallbacks(liveSearchR);
        focusResults = true;
        runLiveSearch();
    }

    private void runLiveSearch() {
        if (searchQ == null) return;
        String q = liveSearch.getText().toString().trim();
        int my = ++searchGen;
        List<Channel> all = chans(Repo.G_ALL);
        searchBg.execute(() -> {
            SavedSearch.ChannelResult r = SavedSearch.channels(repo, all, q);
            h.post(() -> {
                if (my != searchGen || searchQ == null || isFinishing()) return;
                searchQ = q;
                panelList = r.channels;
                searchWhy = r.why;
                ca.notifyDataSetChanged();
                if (!q.isEmpty()) groupTitle.setText("Search “" + android.text.BidiFormatter.getInstance().unicodeWrap(q) + "”   ·   "
                        + (panelList.isEmpty() ? "nothing found" : panelList.size() + " found"));
                details.setVisibility(View.INVISIBLE);
                if (!panelList.isEmpty()) channelsRv.scrollToPosition(0);
                if (focusResults && !TvKeyboard.showing()) {
                    if (!panelList.isEmpty()) focusPos(channelsRv, 0);
                    else liveSearch.requestFocus();
                }
                focusResults = false;
            });
        });
    }

    private void endLiveSearch() {
        if (searchQ == null) return;
        searchQ = null;
        searchGen++;
        h.removeCallbacks(liveSearchR);
        liveSearch.setVisibility(View.GONE);
    }

    private void showSavedMenu() {
        menuList.removeAllViews();
        for (String q : SavedSearch.queries(this)) addMenu("🔍   " + q, () -> showSavedHits(q));
        addMenu("＋   Save a new search…", () -> {
            showPanel();
            openLiveSearch(true);
        });
        addMenu("‹   Back", this::showMenu);
        openMenu(0);
    }

    /** What a saved search finds now, to open one; or to stop saving it. */
    private void showSavedHits(String q) {
        note("Looking for “" + q + "”…", false);
        SavedSearch.all(this, q, hits -> {
            if (isFinishing()) return;
            note.setVisibility(View.GONE);
            android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setNeutralButton("Stop saving", (x, w) -> {
                        SavedSearch.remove(this, q);
                        note("“" + q + "” is no longer saved", false);
                    })
                    .setNegativeButton("Close", null);
            if (hits.isEmpty()) b.setTitle("🔍  " + q).setMessage("Nothing matches yet. Behemoth will tell you when something does.");
            else b.setTitle("🔍  " + q + "   ·   " + hits.size() + " found").setItems(labels(hits), (x, i) -> openHit(hits.get(i)));
            b.show();
        });
    }

    private String[] labels(List<SavedSearch.Hit> hits) {
        String[] a = new String[hits.size()];
        for (int i = 0; i < a.length; i++) a[i] = hits.get(i).label(this);
        return a;
    }

    private void openHit(SavedSearch.Hit hit) {
        if (hit.item != null) {
            startActivity(new Intent(this, DetailsActivity.class)
                    .putExtra(DetailsActivity.EXTRA_SERIES, hit.item.series)
                    .putExtra(DetailsActivity.EXTRA_ID, hit.item.id));
            return;
        }
        Channel c = repo.byId(hit.ch.id);
        if (c == null) c = hit.ch;
        if (hit.p.start <= System.currentTimeMillis()) {
            hidePanel();
            hideMenu();
            if (cur == null || !cur.id.equals(c.id)) play(c);
        } else showProgrammeMenu(c, hit.p, hit.p.start, hit.p.stop);  // later: record it
    }

    /** Every half hour: new matches for the saved searches, and (every 6 hours) a new version. */
    private final Runnable savedCheck = new Runnable() {
        @Override
        public void run() {
            h.removeCallbacks(this);
            h.postDelayed(this, 30 * 60_000L);
            if (isFinishing() || intro != null) return;
            SavedSearch.check(PlayerActivity.this, PlayerActivity.this::showNews);
            if (RecordService.active() == null) Update.auto(PlayerActivity.this, false);
        }
    };

    private void showNews(List<SavedSearch.Hit> hits) {
        pendingNews.addAll(hits);
        h.removeCallbacks(newsR);
        h.postDelayed(newsR, 500);
    }

    /** The notice, when nothing else is on screen (otherwise when the screen is ours again). */
    private final Runnable newsR = () -> {
        if (pendingNews.isEmpty() || isFinishing() || !hasWindowFocus() || intro != null) return;
        ArrayList<SavedSearch.Hit> l = new ArrayList<>(pendingNews);
        pendingNews.clear();
        StringBuilder m = new StringBuilder();
        String q = null;
        for (SavedSearch.Hit x : l) {
            if (!x.query.equals(q)) {
                q = x.query;
                if (m.length() > 0) m.append('\n');
                m.append("🔍  ").append(q).append('\n');
            }
            m.append("      ").append(x.label(this)).append('\n');
        }
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("🔔  New for your saved searches")
                .setMessage(m.toString().trim())
                .setPositiveButton(l.size() == 1 ? "Open" : "Choose one…", (x, w) -> {
                    if (l.size() == 1) openHit(l.get(0));
                    else new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("New for your saved searches")
                            .setItems(labels(l), (y, i) -> openHit(l.get(i)))
                            .setNegativeButton("Close", null)
                            .show();
                })
                .setNegativeButton("OK", null)
                .create();
        d.show();
        d.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).requestFocus();
    };

    private void addMenu(String label, Runnable r) {
        TextView tv = (TextView) getLayoutInflater().inflate(R.layout.item_menu, menuList, false);
        tv.setText(label);
        tv.setOnClickListener(v -> {
            hideMenu();
            r.run();
        });
        menuList.addView(tv);
    }

    private void hideMenu() {
        menu.setVisibility(View.GONE);
        if (vis(guide)) grid.requestFocus();
        recordingCard();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}

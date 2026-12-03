package com.kj.glassiptv;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Movie or series page: poster, plot, Play/Resume; for series a season picker and episode list. */
public class DetailsActivity extends Activity {
    static final String EXTRA_SERIES = "series", EXTRA_ID = "id";

    private Vod.Item item;
    private Vod.Info info;
    private TextView title, meta, plot, cast, status;
    private ImageView poster, backdrop;
    private Button play, resume;
    private View seasonsScroll;
    private LinearLayout seasons;
    private RecyclerView episodesRv;
    private final List<Vod.Episode> episodes = new ArrayList<>();
    private int curSeason = -1;
    private final EpAdapter ea = new EpAdapter();

    @Override
    protected void onCreate(Bundle b) {
        Skin.apply(this);
        super.onCreate(b);
        setContentView(R.layout.activity_details);
        title = findViewById(R.id.v_title);
        meta = findViewById(R.id.v_meta);
        plot = findViewById(R.id.v_plot);
        cast = findViewById(R.id.v_cast);
        status = findViewById(R.id.v_status);
        poster = findViewById(R.id.d_poster);
        backdrop = findViewById(R.id.d_backdrop);
        play = findViewById(R.id.v_play);
        resume = findViewById(R.id.v_resume);
        seasonsScroll = findViewById(R.id.v_seasons_scroll);
        seasons = findViewById(R.id.v_seasons);
        episodesRv = findViewById(R.id.v_episodes);
        episodesRv.setLayoutManager(new LinearLayoutManager(this));
        episodesRv.setAdapter(ea);
        episodesRv.setItemAnimator(null);

        boolean isSeries = getIntent().getBooleanExtra(EXTRA_SERIES, false);
        String id = getIntent().getStringExtra(EXTRA_ID);
        Vod.library(this, isSeries, (lib, err) -> {
            item = lib == null ? null : lib.byId.get(id);
            if (item == null) {
                finish();
                return;
            }
            showBasics();
            loadInfo();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (item != null) {
            updateButtons();
            ea.notifyItemRangeChanged(0, episodes.size(), "p");
        }
    }

    private void showBasics() {
        title.setText(item.name);
        meta.setText(item.rating.isEmpty() ? item.cat : "★ " + item.rating + "   ·   " + item.cat);
        if (!item.poster.isEmpty()) {
            Poster.load(Glide.with(this), item.poster, Poster.LARGE, poster);
            Poster.load(Glide.with(this), item.poster, Poster.LARGE, backdrop);
        }
        play.setOnClickListener(v -> playFromStart());
        resume.setOnClickListener(v -> playResume());
        if (item.series) {
            play.setText("▶  Play S1 E1");
            play.setEnabled(false);
        }
        updateButtons();
        play.requestFocus();
        status.setText("Loading details…");
    }

    private void loadInfo() {
        Vod.info(this, item, (inf, err) -> {
            if (isFinishing()) return;
            status.setText("");
            if (inf == null) {
                status.setText(item.series ? "Could not load the episodes: " + err : "");
                return;
            }
            info = inf;
            StringBuilder m = new StringBuilder();
            add(m, inf.year);
            add(m, inf.genre);
            add(m, inf.duration);
            String r = !inf.rating.isEmpty() ? inf.rating : item.rating;
            if (!r.isEmpty()) add(m, "★ " + r);
            if (Providers.combined(this)) add(m, Providers.name(this, Providers.owner(item.id)));
            if (m.length() > 0) meta.setText(m);
            plot.setText(inf.plot);
            String c = inf.cast.isEmpty() ? "" : "Cast: " + inf.cast;
            if (!inf.director.isEmpty()) c += (c.isEmpty() ? "" : "\n") + "Director: " + inf.director;
            cast.setText(c);
            if (!inf.backdrop.isEmpty()) Poster.load(Glide.with(this), inf.backdrop, Poster.WIDE, backdrop);
            if (item.poster.isEmpty() && !inf.cover.isEmpty()) Poster.load(Glide.with(this), inf.cover, Poster.LARGE, poster);
            if (item.series) setupSeasons();
        });
    }

    private static void add(StringBuilder sb, String s) {
        if (s == null || s.isEmpty()) return;
        if (sb.length() > 0) sb.append("   ·   ");
        sb.append(s);
    }

    // ------------------------------------------------------------------ movies

    private void updateButtons() {
        if (item.series) {
            Vod.Episode next = nextEpisode();
            if (next != null) {
                long pos = Resume.position(this, "e" + next.id);
                resume.setText(pos > 0 ? "▶  Resume S" + next.season + " E" + next.num + " from " + Resume.clock(pos)
                        : "▶  Continue with S" + next.season + " E" + next.num);
                resume.setVisibility(View.VISIBLE);
            } else resume.setVisibility(View.GONE);
            return;
        }
        long pos = Resume.position(this, item.key());
        resume.setVisibility(pos > 0 ? View.VISIBLE : View.GONE);
        resume.setText("▶  Resume from " + Resume.clock(pos));
        play.setText(pos > 0 ? "Play from start" : "▶  Play");
    }

    private void playFromStart() {
        if (item.series) {
            List<Vod.Episode> all = allEpisodes();
            if (!all.isEmpty()) playEpisode(all.get(0), false);
            return;
        }
        startPlayer(new String[]{Vod.movieUrl(this, item)}, new String[]{item.name}, new String[]{item.key()}, 0, 0);
    }

    private void playResume() {
        if (item.series) {
            Vod.Episode e = nextEpisode();
            if (e != null) playEpisode(e, true);
            return;
        }
        startPlayer(new String[]{Vod.movieUrl(this, item)}, new String[]{item.name}, new String[]{item.key()}, 0,
                Resume.position(this, item.key()));
    }

    private void startPlayer(String[] urls, String[] titles, String[] keys, int index, long startPos) {
        Resume.touch(this, item.series ? "s" : "m", item.id);
        startActivity(new Intent(this, VodPlayerActivity.class)
                .putExtra(VodPlayerActivity.EXTRA_URLS, urls)
                .putExtra(VodPlayerActivity.EXTRA_TITLES, titles)
                .putExtra(VodPlayerActivity.EXTRA_KEYS, keys)
                .putExtra(VodPlayerActivity.EXTRA_INDEX, index)
                .putExtra(VodPlayerActivity.EXTRA_START, startPos)
                .putExtra(VodPlayerActivity.EXTRA_SERIES_ID, item.series ? item.id : null));
    }

    // ------------------------------------------------------------------ series

    private List<Vod.Episode> allEpisodes() {
        ArrayList<Vod.Episode> l = new ArrayList<>();
        if (info != null) for (List<Vod.Episode> s : info.seasons.values()) l.addAll(s);
        return l;
    }

    /** The last episode played if unfinished, otherwise the one after it; null if never started. */
    private Vod.Episode nextEpisode() {
        String last = Resume.lastEpisode(this, item.id);
        if (last.isEmpty() || info == null) return null;
        List<Vod.Episode> all = allEpisodes();
        for (int i = 0; i < all.size(); i++) {
            if (!all.get(i).id.equals(last)) continue;
            if (Resume.watched(this, "e" + last) && Resume.position(this, "e" + last) == 0) {
                return i + 1 < all.size() ? all.get(i + 1) : null;
            }
            return all.get(i);
        }
        return null;
    }

    private void setupSeasons() {
        if (info.seasons.isEmpty()) {
            status.setText("No episodes available.");
            return;
        }
        play.setEnabled(true);
        Vod.Episode first = allEpisodes().get(0);
        play.setText("▶  Play S" + first.season + " E" + first.num);
        seasons.removeAllViews();
        for (Map.Entry<Integer, List<Vod.Episode>> s : info.seasons.entrySet()) {
            Button sb = (Button) getLayoutInflater().inflate(R.layout.item_season, seasons, false);
            int n = s.getKey();
            sb.setText("Season " + n + "  (" + s.getValue().size() + ")");
            sb.setTag(n);
            sb.setOnClickListener(v -> showSeason(n, true));
            sb.setOnFocusChangeListener((v, has) -> {
                if (has) showSeason(n, false);
            });
            seasons.addView(sb);
        }
        seasonsScroll.setVisibility(View.VISIBLE);
        episodesRv.setVisibility(View.VISIBLE);
        Vod.Episode next = nextEpisode();
        showSeason(next != null ? next.season : info.seasons.firstKey(), false);
        updateButtons();
    }

    private void showSeason(int n, boolean focusList) {
        if (n != curSeason) {
            curSeason = n;
            episodes.clear();
            List<Vod.Episode> l = info.seasons.get(n);
            if (l != null) episodes.addAll(l);
            ea.notifyDataSetChanged();
            for (int i = 0; i < seasons.getChildCount(); i++) {
                View c = seasons.getChildAt(i);
                c.setSelected(Integer.valueOf(n).equals(c.getTag()));
            }
        }
        if (focusList && !episodes.isEmpty()) {
            episodesRv.scrollToPosition(0);
            episodesRv.post(() -> {
                RecyclerView.ViewHolder vh = episodesRv.findViewHolderForAdapterPosition(0);
                if (vh != null) vh.itemView.requestFocus();
            });
        }
    }

    private void playEpisode(Vod.Episode e, boolean resumeIt) {
        List<Vod.Episode> all = allEpisodes();
        int idx = Math.max(0, all.indexOf(e));
        String[] urls = new String[all.size()], titles = new String[all.size()], keys = new String[all.size()];
        for (int i = 0; i < all.size(); i++) {
            Vod.Episode x = all.get(i);
            urls[i] = Vod.episodeUrl(this, x);
            titles[i] = item.name + "  ·  S" + x.season + " E" + x.num + (x.title.isEmpty() ? "" : "  ·  " + x.title);
            keys[i] = "e" + x.id;
        }
        long start = resumeIt ? Resume.position(this, keys[idx]) : 0;
        Resume.lastEpisode(this, item.id, e.id);
        startPlayer(urls, titles, keys, idx, start);
    }

    private final class EpAdapter extends RecyclerView.Adapter<EpAdapter.VH> {
        final class VH extends RecyclerView.ViewHolder {
            final TextView t, s;
            final ProgressBar p;
            Vod.Episode e;

            VH(View v) {
                super(v);
                t = v.findViewById(R.id.e_title);
                s = v.findViewById(R.id.e_sub);
                p = v.findViewById(R.id.e_prog);
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            View v = getLayoutInflater().inflate(R.layout.item_episode, parent, false);
            VH vh = new VH(v);
            v.setOnClickListener(x -> {
                if (vh.e == null) return;
                long pos = Resume.position(DetailsActivity.this, "e" + vh.e.id);
                playEpisode(vh.e, pos > 0);
            });
            v.setOnKeyListener((x, k, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (k == KeyEvent.KEYCODE_DPAD_UP && vh.getBindingAdapterPosition() == 0) {
                    View sb = seasons.findViewWithTag(curSeason);
                    if (sb != null) sb.requestFocus();
                    return true;
                }
                return k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT;
            });
            return vh;
        }

        @Override
        public void onBindViewHolder(@NonNull VH vh, int pos) {
            Vod.Episode e = episodes.get(pos);
            vh.e = e;
            vh.t.setText("E" + e.num + (e.title.isEmpty() ? "" : "   " + e.title));
            String sub = e.durationSec > 0 ? (e.durationSec / 60) + " min" : "";
            boolean w = Resume.watched(DetailsActivity.this, "e" + e.id);
            long p = Resume.position(DetailsActivity.this, "e" + e.id);
            if (p > 0) sub += (sub.isEmpty() ? "" : "   ·   ") + "stopped at " + Resume.clock(p);
            else if (w) sub += (sub.isEmpty() ? "" : "   ·   ") + "✓ watched";
            if (!e.plot.isEmpty()) sub += (sub.isEmpty() ? "" : "   ·   ") + e.plot;
            vh.s.setText(sub);
            int prog = Resume.progress(DetailsActivity.this, "e" + e.id);
            vh.p.setVisibility(prog > 0 ? View.VISIBLE : View.GONE);
            vh.p.setProgress(prog);
        }

        @Override
        public int getItemCount() {
            return episodes.size();
        }
    }
}

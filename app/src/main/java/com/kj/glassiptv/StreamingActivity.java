package com.kj.glassiptv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Streaming apps + "where to watch" search: the installed streaming apps on the left, and for a search,
 * each matching movie/show with the services that have it (your IPTV library, Hulu, Disney+…).
 * Opening one launches that app — its own login is used, nothing is stored here.
 */
public class StreamingActivity extends Activity {
    private EditText search;
    private TextView head, status;
    private RecyclerView appsRv, resRv;
    private List<Streaming.App> apps = new ArrayList<>();
    private List<Streaming.Title> results = new ArrayList<>();
    private final AppAdapter aa = new AppAdapter();
    private final ResultAdapter ra = new ResultAdapter();
    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Runnable applySearch = this::runSearch;
    private Vod.Library movies, series;
    private String query = "";
    private int gen;

    @Override
    protected void onCreate(Bundle b) {
        Skin.apply(this);
        super.onCreate(b);
        setContentView(R.layout.activity_streaming);
        search = findViewById(R.id.s_search);
        head = findViewById(R.id.s_head);
        status = findViewById(R.id.s_status);
        appsRv = findViewById(R.id.s_apps);
        resRv = findViewById(R.id.s_results);
        appsRv.setLayoutManager(new LinearLayoutManager(this));
        appsRv.setAdapter(aa);
        appsRv.setItemAnimator(null);
        resRv.setLayoutManager(new LinearLayoutManager(this));
        resRv.setAdapter(ra);
        resRv.setItemAnimator(null);

        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b2, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b2, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                h.removeCallbacks(applySearch);
                h.postDelayed(applySearch, 1000);
            }
        });
        search.setOnEditorActionListener((v, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_SEARCH || id == EditorInfo.IME_ACTION_DONE
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                h.removeCallbacks(applySearch);
                query = "";
                runSearch();
                return true;
            }
            return false;
        });

        // OK opens the app's own keyboard (English and Arabic).
        TvKeyboard.attach(this, search, null, () -> {
            h.removeCallbacks(applySearch);
            query = "";
            runSearch();
        });

        head.setText("Where to watch");
        status.setText(idleText());

        if (Vod.supported(this)) {
            // Your IPTV library is part of every search; loaded in the background (cached after the first time).
            Vod.library(this, false, (l, err) -> {
                movies = l;
                refreshSearch();
            });
            Vod.library(this, true, (l, err) -> {
                series = l;
                refreshSearch();
            });
        }
        search.requestFocus();
    }

    @Override
    protected void onPause() {
        TvKeyboard.hideSystem(this);
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // An app may have been installed from the Appstore meanwhile.
        Streaming.forgetApps();
        List<Streaming.App> now = Streaming.streamingApps(this);
        boolean same = now.size() == apps.size();
        for (int i = 0; same && i < now.size(); i++) same = now.get(i).pkg.equals(apps.get(i).pkg);
        if (same) return;  // redrawing would lose the selected result
        apps = now;
        aa.notifyDataSetChanged();
        if (!results.isEmpty()) {
            Streaming.attachApps(this, results);
            ra.notifyDataSetChanged();
        }
    }

    private String idleText() {
        String ip = SetupServer.ip();
        if (Streaming.key(this).isEmpty()) {
            return "Type a movie or show name above.\n\nRight now only your IPTV library is searched.\n"
                    + "To also see which apps have it (Hulu, Disney+, Netflix, Prime Video, Max…), add a free TMDB key:\n"
                    + "☰ → Settings on the TV, then open http://" + (ip == null ? "<TV address>" : ip) + ":" + SetupServer.PORT
                    + " on your phone.";
        }
        return "Type a movie or show name above.\nYou'll see every app that has it — and your IPTV library.";
    }

    /** A library finished loading after the search was typed: search again so its hits show up. */
    private void refreshSearch() {
        if (isFinishing() || query.isEmpty()) return;
        query = "";
        runSearch();
    }

    private void runSearch() {
        String q = search.getText().toString().trim();
        if (q.equals(query)) return;
        query = q;
        int my = ++gen;
        if (q.length() < 2) {
            results = new ArrayList<>();
            ra.notifyDataSetChanged();
            head.setText("Where to watch");
            status.setText(idleText());
            return;
        }
        head.setText("Searching “" + q + "”…");
        status.setText("");
        String key = Streaming.key(this);
        Vod.Library mv = movies, sr = series;
        bg.execute(() -> {
            List<Streaming.Title> out = new ArrayList<>();
            String err = null;
            try {
                if (!key.isEmpty()) {
                    out = Streaming.search(key, q);
                    for (Streaming.Title t : out) {
                        for (Vod.Item it : Streaming.iptvMatches(t.tv ? sr : mv, t)) t.offers.add(iptvOffer(it));
                    }
                } else {
                    out = iptvOnly(q, mv, sr);
                }
                Streaming.attachApps(this, out);
            } catch (Exception e) {
                err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                // Still show IPTV hits when TMDB can't be reached.
                out = iptvOnly(q, mv, sr);
            }
            final List<Streaming.Title> res = out;
            final String why = err;
            h.post(() -> {
                if (my != gen || isFinishing()) return;
                results = res;
                ra.notifyDataSetChanged();
                resRv.scrollToPosition(0);
                head.setText("“" + q + "”   ·   " + res.size() + " found" + (why == null ? "" : "   ·   streaming apps: " + why));
                status.setText(res.isEmpty() ? "Nothing found for “" + q + "”" + (why == null ? "" : "\n" + why) : "");
                if (!res.isEmpty() && !search.hasFocus()) focusResult(0);
            });
        });
    }

    private static Streaming.Offer iptvOffer(Vod.Item it) {
        Streaming.Offer o = new Streaming.Offer();
        o.provider = "Behemoth " + (it.series ? "Series" : "Movies");
        o.kind = "IPTV";
        o.iptv = it;
        return o;
    }

    private static List<Streaming.Title> iptvOnly(String q, Vod.Library mv, Vod.Library sr) {
        List<Streaming.Title> out = new ArrayList<>();
        for (Vod.Library lib : new Vod.Library[]{mv, sr}) {
            if (lib == null) continue;
            int n = 0;
            for (Vod.Item it : Vod.search(lib, q)) {
                if (n++ >= 25) break;
                Streaming.Title t = new Streaming.Title();
                t.tv = it.series;
                t.name = it.name;
                t.poster = it.poster;
                t.offers.add(iptvOffer(it));
                out.add(t);
            }
        }
        return out;
    }

    private void focusResult(int pos) {
        resRv.scrollToPosition(pos);
        resRv.postDelayed(() -> {
            RecyclerView.ViewHolder vh = resRv.findViewHolderForAdapterPosition(pos);
            if (vh != null) vh.itemView.requestFocus();
        }, 80);
    }

    static String pretty(String provider) {
        return provider.replace("Disney Plus", "Disney+").replace("Paramount Plus", "Paramount+")
                .replace("Apple TV Plus", "Apple TV+").replace("AMC Plus", "AMC+").replace("MGM Plus", "MGM+");
    }

    private String iptvName(Vod.Item it) {
        return Providers.combined(this) ? Providers.name(this, Providers.owner(it.id)) : "Your IPTV";
    }

    private String whereLine(Streaming.Title t) {
        StringBuilder watch = new StringBuilder(), pay = new StringBuilder();
        for (Streaming.Offer o : t.offers) {
            String name = o.iptv != null ? "★ " + iptvName(o.iptv) : pretty(o.provider) + (o.app != null ? " ✓" : "");
            StringBuilder sb = o.watchable() ? watch : pay;
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(name);
        }
        if (watch.length() == 0 && pay.length() == 0) return "Not on any streaming service here right now";
        String s = watch.length() > 0 ? "▶  " + watch : "";
        if (pay.length() > 0) s += (s.isEmpty() ? "" : "\n") + "Rent / buy:  " + pay;
        return s;
    }

    private void choose(Streaming.Title t) {
        if (t.offers.isEmpty()) {
            Toast.makeText(this, "No streaming app has “" + t.name + "” right now", Toast.LENGTH_LONG).show();
            return;
        }
        List<String> labels = new ArrayList<>();
        for (Streaming.Offer o : t.offers) {
            String svc = pretty(o.provider);
            String what;
            if (o.iptv != null) what = "▶  Watch now in Behemoth (" + (o.iptv.series ? "Series" : "Movies")
                    + (Providers.combined(this) ? " · " + iptvName(o.iptv) : "") + ")";
            else if (o.app != null) what = "▶  Open " + o.app.label + "   ·   " + kindText(o);
            else what = "⬇  Get the " + svc + " app   ·   " + kindText(o);
            labels.add(what);
        }
        String title = t.name + (t.year.isEmpty() ? "" : " (" + t.year + ")");
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(title)
                .setItems(labels.toArray(new String[0]), (d, which) -> act(t, t.offers.get(which)))
                .setNegativeButton("Back", null)
                .show();
    }

    private static String kindText(Streaming.Offer o) {
        switch (o.kind) {
            case "Included":
                return "included with " + pretty(o.provider);
            case "Free":
                return "free";
            case "With ads":
                return "free with ads";
            case "Rent":
                return "rent";
            case "Buy":
                return "buy";
            default:
                return o.kind;
        }
    }

    private void act(Streaming.Title t, Streaming.Offer o) {
        if (o.iptv != null) {
            startActivity(new Intent(this, DetailsActivity.class)
                    .putExtra(DetailsActivity.EXTRA_SERIES, o.iptv.series)
                    .putExtra(DetailsActivity.EXTRA_ID, o.iptv.id));
            return;
        }
        if (o.app != null) {
            Toast.makeText(this, Streaming.open(this, o.app, t.name), Toast.LENGTH_LONG).show();
            return;
        }
        if (!Streaming.getApp(this, o.provider)) {
            Toast.makeText(this, pretty(o.provider) + " isn't installed – get it from the Appstore", Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------ adapters

    private final class AppAdapter extends RecyclerView.Adapter<AppAdapter.VH> {
        final class VH extends RecyclerView.ViewHolder {
            final TextView name, count;
            Streaming.App app;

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
            v.setOnClickListener(x -> {
                if (vh.app != null) Toast.makeText(StreamingActivity.this,
                        Streaming.open(StreamingActivity.this, vh.app, null), Toast.LENGTH_SHORT).show();
            });
            v.setOnKeyListener((x, k, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                int p = vh.getBindingAdapterPosition();
                if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (!results.isEmpty()) focusResult(0);
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_UP && p == 0) {
                    search.requestFocus();
                    return true;
                }
                return k == KeyEvent.KEYCODE_DPAD_DOWN && p == getItemCount() - 1;
            });
            return vh;
        }

        @Override
        public void onBindViewHolder(@NonNull VH vh, int pos) {
            vh.app = apps.get(pos);
            vh.name.setText(vh.app.label);
            vh.count.setText("▶");
        }

        @Override
        public int getItemCount() {
            return apps.size();
        }
    }

    private final class ResultAdapter extends RecyclerView.Adapter<ResultAdapter.VH> {
        final class VH extends RecyclerView.ViewHolder {
            final ImageView img;
            final TextView title, sub, where;
            Streaming.Title t;

            VH(View v) {
                super(v);
                img = v.findViewById(R.id.r_img);
                title = v.findViewById(R.id.r_title);
                sub = v.findViewById(R.id.r_sub);
                where = v.findViewById(R.id.r_where);
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            View v = getLayoutInflater().inflate(R.layout.item_result, parent, false);
            VH vh = new VH(v);
            v.setOnClickListener(x -> {
                if (vh.t != null) choose(vh.t);
            });
            v.setOnKeyListener((x, k, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                int p = vh.getBindingAdapterPosition();
                if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                    search.requestFocus();
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_UP && p == 0) {
                    search.requestFocus();
                    return true;
                }
                return k == KeyEvent.KEYCODE_DPAD_DOWN && p == getItemCount() - 1;
            });
            return vh;
        }

        @Override
        public void onBindViewHolder(@NonNull VH vh, int pos) {
            Streaming.Title t = results.get(pos);
            vh.t = t;
            vh.title.setText(t.name);
            String type = t.tv ? "Series" : "Movie";
            String sub = t.year.isEmpty() ? type : t.year + "  ·  " + type;
            if (!t.overview.isEmpty()) sub += "  ·  " + t.overview;
            vh.sub.setText(sub);
            vh.where.setText(whereLine(t));
            if (t.poster.isEmpty()) {
                Glide.with(StreamingActivity.this).clear(vh.img);
                vh.img.setImageDrawable(null);
            } else {
                Poster.load(Glide.with(StreamingActivity.this), t.poster, Poster.GRID, vh.img);
            }
        }

        @Override
        public int getItemCount() {
            return results.size();
        }
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        bg.shutdownNow();
        super.onDestroy();
    }
}

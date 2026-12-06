package com.kj.glassiptv;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;


import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** Movies or Series: categories on the left, a poster grid on the right, search on top. */
public class LibraryActivity extends Activity {
    static final String EXTRA_SERIES = "series";
    private static final int SPAN = 5, SPAN_NAMES = 2;
    private static final String[] SORTS = {"Provider's order", "Recently added first", "A → Z", "Z → A",
            "Highest rated first", "Newest year first  (the year in the name)"};
    private static final String[] SORT_SHORT = {"Sort", "Newest", "A → Z", "Z → A", "Rating", "Year"};
    private static final String C_CONTINUE = "Continue watching", C_RECENT = "Recently added", C_ALL = "All", C_EDIT = "✎  Hide & reorder categories";

    private boolean isSeries;
    private Vod.Library lib;
    private final List<String> catList = new ArrayList<>();
    private List<Vod.Item> shown = new ArrayList<>();
    private Set<String> hid = Collections.emptySet();  // categories hidden with "Hide & reorder"
    private List<Vod.Item> visAll;                    // everything but the hidden categories
    private String curCat;
    private String query = "";

    private RecyclerView catsRv, gridRv;
    private TextView catTitle, status, sortBtn, viewBtn;
    private int sort, span = SPAN;
    private boolean names;
    private EditText search;
    private final CatAdapter ca = new CatAdapter();
    private final PosterAdapter pa = new PosterAdapter();
    private final Handler h = new Handler(Looper.getMainLooper());
    private long catKeyAt;
    private String pendingCat;
    private final Runnable applyCat = () -> {
        if (pendingCat != null && !pendingCat.equals(curCat) && !C_EDIT.equals(pendingCat)) showCat(pendingCat);
    };
    private final Runnable applySearch = this::runSearch;
    private final Runnable newer = this::takeNewer;

    @Override
    protected void onCreate(Bundle b) {
        Skin.apply(this);
        super.onCreate(b);
        setContentView(R.layout.activity_library);
        isSeries = getIntent().getBooleanExtra(EXTRA_SERIES, false);
        ((TextView) findViewById(R.id.lib_title)).setText(isSeries ? "Series" : "Movies");
        catsRv = findViewById(R.id.cats);
        gridRv = findViewById(R.id.grid);
        catTitle = findViewById(R.id.cat_title);
        status = findViewById(R.id.lib_status);
        search = findViewById(R.id.search);
        sortBtn = findViewById(R.id.lib_sort);
        viewBtn = findViewById(R.id.lib_view);
        sort = Prefs.app(this).getInt("lib_sort_" + kind(), 0);
        if (sort < 0 || sort >= SORTS.length) sort = 0;
        names = Prefs.app(this).getBoolean("lib_names_" + kind(), false);
        span = names ? SPAN_NAMES : SPAN;
        labelButtons();
        sortBtn.setOnClickListener(v -> chooseSort());
        viewBtn.setOnClickListener(v -> toggleView());
        View.OnKeyListener buttonKeys = (v, k, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (k == KeyEvent.KEYCODE_DPAD_UP) {
                search.requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                focusCat();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_LEFT && v == sortBtn) return true;
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT && v == viewBtn) {
                if (!shown.isEmpty()) focusGrid(0);
                return true;
            }
            return false;
        };
        sortBtn.setOnKeyListener(buttonKeys);
        viewBtn.setOnKeyListener(buttonKeys);

        catsRv.setLayoutManager(new LinearLayoutManager(this));
        catsRv.setAdapter(ca);
        catsRv.setItemAnimator(null);
        gridRv.setLayoutManager(new GridLayoutManager(this, span));
        gridRv.setAdapter(pa);
        gridRv.setItemAnimator(null);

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
                h.postDelayed(applySearch, 500);
            }
        });
        search.setOnEditorActionListener((v, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_SEARCH || id == EditorInfo.IME_ACTION_DONE) {
                searchNow();
                return true;
            }
            return false;
        });
        // OK opens the app's own keyboard (English and Arabic); ▼ goes to Sort.
        TvKeyboard.attach(this, search, (v, k, e) -> {
            if (e.getAction() == KeyEvent.ACTION_DOWN && k == KeyEvent.KEYCODE_DPAD_DOWN) {
                sortBtn.requestFocus();
                return true;
            }
            return false;
        }, this::searchNow, true);

        status.setText("Loading " + (isSeries ? "series" : "movies") + "…");
        Vod.library(this, isSeries, (l, err) -> {
            if (isFinishing()) return;
            if (l == null) {
                status.setText("Could not load " + (isSeries ? "series" : "movies") + ":\n" + err);
                return;
            }
            lib = l;
            buildCats();
            showCat(catList.get(0));
            focusCat();
            if (l.problem != null) android.widget.Toast.makeText(this, l.problem, android.widget.Toast.LENGTH_LONG).show();
        });
        Vod.onRefreshed(newer);
    }

    private void searchNow() {
        h.removeCallbacks(applySearch);
        runSearch();
        if (!shown.isEmpty()) focusGrid(0);
    }

    // ------------------------------------------------------------------ sort and view

    private void labelButtons() {
        sortBtn.setText("⇅  " + SORT_SHORT[sort]);
        viewBtn.setText(names ? "☰  Names" : "▦  Pictures");
    }

    private void chooseSort() {
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Sort " + (isSeries ? "series" : "movies"))
                .setSingleChoiceItems(SORTS, sort, (x, i) -> {
                    x.dismiss();
                    if (i == sort) return;
                    sort = i;
                    Prefs.app(this).edit().putInt("lib_sort_" + kind(), i).apply();
                    labelButtons();
                    refill();
                })
                .show();
        d.getListView().setSelection(sort);
    }

    private void toggleView() {
        names = !names;
        Prefs.app(this).edit().putBoolean("lib_names_" + kind(), names).apply();
        span = names ? SPAN_NAMES : SPAN;
        labelButtons();
        gridRv.setLayoutManager(new GridLayoutManager(this, span));
        pa.notifyDataSetChanged();
    }

    /** The list shown again, in the new order. */
    private void refill() {
        if (lib == null) return;
        if (!query.isEmpty()) {
            query = "";
            runSearch();
        } else if (curCat != null) {
            String c = curCat;
            curCat = null;
            showCat(c);
        }
    }

    /** {@code l} in the order chosen with Sort (a copy; {@code l} is left alone). */
    private List<Vod.Item> sorted(List<Vod.Item> l) {
        if (sort == 0 || l.size() < 2) return l;
        ArrayList<Vod.Item> o = new ArrayList<>(l);
        java.util.Comparator<Vod.Item> az = (x, y) -> x.sortName().compareTo(y.sortName());
        switch (sort) {
            case 1:
                o.sort((x, y) -> Long.compare(y.added, x.added));
                break;
            case 2:
                o.sort(az);
                break;
            case 3:
                o.sort(az.reversed());
                break;
            case 4:
                o.sort((x, y) -> {
                    int c = Double.compare(y.rate(), x.rate());
                    return c != 0 ? c : az.compare(x, y);
                });
                break;
            default:
                o.sort((x, y) -> {
                    int c = Integer.compare(y.year(), x.year());
                    return c != 0 ? c : az.compare(x, y);
                });
        }
        return o;
    }

    /** A newer list came in while this one was shown. */
    private void takeNewer() {
        Vod.library(this, isSeries, (l, err) -> {
            if (isFinishing() || l == null || l == lib) return;
            lib = l;
            // Browsing the pictures or searching: nothing moves under the highlight, the new list shows next time.
            if (!query.isEmpty() || gridRv.hasFocus() || search.hasFocus()) return;
            String keep = curCat;
            buildCats();
            curCat = null;
            showCat(catList.contains(keep) ? keep : catList.get(0));
            focusCat();
        });
    }

    @Override
    protected void onPause() {
        TvKeyboard.hideSystem(this);
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (lib != null) {
            // "Continue watching" and progress bars may have changed while a title was playing.
            String keep = curCat;
            boolean had = catList.contains(C_CONTINUE);
            if (had != !continueList().isEmpty()) buildCats();
            if (query.isEmpty() && C_CONTINUE.equals(keep)) {
                curCat = null;
                showCat(catList.contains(keep) ? keep : catList.get(0));
                if (!shown.isEmpty()) focusGrid(0);  // the title just watched moved to the front
            } else {
                // Same list, same place: only the progress bars may differ.
                pa.notifyItemRangeChanged(0, shown.size(), "p");
            }
        }
    }

    private String kind() {
        return isSeries ? GroupEdit.SERIES : GroupEdit.MOVIES;
    }

    /** Every category, before hiding and reordering. */
    private List<String> allCats() {
        List<String> l = new ArrayList<>();
        l.add(C_CONTINUE);
        l.add(C_RECENT);
        l.add(C_ALL);
        l.addAll(lib.cats.keySet());
        return l;
    }

    private void buildCats() {
        catList.clear();
        catList.addAll(GroupEdit.arrange(this, kind(), allCats()));
        if (continueList().isEmpty()) catList.remove(C_CONTINUE);
        catList.add(C_EDIT);
        hid = GroupEdit.hidden(this, kind());
        if (hid.isEmpty()) visAll = lib.all;
        else {
            visAll = new ArrayList<>();
            for (Vod.Item it : lib.all) if (!hid.contains(it.cat)) visAll.add(it);
        }
        ca.notifyDataSetChanged();
    }

    private void editCats() {
        GroupEdit.open(this, kind(), isSeries ? "series categories" : "movie categories", allCats(),
                Collections.singleton(C_ALL), () -> {
                    String keep = curCat;
                    buildCats();
                    curCat = null;
                    showCat(catList.contains(keep) ? keep : catList.get(0));
                    focusCat();
                });
    }

    private List<Vod.Item> visible(List<Vod.Item> l) {
        if (hid.isEmpty()) return l;
        List<Vod.Item> out = new ArrayList<>();
        for (Vod.Item it : l) if (!hid.contains(it.cat)) out.add(it);
        return out;
    }

    private List<Vod.Item> continueList() {
        ArrayList<Vod.Item> l = new ArrayList<>();
        if (lib == null) return l;
        for (String id : Resume.recent(this, isSeries ? "s" : "m")) {
            Vod.Item it = lib.byId.get(id);
            if (it != null) l.add(it);
        }
        return l;
    }

    private List<Vod.Item> itemsFor(String cat) {
        if (C_CONTINUE.equals(cat)) return continueList();
        if (C_RECENT.equals(cat)) return Vod.recentlyAdded(visAll, 200);
        if (C_ALL.equals(cat)) return visAll;
        List<Vod.Item> l = lib.cats.get(cat);
        return l == null ? new ArrayList<>() : l;
    }

    private void showCat(String cat) {
        curCat = cat;
        if (!query.isEmpty()) {
            query = "";
            search.setText("");
        }
        shown = C_CONTINUE.equals(cat) ? itemsFor(cat) : sorted(itemsFor(cat));
        pa.notifyDataSetChanged();
        gridRv.scrollToPosition(0);
        catTitle.setText(cat + "   ·   " + shown.size() + (C_CONTINUE.equals(cat) ? "   ·   ☰ on a title to remove it"
                : sort != 0 ? "   ·   " + SORT_SHORT[sort] : ""));
        status.setText(shown.isEmpty() ? "Nothing here" : "");
        ca.notifyItemRangeChanged(0, catList.size(), "sel");
    }

    private void runSearch() {
        if (lib == null) return;
        String q = search.getText().toString().trim();
        if (q.equals(query)) return;
        query = q;
        if (q.isEmpty()) {
            String c = curCat == null ? catList.get(0) : curCat;
            curCat = null;
            showCat(c);
            return;
        }
        shown = sorted(visible(Vod.search(lib, q)));
        pa.notifyDataSetChanged();
        gridRv.scrollToPosition(0);
        catTitle.setText("Search “" + bidi(q) + "”   ·   " + shown.size() + " found");
        status.setText(shown.isEmpty() ? "No " + (isSeries ? "series" : "movies") + " match “" + bidi(q) + "”" : "");
    }

    private void focusCat() {
        int i = Math.max(0, catList.indexOf(curCat));
        focusPos(catsRv, i);
    }

    private void focusGrid(int pos) {
        focusPos(gridRv, pos);
    }

    private void focusPos(RecyclerView rv, int pos) {
        RecyclerView.Adapter<?> ad = rv.getAdapter();
        if (ad == null || pos < 0 || pos >= ad.getItemCount()) return;
        rv.scrollToPosition(pos);
        focusLater(rv, pos, 8);
    }

    private void focusLater(RecyclerView rv, int pos, int tries) {
        rv.postDelayed(() -> {
            RecyclerView.ViewHolder vh = rv.hasPendingAdapterUpdates() ? null : rv.findViewHolderForAdapterPosition(pos);
            if (vh != null) vh.itemView.requestFocus();
            else if (tries > 0) focusLater(rv, pos, tries - 1);
        }, 40);
    }

    /** ☰ or holding OK on a title. */
    private void titleMenu(Vod.Item it) {
        List<Vod.Item> cont = continueList();
        boolean in = false;
        for (Vod.Item x : cont) in |= x.id.equals(it.id);
        if (!in) {
            open(it);
            return;
        }
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        names.add("▶   Open");
        acts.add(() -> open(it));
        names.add("✗   Remove from Continue watching");
        acts.add(() -> {
            Resume.forget(this, it);
            afterRemoval(it);
        });
        if (cont.size() > 1) {
            names.add("✗   Remove all  (" + cont.size() + ")");
            acts.add(() -> new android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Remove all " + cont.size() + " from Continue watching?")
                    .setMessage("Where you stopped in them is forgotten too.")
                    .setPositiveButton("Remove all", (d, w) -> {
                        for (Vod.Item x : cont) Resume.forget(this, x);
                        afterRemoval(it);
                    })
                    .setNegativeButton("Keep", null)
                    .show().getButton(android.app.AlertDialog.BUTTON_NEGATIVE).requestFocus());
        }
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(it.name)
                .setItems(names.toArray(new String[0]), (d, i) -> acts.get(i).run())
                .show();
    }

    private void afterRemoval(Vod.Item gone) {
        if (!C_CONTINUE.equals(curCat) || !query.isEmpty()) {
            buildCats();
            pa.notifyItemRangeChanged(0, shown.size(), "p");
            return;
        }
        int pos = 0;
        for (int i = 0; i < shown.size(); i++) if (shown.get(i).id.equals(gone.id)) pos = i;
        buildCats();
        curCat = null;
        boolean left = catList.contains(C_CONTINUE);
        showCat(catList.get(0));
        if (left) focusGrid(Math.min(pos, shown.size() - 1));
        else focusCat();
    }

    private void open(Vod.Item it) {
        startActivity(new Intent(this, DetailsActivity.class)
                .putExtra(DetailsActivity.EXTRA_SERIES, it.series)
                .putExtra(DetailsActivity.EXTRA_ID, it.id));
    }

    // ------------------------------------------------------------------ adapters

    private final class CatAdapter extends RecyclerView.Adapter<CatAdapter.VH> {
        final class VH extends RecyclerView.ViewHolder {
            final TextView name, count;
            String c;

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
                if (has && vh.c != null && SystemClock.uptimeMillis() - catKeyAt < 1000) {
                    pendingCat = vh.c;
                    h.removeCallbacks(applyCat);
                    h.postDelayed(applyCat, 300);
                }
            });
            v.setOnClickListener(x -> openCat(vh.c));
            v.setOnKeyListener((x, k, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                catKeyAt = SystemClock.uptimeMillis();
                int p = vh.getBindingAdapterPosition();
                if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    openCat(vh.c);
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_LEFT) return true;
                if (k == KeyEvent.KEYCODE_DPAD_UP && p == 0) {
                    sortBtn.requestFocus();
                    return true;
                }
                return k == KeyEvent.KEYCODE_DPAD_DOWN && p == getItemCount() - 1;
            });
            return vh;
        }

        @Override
        public void onBindViewHolder(@NonNull VH vh, int pos) {
            String c = catList.get(pos);
            vh.c = c;
            vh.name.setText(c);
            vh.count.setText(C_RECENT.equals(c) || C_EDIT.equals(c) ? "" : String.valueOf(itemsFor(c).size()));
            vh.itemView.setActivated(query.isEmpty() && c.equals(curCat));
        }

        @Override
        public int getItemCount() {
            return catList.size();
        }
    }

    private void openCat(String c) {
        h.removeCallbacks(applyCat);
        if (c == null) return;
        if (C_EDIT.equals(c)) {
            editCats();
            return;
        }
        if (!c.equals(curCat) || !query.isEmpty()) showCat(c);
        if (!shown.isEmpty()) focusGrid(0);
    }

    private final class PosterAdapter extends RecyclerView.Adapter<PosterAdapter.VH> {
        final class VH extends RecyclerView.ViewHolder {
            final ImageView img;
            final TextView name, rating, fallback;
            final ProgressBar prog;
            Vod.Item it;

            VH(View v) {
                super(v);
                img = v.findViewById(R.id.p_img);  // null in the Names view
                name = v.findViewById(R.id.p_name);
                rating = v.findViewById(R.id.p_rating);
                fallback = v.findViewById(R.id.p_fallback);
                prog = v.findViewById(R.id.p_prog);
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            View v = getLayoutInflater().inflate(type == 1 ? R.layout.item_title : R.layout.item_poster, parent, false);
            VH vh = new VH(v);
            v.setOnFocusChangeListener((x, has) -> {
                if (vh.img != null) x.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f).setDuration(120).start();
                if (has && vh.it != null) catTitle.setText(titleLine(vh.it));
            });
            v.setOnClickListener(x -> {
                if (vh.it != null) open(vh.it);
            });
            v.setOnLongClickListener(x -> {
                if (vh.it != null) titleMenu(vh.it);
                return true;
            });
            v.setOnKeyListener((x, k, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                int p = vh.getBindingAdapterPosition();
                if (k == KeyEvent.KEYCODE_MENU) {
                    if (e.getRepeatCount() == 0 && vh.it != null) titleMenu(vh.it);
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_LEFT && p % span == 0) {
                    focusCat();
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_UP && p < span) {
                    search.requestFocus();
                    return true;
                }
                return false;
            });
            return vh;
        }

        @Override
        public int getItemViewType(int pos) {
            return names ? 1 : 0;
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
            Vod.Item it = shown.get(pos);
            if (full || vh.it != it) {
                vh.it = it;
                vh.name.setText(it.name);
                vh.rating.setText(it.rating.isEmpty() ? "" : "★ " + it.rating);
                vh.rating.setVisibility(it.rating.isEmpty() ? View.GONE : View.VISIBLE);
                if (vh.img == null) {
                    // Names view: no picture.
                } else if (it.poster.isEmpty()) {
                    vh.fallback.setText(it.name);
                    vh.fallback.setVisibility(View.VISIBLE);
                    Glide.with(LibraryActivity.this).clear(vh.img);
                    vh.img.setImageDrawable(null);
                } else {
                    vh.fallback.setText(it.name);
                    float d = getResources().getDisplayMetrics().density;
                    Poster.load(Glide.with(LibraryActivity.this), it.poster, Poster.GRID, (int) (126 * d), (int) (188 * d), vh.img, vh.fallback);
                }
            }
            int prog = isSeries ? 0 : Resume.progress(LibraryActivity.this, it.key());
            vh.prog.setVisibility(prog > 0 ? View.VISIBLE : View.GONE);
            vh.prog.setProgress(prog);
        }

        @Override
        public int getItemCount() {
            return shown.size();
        }
    }

    /** Arabic (or any) text kept in one piece inside an English line, so the words do not swap places. */
    private static String bidi(String s) {
        return android.text.BidiFormatter.getInstance().unicodeWrap(s);
    }

    private String titleLine(Vod.Item it) {
        if (query.isEmpty() && C_CONTINUE.equals(curCat)) return bidi(it.name) + "   ·   ☰ to remove";
        String where = query.isEmpty() ? bidi(curCat) : "Search “" + bidi(query) + "”";
        if (Providers.combined(this)) where += "   ·   " + Providers.name(this, Providers.owner(it.id));
        return where + "   ·   " + bidi(it.name);
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        Vod.offRefreshed(newer);
        super.onDestroy();
    }
}

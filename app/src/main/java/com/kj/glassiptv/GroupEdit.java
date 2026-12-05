package com.kj.glassiptv;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Hiding and reordering the groups of the channel list and the categories of Movies and Series.
 * Kept per provider ("live", "movies", "series"), by name, so a reload keeps them.
 */
final class GroupEdit {
    static final String LIVE = "live", MOVIES = "movies", SERIES = "series";

    private GroupEdit() {}

    private static SharedPreferences sp(Context c) {
        return Prefs.get(c);
    }

    private static List<String> load(Context c, String key) {
        ArrayList<String> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(c).getString(key, "[]"));
            for (int i = 0; i < a.length(); i++) l.add(a.getString(i));
        } catch (Exception ignored) {
            // nothing saved
        }
        return l;
    }

    private static void save(Context c, String key, Collection<String> l) {
        sp(c).edit().putString(key, new JSONArray(l).toString()).apply();
    }

    static Set<String> hidden(Context c, String kind) {
        return new HashSet<>(load(c, "hidden_" + kind));
    }

    /** {@code all} in the saved order; ones never ordered stay after the one they follow now. */
    static List<String> ordered(Context c, String kind, List<String> all) {
        List<String> saved = load(c, "order_" + kind);
        Set<String> have = new HashSet<>(all);
        ArrayList<String> out = new ArrayList<>();
        for (String s : saved) if (have.contains(s) && !out.contains(s)) out.add(s);
        Set<String> placed = new HashSet<>(out);
        for (int i = 0; i < all.size(); i++) {
            String g = all.get(i);
            if (placed.contains(g)) continue;
            int at = 0;
            for (int j = i - 1; j >= 0; j--) {
                int k = out.indexOf(all.get(j));
                if (k >= 0) {
                    at = k + 1;
                    break;
                }
            }
            out.add(at, g);
            placed.add(g);
        }
        return out;
    }

    /** What the list shows: saved order, hidden ones left out. */
    static List<String> arrange(Context c, String kind, List<String> all) {
        List<String> l = ordered(c, kind, all);
        l.removeAll(hidden(c, kind));
        return l;
    }

    /**
     * The editor: OK shows or hides a row, ▶ picks it up, ▲▼ move it, OK / ◀ / ▶ put it down.
     * {@code locked} rows can move but are always shown. {@code done} runs when it closes.
     */
    static void open(Activity a, String kind, String what, List<String> all, Set<String> locked, Runnable done) {
        new Editor(a, kind, what, all, locked, done).show();
    }

    private static final class Editor {
        private static final String RESET = "↺   Original order, show all";
        final Activity a;
        final String kind, what;
        final List<String> rows;
        final Set<String> hid, locked;
        final Runnable done;
        final Dialog d;
        final RecyclerView rv;
        final TextView hint;
        final Adapter ad = new Adapter();
        int moving = -1;

        Editor(Activity a, String kind, String what, List<String> all, Set<String> locked, Runnable done) {
            this.a = a;
            this.kind = kind;
            this.what = what;
            this.locked = locked;
            this.done = done;
            rows = ordered(a, kind, all);
            hid = hidden(a, kind);
            hid.retainAll(rows);

            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            int p = dp(20);
            box.setPadding(p, p, p, dp(12));
            box.setBackgroundColor(0xF2141821);
            TextView title = new TextView(a);
            title.setText("Hide & reorder " + what);
            title.setTextColor(Color.WHITE);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            box.addView(title);
            hint = new TextView(a);
            hint.setTextColor(0xFFB8C0CC);
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            hint.setPadding(0, dp(6), 0, dp(12));
            box.addView(hint);
            rv = new RecyclerView(a);
            rv.setLayoutManager(new LinearLayoutManager(a));
            rv.setItemAnimator(null);
            rv.setAdapter(ad);
            box.addView(rv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            setHint();

            d = new Dialog(a, android.R.style.Theme_Material_Dialog_NoActionBar);
            d.requestWindowFeature(Window.FEATURE_NO_TITLE);
            d.setContentView(box);
            d.setOnDismissListener(x -> {
                if (done != null) done.run();
            });
            d.setOnKeyListener((x, k, e) -> {
                // ◀ / BACK while a row is picked up only puts it down.
                if (moving >= 0 && k == KeyEvent.KEYCODE_BACK) {
                    if (e.getAction() == KeyEvent.ACTION_UP) drop();
                    return true;
                }
                return false;
            });
        }

        void show() {
            d.show();
            Window w = d.getWindow();
            if (w != null) {
                DisplayMetrics m = a.getResources().getDisplayMetrics();
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setLayout((int) (m.widthPixels * 0.5f), (int) (m.heightPixels * 0.9f));
            }
            focus(0);
        }

        int dp(int v) {
            return Math.round(v * a.getResources().getDisplayMetrics().density);
        }

        void setHint() {
            int shown = rows.size() - hid.size();
            hint.setText(moving >= 0
                    ? "▲ ▼  move   ·   OK  put it here"
                    : "OK  show / hide   ·   ▶  pick up to move   ·   BACK  done\n" + shown + " of " + rows.size() + " shown");
        }

        void focus(int pos) {
            if (pos < 0 || pos >= ad.getItemCount()) return;
            rv.scrollToPosition(pos);
            rv.post(() -> {
                RecyclerView.ViewHolder vh = rv.findViewHolderForAdapterPosition(pos);
                if (vh != null) vh.itemView.requestFocus();
                else rv.postDelayed(() -> {
                    RecyclerView.ViewHolder v2 = rv.findViewHolderForAdapterPosition(pos);
                    if (v2 != null) v2.itemView.requestFocus();
                }, 60);
            });
        }

        void saveAll() {
            save(a, "order_" + kind, rows);
            save(a, "hidden_" + kind, hid);
            setHint();
        }

        void toggle(int pos) {
            String g = rows.get(pos);
            if (locked.contains(g)) {
                android.widget.Toast.makeText(a, g + " is always shown", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            if (!hid.remove(g)) hid.add(g);
            saveAll();
            ad.notifyItemChanged(pos);
        }

        void pick(int pos) {
            moving = pos;
            setHint();
            ad.notifyItemChanged(pos);
        }

        void drop() {
            int was = moving;
            moving = -1;
            setHint();
            if (was >= 0) {
                ad.notifyItemChanged(was);
                focus(was);
            }
        }

        void move(int dir) {
            int to = moving + dir;
            if (to < 0 || to >= rows.size()) return;
            rows.add(to, rows.remove(moving));
            int from = moving;
            moving = to;
            saveAll();
            ad.notifyItemChanged(from);
            ad.notifyItemChanged(to);
            focus(to);
        }

        void reset() {
            new android.app.AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Put " + what + " back in the provider's order and show them all?")
                    .setPositiveButton("Reset", (x, w) -> {
                        sp(a).edit().remove("order_" + kind).remove("hidden_" + kind).apply();
                        d.dismiss();
                    })
                    .setNegativeButton("Cancel", null)
                    .show().getButton(android.app.AlertDialog.BUTTON_NEGATIVE).requestFocus();
        }

        final class Adapter extends RecyclerView.Adapter<Adapter.VH> {
            final class VH extends RecyclerView.ViewHolder {
                final TextView name, state;

                VH(View v) {
                    super(v);
                    name = v.findViewById(R.id.g_name);
                    state = v.findViewById(R.id.g_count);
                }
            }

            @NonNull
            @Override
            public VH onCreateViewHolder(@NonNull ViewGroup parent, int type) {
                View v = a.getLayoutInflater().inflate(R.layout.item_group, parent, false);
                VH vh = new VH(v);
                v.setOnKeyListener((x, k, e) -> {
                    if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                    int p = vh.getBindingAdapterPosition();
                    if (p < 0) return true;
                    boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
                    if (p >= rows.size()) {  // the reset row
                        if (ok && e.getRepeatCount() == 0) reset();
                        if (k == KeyEvent.KEYCODE_DPAD_DOWN && e.getRepeatCount() == 0) focus(0);  // round to the top
                        return ok || k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT;
                    }
                    if (moving >= 0) {
                        if (k == KeyEvent.KEYCODE_DPAD_UP) move(-1);
                        else if (k == KeyEvent.KEYCODE_DPAD_DOWN) move(1);
                        else if ((ok || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) && e.getRepeatCount() == 0) drop();
                        return k != KeyEvent.KEYCODE_BACK;
                    }
                    if (ok) {
                        if (e.getRepeatCount() == 0) toggle(p);
                        return true;
                    }
                    if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        if (e.getRepeatCount() == 0) pick(p);
                        return true;
                    }
                    if (k == KeyEvent.KEYCODE_DPAD_LEFT) return true;
                    if (k == KeyEvent.KEYCODE_DPAD_UP && p == 0) {  // round to the bottom (reset)
                        if (e.getRepeatCount() == 0) focus(rows.size());
                        return true;
                    }
                    return false;
                });
                return vh;
            }

            @Override
            public void onBindViewHolder(@NonNull VH vh, int pos) {
                if (pos >= rows.size()) {
                    vh.name.setText(RESET);
                    vh.state.setText("");
                    vh.itemView.setAlpha(1f);
                    vh.itemView.setActivated(false);
                    return;
                }
                String g = rows.get(pos);
                boolean off = hid.contains(g), mv = pos == moving;
                vh.name.setText((mv ? "⇅   " : "") + g);
                vh.state.setText(mv ? "moving" : off ? "hidden" : locked.contains(g) ? "always shown" : "shown");
                vh.itemView.setAlpha(off && !mv ? 0.45f : 1f);
                vh.itemView.setActivated(mv);
            }

            @Override
            public int getItemCount() {
                return rows.size() + 1;
            }
        }
    }
}

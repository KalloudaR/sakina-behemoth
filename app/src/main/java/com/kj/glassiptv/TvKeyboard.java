package com.kj.glassiptv;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * An on-screen keyboard for the remote, in English and Arabic (the Fire TV keyboard has no Arabic).
 * It types into a search box while the results behind it update.
 */
final class TvKeyboard {
    private static final String LANG = "kb_arabic";
    private static final String[][] EN = {
            {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "'"},
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "-"},
            {"a", "s", "d", "f", "g", "h", "j", "k", "l", ":", "&"},
            {"z", "x", "c", "v", "b", "n", "m", ",", ".", "!", "?"},
    };
    private static final String[][] AR = {
            {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "ء"},
            {"ض", "ص", "ث", "ق", "ف", "غ", "ع", "ه", "خ", "ح", "ج"},
            {"ش", "س", "ي", "ب", "ل", "ا", "ت", "ن", "م", "ك", "ط"},
            {"ذ", "ئ", "ؤ", "ر", "ى", "ة", "و", "ز", "ظ", "د", "أ"},
    };

    private TvKeyboard() {}

    static boolean isOk(int k) {
        return k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    /**
     * OK on {@code box} opens this keyboard instead of the system one. Other keys go to {@code more}.
     * {@code done} runs after "Search".
     */
    static void attach(Activity a, EditText box, View.OnKeyListener more, Runnable done) {
        attach(a, box, more, done, false);
    }

    /** With {@code save}, the keyboard has a "★ Save" key that keeps the search (see {@link SavedSearch}). */
    static void attach(Activity a, EditText box, View.OnKeyListener more, Runnable done, boolean save) {
        box.setShowSoftInputOnFocus(false);
        box.setOnClickListener(v -> show(a, box, done, save));
        box.setOnKeyListener((v, k, e) -> {
            if (isOk(k)) {
                // Opened on the press, so the release that follows lands in the keyboard and does nothing.
                if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) show(a, box, done, save);
                return true;
            }
            return more != null && more.onKey(v, k, e);
        });
    }

    /** Closes the Fire TV keyboard if it is up (leaving a search screen, or back on the player). */
    static void hideSystem(Activity a) {
        View v = a.getCurrentFocus();
        if (v == null) v = a.getWindow().getDecorView();
        InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
    }

    private static Dialog up;

    /** Is the keyboard on screen? */
    static boolean showing() {
        return up != null && up.isShowing();
    }

    static void show(Activity a, EditText box, Runnable done, boolean save) {
        if (a.isFinishing()) return;
        Board b = new Board(a, box, done, save);
        up = b.d;
        b.d.setOnDismissListener(x -> {
            if (up == b.d) up = null;
        });
        b.d.show();
    }

    private static final class Board {
        final Activity a;
        final EditText box;
        final Runnable done;
        final Dialog d;
        final TextView preview;
        final List<TextView> letters = new ArrayList<>();
        final TextView lang;
        boolean arabic;

        Board(Activity a, EditText box, Runnable done, boolean save) {
            this.a = a;
            this.box = box;
            this.done = done;
            arabic = Prefs.app(a).getBoolean(LANG, false);

            LinearLayout root = new LinearLayout(a);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(dp(14), dp(12), dp(14), dp(12));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xF2141821);
            bg.setCornerRadius(dp(16));
            root.setBackground(bg);

            preview = new TextView(a);
            preview.setTextColor(Color.WHITE);
            preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            preview.setSingleLine(true);
            preview.setPadding(dp(6), 0, dp(6), dp(2));
            root.addView(preview);
            TextView hint = new TextView(a);
            hint.setText("◀◀  delete    ▶▶  space    ▶❚❚  search    hold ⌫  clear all    BACK  close");
            hint.setTextColor(0xFF8C96A6);
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            hint.setPadding(dp(6), 0, dp(6), dp(8));
            root.addView(hint);

            for (int r = 0; r < EN.length; r++) {
                LinearLayout row = row(root);
                for (int c = 0; c < EN[r].length; c++) {
                    final int rr = r, cc = c;
                    TextView k = key(row, "", 1, v -> type((arabic ? AR : EN)[rr][cc]));
                    letters.add(k);
                }
            }
            LinearLayout row = row(root);
            key(row, "␣  Space", 3, v -> type(" "));
            TextView del = key(row, "⌫", 2, v -> delete());
            del.setOnLongClickListener(v -> {
                box.setText("");
                update();
                return true;
            });
            lang = key(row, "", 2, v -> {
                arabic = !arabic;
                Prefs.app(a).edit().putBoolean(LANG, arabic).apply();
                label();
            });
            key(row, "⌨  Fire TV", 2, v -> system());
            if (save) key(row, "★  Save", 2, v -> SavedSearch.save(a, box.getText().toString()));
            key(row, "✓  Search", 2, v -> finish());
            label();
            update();

            d = new Dialog(a, android.R.style.Theme_Material_Dialog_NoActionBar);
            d.requestWindowFeature(Window.FEATURE_NO_TITLE);
            d.setContentView(root);
            d.setOnKeyListener((x, k, e) -> {
                boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
                switch (k) {
                    case KeyEvent.KEYCODE_MEDIA_REWIND:
                    case KeyEvent.KEYCODE_DEL:
                        if (down) delete();
                        return true;
                    case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                        if (down) type(" ");
                        return true;
                    case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    case KeyEvent.KEYCODE_MEDIA_PLAY:
                    case KeyEvent.KEYCODE_SEARCH:
                        if (down && e.getRepeatCount() == 0) finish();
                        return true;
                    default:
                        return false;
                }
            });
            Window w = d.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                w.setGravity(Gravity.BOTTOM | Gravity.START);
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.x = dp(12);
                lp.y = dp(12);
                lp.width = dp(560);
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
                w.setAttributes(lp);
            }
            d.setOnShowListener(x -> letters.get(EN[0].length).requestFocus());  // starts on "q" / "ض"
        }

        int dp(int v) {
            return Math.round(v * a.getResources().getDisplayMetrics().density);
        }

        LinearLayout row(LinearLayout root) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            root.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)));
            return row;
        }

        TextView key(LinearLayout row, String text, int width, View.OnClickListener click) {
            TextView k = new TextView(a);
            k.setText(text);
            k.setGravity(Gravity.CENTER);
            k.setTextColor(Color.WHITE);
            k.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            k.setSingleLine(true);
            k.setFocusable(true);
            k.setClickable(true);
            k.setOnClickListener(click);
            StateListDrawable s = new StateListDrawable();
            s.addState(new int[]{android.R.attr.state_focused}, round(accent()));
            s.addState(new int[0], round(0x26FFFFFF));
            k.setBackground(s);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, width);
            int m = dp(2);
            lp.setMargins(m, m, m, m);
            row.addView(k, lp);
            return k;
        }

        GradientDrawable round(int color) {
            GradientDrawable g = new GradientDrawable();
            g.setColor(color);
            g.setCornerRadius(dp(8));
            return g;
        }

        int accent() {
            TypedValue tv = new TypedValue();
            return a.getTheme().resolveAttribute(R.attr.skAccent, tv, true) ? tv.data : 0xFF3D7BFF;
        }

        /** The letter keys and the language key for the language chosen. */
        void label() {
            String[][] keys = arabic ? AR : EN;
            int i = 0;
            for (String[] r : keys) for (String s : r) letters.get(i++).setText(s);
            lang.setText(arabic ? "ABC" : "عربي");
        }

        void type(String s) {
            String t = box.getText().toString();
            if (s.equals(" ") && (t.isEmpty() || t.endsWith(" "))) return;
            box.append(s);
            update();
        }

        void delete() {
            String t = box.getText().toString();
            if (t.isEmpty()) return;
            box.setText(t.substring(0, t.offsetByCodePoints(t.length(), -1)));
            update();
        }

        void update() {
            box.setSelection(box.length());
            CharSequence t = box.getText();
            preview.setText(t.length() == 0 ? "Type to search" : t + "▏");
            preview.setTextColor(t.length() == 0 ? 0xFF5C6677 : Color.WHITE);
        }

        void finish() {
            d.dismiss();
            if (done != null) done.run();
        }

        /** The Fire TV keyboard instead, for its voice typing or a phone. */
        void system() {
            d.dismiss();
            box.requestFocus();
            box.postDelayed(() -> {
                InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
                // Not SHOW_FORCED: a forced Fire TV keyboard stays up on every screen and takes every key.
                if (imm != null) imm.showSoftInput(box, 0);
            }, 150);
        }
    }
}

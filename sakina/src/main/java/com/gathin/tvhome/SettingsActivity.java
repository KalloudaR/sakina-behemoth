package com.gathin.tvhome;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

public class SettingsActivity extends Activity {
    private LinearLayout list;
    private int focusRow;

    @Override
    protected void attachBaseContext(Context base) { super.attachBaseContext(Ui.localized(base)); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b != null) focusRow = b.getInt("row");
        FrameLayout root = Ui.page(this, true);
        ScrollView s = new ScrollView(this);
        root.addView(s, new FrameLayout.LayoutParams(-1, -1));
        list = Ui.row(this, true);
        list.setPadding(Ui.dp(this, 150), Ui.dp(this, 26), Ui.dp(this, 150), Ui.dp(this, 26));
        s.addView(list, new FrameLayout.LayoutParams(-1, -2));
        draw();
    }

    @Override
    protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putInt("row", focusRow);
    }

    private SharedPreferences p() { return Prefs.of(this); }

    private void draw() {
        list.removeAllViews();
        TextView title = Ui.text(this, T.SETTINGS.in(this), 26, Ui.WHITE);
        title.setPadding(0, 0, 0, Ui.dp(this, 12));
        list.addView(title);
        row(T.LANGUAGE, Prefs.arabic(this) ? "العربية" : "English", () -> {
            p().edit().putString("lang", Prefs.arabic(this) ? "en" : "ar").apply();
            recreate();
        });
        String city = Prefs.city(this);
        row(T.LOCATION, Prefs.auto(this) ? T.AUTOMATIC.in(this) + (city.isEmpty() ? "" : " · " + city) : city, this::location);
        row(T.UNIT, unitName(p().getString("unit", "auto")), () -> {
            String u = p().getString("unit", "auto");
            p().edit().putString("unit", "auto".equals(u) ? "f" : "f".equals(u) ? "c" : "auto").apply();
            draw();
        });
        row(T.METHOD, methodName(), this::method);
        row(T.ASR, (p().getBoolean("hanafi", false) ? T.ASR_HANAFI : T.ASR_STD).in(this), () -> flip("hanafi", false));
        row(T.ADHAN, onOff(Adhan.on(this)), () -> flip("adhan", true));
        row(T.REMIND, onOff(Adhan.remind(this)), () -> flip("remind", true));
        row(T.TEST_ADHAN, "", () -> startActivity(new Intent(this, AdhanActivity.class)));
        row(T.TEST_REMIND, "", () -> startActivity(new Intent(this, AdhanActivity.class).putExtra("remind", true)
                .putExtra("at", System.currentTimeMillis() + Adhan.REMIND_MS)));
        row(T.VERSE, onOff(p().getBoolean("verse", true)), () -> flip("verse", true));
        row(T.HIDE, onOff(p().getBoolean("hide", true)), () -> flip("hide", true));
        row(T.IDLE_WEATHER, onOff(p().getBoolean("idle_weather", true)), () -> flip("idle_weather", true));
        row(T.IDLE_STOCKS, onOff(Market.on(this, false)), () -> market(false));
        if (Market.on(this, false)) row(T.STOCK_LIST, names(false), () -> symbols(false));
        row(T.IDLE_CRYPTO, onOff(Market.on(this, true)), () -> market(true));
        if (Market.on(this, true)) row(T.CRYPTO_LIST, names(true), () -> symbols(true));
        String news = News.name(this);
        row(T.IDLE_NEWS, news == null ? onOff(false) : news, () -> {
            News.next(this);
            draw();
        });
        row(T.AWAKE, onOff(p().getBoolean("awake", true)), () -> {
            flip("awake", true);
            Ui.awake(this);
        });
        row(T.UPDATES, Update.num(Update.have(this)), () -> Update.check(this, true, Prefs.arabic(this)));
        TextView credit = Ui.text(this, T.PHOTO.in(this) + ": Wajahat Mahmood, CC BY-SA 2.0, Wikimedia Commons", 11, 0x99FFFFFF);
        credit.setPadding(0, Ui.dp(this, 8), 0, 0);
        list.addView(credit);
        list.getChildAt(focusRow + 1).requestFocus();
    }

    private void row(T name, String value, Runnable action) {
        LinearLayout r = Ui.row(this, false);
        r.setFocusable(true);
        r.setBackground(Ui.focusable(this, 14));
        r.setPadding(Ui.dp(this, 20), Ui.dp(this, 11), Ui.dp(this, 20), Ui.dp(this, 11));
        r.addView(Ui.text(this, name.in(this), 16, Ui.WHITE), new LinearLayout.LayoutParams(0, -2, 1));
        r.addView(Ui.text(this, value, 15, Ui.GOLD));
        int index = list.getChildCount() - 1;
        r.setOnClickListener(v -> {
            focusRow = index;
            action.run();
        });
        LinearLayout.LayoutParams lp = Ui.lp(-1, -2);
        lp.bottomMargin = Ui.dp(this, 6);
        list.addView(r, lp);
    }

    private String onOff(boolean on) { return (on ? T.ON : T.OFF).in(this); }

    private void flip(String key, boolean def) {
        p().edit().putBoolean(key, !p().getBoolean(key, def)).apply();
        Adhan.schedule(this);
        draw();
    }

    private void market(boolean crypto) {
        flip(crypto ? "crypto" : "stocks", false);
        if (Market.on(this, crypto)) Market.refresh(this, true, () -> {});
    }

    private String names(boolean crypto) {
        List<String> out = new ArrayList<>();
        for (String s : Market.list(this, crypto)) out.add(Market.name(this, s));
        String t = String.join(Prefs.arabic(this) ? "، " : ", ", out);
        return t.length() > 46 ? t.substring(0, 45) + "…" : t;
    }

    private void symbols(boolean crypto) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setTextDirection(android.view.View.TEXT_DIRECTION_LTR);
        e.setText(Market.typed(Market.list(this, crypto)));
        e.setSelection(e.length());
        new AlertDialog.Builder(this).setTitle((crypto ? T.CRYPTO_LIST : T.STOCK_LIST).in(this)).setMessage(T.LIST_HINT.in(this)).setView(e)
                .setPositiveButton(T.SAVE.in(this), (d, w) -> {
                    String k = crypto ? "crypto" : "stocks";
                    List<String> l = Market.parse(e.getText().toString(), crypto);
                    p().edit().putString(k + "_list", Market.typed(l)).remove(k + "_data").remove(k + "_at").apply();
                    draw();
                    Market.refresh(this, true, () -> missing(crypto, l));
                })
                .setNegativeButton(T.CANCEL.in(this), null).show();
    }

    /** Says which symbols nobody knows; stays quiet when no price came at all (no internet). */
    private void missing(boolean crypto, List<String> l) {
        if (isDestroyed() || !l.equals(Market.list(this, crypto))) return;
        List<String> none = new ArrayList<>(l);
        for (Market.Quote q : Market.quotes(this, crypto)) none.remove(q.symbol);
        if (none.isEmpty() || none.size() == l.size()) return;
        Toast.makeText(this, String.format(java.util.Locale.ROOT, T.NO_PRICE.in(this), Market.typed(none)), Toast.LENGTH_LONG).show();
    }

    private String unitName(String u) {
        return "f".equals(u) ? "°F" : "c".equals(u) ? "°C" : T.AUTOMATIC.in(this) + (Prefs.fahrenheit(this) ? " · " + Ui.ltr("°F") : " · " + Ui.ltr("°C"));
    }

    private String methodName() {
        String id = p().getString("method", "auto");
        String n = (String) Prayer.method(id, Adhan.methodCountry(this))[Prefs.arabic(this) ? 4 : 3];
        return "auto".equals(id) ? T.AUTOMATIC.in(this) + " · " + n : n;
    }

    private void method() {
        String[] names = new String[Prayer.METHODS.length + 1];
        names[0] = T.AUTOMATIC.in(this);
        int sel = 0;
        for (int i = 0; i < Prayer.METHODS.length; i++) {
            names[i + 1] = (String) Prayer.METHODS[i][Prefs.arabic(this) ? 4 : 3];
            if (Prayer.METHODS[i][0].equals(p().getString("method", "auto"))) sel = i + 1;
        }
        new AlertDialog.Builder(this).setTitle(T.METHOD.in(this)).setSingleChoiceItems(names, sel, (d, w) -> {
            p().edit().putString("method", w == 0 ? "auto" : (String) Prayer.METHODS[w - 1][0]).apply();
            d.dismiss();
            Adhan.schedule(this);
            draw();
        }).show();
    }

    private void location() {
        new AlertDialog.Builder(this).setTitle(T.LOCATION.in(this))
                .setItems(new String[]{T.AUTO_NET.in(this), T.ENTER_CITY.in(this)}, (d, w) -> {
                    if (w == 0) {
                        p().edit().putBoolean("auto", true).remove("placed").apply();
                        Data.refresh(this, () -> { if (!isDestroyed()) draw(); });
                    } else {
                        ask();
                    }
                }).show();
    }

    private void ask() {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this).setTitle(T.ENTER_CITY.in(this)).setView(e)
                .setPositiveButton(T.SEARCH.in(this), (d, w) -> find(e.getText().toString().trim()))
                .setNegativeButton(T.CANCEL.in(this), null).show();
    }

    private void find(String text) {
        if (text.isEmpty()) return;
        new Thread(() -> {
            List<Geo.Place> found = new ArrayList<>();
            boolean offline = false;
            try {
                found.addAll(Geo.search(text));
            } catch (Exception e) {
                offline = true;
            }
            boolean off = offline;
            runOnUiThread(() -> { if (!isDestroyed()) choose(found, off); });
        }).start();
    }

    private void choose(List<Geo.Place> found, boolean offline) {
        if (found.isEmpty()) {
            Toast.makeText(this, (offline ? T.OFFLINE : T.NOT_FOUND).in(this), Toast.LENGTH_LONG).show();
            return;
        }
        String[] names = new String[found.size()];
        for (int i = 0; i < names.length; i++) names[i] = found.get(i).en + "  –  " + found.get(i).region;
        new AlertDialog.Builder(this).setTitle(T.LOCATION.in(this)).setItems(names, (d, w) -> {
            Geo.save(this, found.get(w), false);
            Adhan.schedule(this);
            draw();
            Data.refresh(this, () -> { if (!isDestroyed()) draw(); });
        }).show();
    }
}

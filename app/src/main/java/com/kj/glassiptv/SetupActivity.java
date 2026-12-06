package com.kj.glassiptv;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.Map;

public class SetupActivity extends Activity implements Repo.Listener {
    private EditText server, user, pass, m3u, epg, ua, shift;
    private Button bX, bM, bTs, bHls, save;
    private TextView status, hint, account;
    private View xtBox, m3uBox, fmtRow;
    private String type, fmt;
    private Repo repo;
    private SharedPreferences sp;
    /** The provider being edited (also when the combined view is on). */
    private String prov;
    static final String EXTRA_PROVIDER = "provider";
    private SetupServer web;
    private boolean waiting;
    private SetupServer.Reply pending;

    @Override
    protected void onCreate(Bundle b) {
        Skin.apply(this);
        super.onCreate(b);
        setContentView(R.layout.activity_setup);
        repo = Repo.get(this);
        prov = getIntent().getStringExtra(EXTRA_PROVIDER);
        if (prov == null || !Providers.combined(this)) prov = Providers.combined(this) && !Providers.activeIds(this).isEmpty()
                ? Providers.activeIds(this).get(0) : Providers.combined(this) ? Providers.FIRST : Providers.active(this);
        sp = Providers.prefs(this, prov);

        server = findViewById(R.id.server);
        user = findViewById(R.id.user);
        pass = findViewById(R.id.pass);
        m3u = findViewById(R.id.m3u);
        epg = findViewById(R.id.epg);
        ua = findViewById(R.id.ua);
        shift = findViewById(R.id.shift);
        bX = findViewById(R.id.b_xtream);
        bM = findViewById(R.id.b_m3u);
        bTs = findViewById(R.id.b_ts);
        bHls = findViewById(R.id.b_hls);
        save = findViewById(R.id.save);
        status = findViewById(R.id.setup_status);
        hint = findViewById(R.id.web_hint);
        account = findViewById(R.id.account);
        xtBox = findViewById(R.id.xt_box);
        m3uBox = findViewById(R.id.m3u_box);
        fmtRow = findViewById(R.id.fmt_row);

        type = sp.getString(Prefs.TYPE, "xtream");
        fmt = sp.getString(Prefs.FORMAT, "ts");
        server.setText(sp.getString(Prefs.SERVER, ""));
        user.setText(sp.getString(Prefs.USER, ""));
        pass.setText(sp.getString(Prefs.PASS, ""));
        m3u.setText(sp.getString(Prefs.M3U, ""));
        epg.setText(sp.getString(Prefs.EPG, ""));
        ua.setText(sp.getString(Prefs.UA, Prefs.DEFAULT_UA));
        shift.setText(String.valueOf(sp.getInt(Prefs.SHIFT, 0)));
        String acct = sp.getString(Prefs.ACCOUNT, "");
        account.setText(acct.isEmpty() ? "" : "Account: " + acct);
        account.setVisibility(acct.isEmpty() ? View.GONE : View.VISIBLE);

        bX.setOnClickListener(v -> {
            type = "xtream";
            updateType();
        });
        bM.setOnClickListener(v -> {
            type = "m3u";
            updateType();
        });
        bTs.setOnClickListener(v -> {
            fmt = "ts";
            updateType();
        });
        bHls.setOnClickListener(v -> {
            fmt = "m3u8";
            updateType();
        });
        findViewById(R.id.b_free).setOnClickListener(v -> FreeChannels.pick(this, (url, guide) -> {
            type = "m3u";
            m3u.setText(url);
            epg.setText(guide);
            updateType();
            save();
        }));
        save.setOnClickListener(v -> save());
        updateType();

        repo.addListener(this);
        int nProv = Providers.count(this);
        TextView title = findViewById(R.id.setup_title);
        if (title != null && nProv > 1) title.setText("Behemoth  ·  Provider: " + Providers.name(this, prov));
        web = new SetupServer(sp, Prefs.app(this), new SetupServer.Callback() {
            @Override
            public void onSubmit(Map<String, String> form, SetupServer.Reply r) {
                onWeb(form, r);
            }

            @Override
            public void onUpload(File playlist, long bytes, SetupServer.Reply r) {
                reply(false, "Replaced by a newer submission.");
                pending = r;
                type = "m3u";
                m3u.setText(PlaylistLoader.FILE_PREFIX + playlist.getAbsolutePath());
                updateType();
                save();
            }
        }).uploadsTo(getFilesDir(), Providers.fileName(prov, "playlist.m3u"))
                .label(nProv > 1 ? Providers.name(this, prov) + "  (provider " + (indexOfActive() + 1) + " of " + nProv + ")" : "");
        web.start();
        String ip = SetupServer.ip();
        hint.setText(ip == null
                ? "Typing with the remote is slow – the Fire TV phone app has a keyboard."
                : "Easier: on your phone or computer (same Wi-Fi) open   http://" + ip + ":" + SetupServer.PORT
                + "   to fill in the form or upload an M3U file.");
        bX.requestFocus();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        String p = i.getStringExtra(EXTRA_PROVIDER);
        if (p == null || p.equals(prov) || waiting) return;
        setIntent(i);
        recreate();
    }

    @Override
    protected void onDestroy() {
        if (waiting) reply(false, "The settings screen on the TV was closed before loading finished – open Behemoth and try again.");
        web.stop();
        repo.removeListener(this);
        super.onDestroy();
    }

    private void updateType() {
        boolean xt = !"m3u".equals(type);
        xtBox.setVisibility(xt ? View.VISIBLE : View.GONE);
        fmtRow.setVisibility(xt ? View.VISIBLE : View.GONE);
        m3uBox.setVisibility(xt ? View.GONE : View.VISIBLE);
        bX.setSelected(xt);
        bM.setSelected(!xt);
        bTs.setSelected(!"m3u8".equals(fmt));
        bHls.setSelected("m3u8".equals(fmt));
    }

    /** Answer the phone that is waiting on the current submission, if any. */
    private void reply(boolean ok, String msg) {
        SetupServer.Reply r = pending;
        pending = null;
        if (r != null) r.done(ok, msg);
    }

    private void onWeb(Map<String, String> f, SetupServer.Reply r) {
        reply(false, "Replaced by a newer submission.");
        pending = r;
        String t = f.get("type");
        if ("m3u".equals(t) || "xtream".equals(t)) type = t;
        String fm = f.get("format");
        if ("ts".equals(fm) || "m3u8".equals(fm)) fmt = fm;
        if (f.containsKey("server")) server.setText(f.get("server").trim());
        if (f.containsKey("user")) user.setText(f.get("user").trim());
        String p = f.get("pass");
        if (p != null && !p.isEmpty()) pass.setText(p);
        if (f.containsKey("m3u")) m3u.setText(f.get("m3u").trim());
        if (f.containsKey("epg")) epg.setText(f.get("epg").trim());
        updateType();
        save();
    }

    private void save() {
        String s = server.getText().toString().trim();
        String u = user.getText().toString().trim();
        String p = pass.getText().toString();
        String m = m3u.getText().toString().trim();
        boolean xt = !"m3u".equals(type);
        // A provider get.php link (in either box, whichever mode is selected) is really an Xtream login:
        // use it as one so the TV guide and account details come along automatically.
        String[] link = PlaylistLoader.parseXtreamLink(s);
        if (link == null) link = PlaylistLoader.parseXtreamLink(m);
        if (link == null && xt && s.isEmpty() && u.isEmpty() && !m.isEmpty()) {
            // Only the M3U box was filled although Xtream was selected: they meant M3U.
            type = "m3u";
            xt = false;
            updateType();
        } else if (link == null && !xt && m.isEmpty() && !s.isEmpty() && !u.isEmpty() && !p.isEmpty()) {
            type = "xtream";
            xt = true;
            updateType();
        }
        if (link != null) {
            type = "xtream";
            xt = true;
            s = link[0];
            u = link[1];
            p = link[2];
            fmt = link[3];
            server.setText(s);
            user.setText(u);
            pass.setText(p);
            m3u.setText("");
            m = "";
            updateType();
        }
        if (xt && (s.isEmpty() || u.isEmpty() || p.isEmpty())) {
            setStatus("Fill in the server URL, username and password.", true);
            reply(false, "Nothing was saved: fill in the server URL, username and password – or paste your full playlist link.");
            return;
        }
        if (!xt && m.isEmpty()) {
            setStatus("Fill in the M3U playlist URL.", true);
            reply(false, "Nothing was saved: fill in the M3U playlist URL.");
            return;
        }
        int sh = 0;
        try {
            sh = Math.max(-12, Math.min(12, Integer.parseInt(shift.getText().toString().trim())));
        } catch (NumberFormatException ignored) {
            // keep 0
        }
        String agent = ua.getText().toString().trim();
        sp.edit()
                .putString(Prefs.TYPE, type)
                .putString(Prefs.FORMAT, fmt)
                .putString(Prefs.SERVER, s)
                .putString(Prefs.USER, u)
                .putString(Prefs.PASS, p)
                .putString(Prefs.M3U, m)
                .putString(Prefs.EPG, epg.getText().toString().trim())
                .putString(Prefs.UA, agent.isEmpty() ? Prefs.DEFAULT_UA : agent)
                .putInt(Prefs.SHIFT, sh)
                .commit();
        Providers.refreshName(this, prov);
        waiting = true;
        save.setEnabled(false);
        setStatus("Connecting…", false);
        repo.reconfigure(prov);
    }

    private void setStatus(String s, boolean err) {
        status.setText(s);
        status.setTextColor(err ? 0xFFFF8A80 : Skin.color(this, R.attr.skSub));
    }

    @Override
    public void onChannels() {
        int n = repo.count(prov);
        if (!waiting || n == 0) return;
        waiting = false;
        if (Providers.returnToAll(this)) repo.switchProvider();
        reply(true, "Done – " + n + (n == 1 ? " channel" : " channels") + " loaded. The TV is playing now; the TV guide keeps loading in the background.");
        Toast.makeText(this, n + " channels loaded", Toast.LENGTH_SHORT).show();
        // Player is singleTask: this clears this screen and brings the app forward even if
        // the TV was on another app when the playlist was sent from the phone.
        startActivity(new Intent(this, PlayerActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }

    @Override
    public void onStatus(String msg, boolean error) {
        if (!waiting) return;
        setStatus(msg, error);
        if (error) {
            waiting = false;
            reply(false, msg);
            save.setEnabled(true);
            save.requestFocus();
        }
    }

    private int indexOfActive() {
        java.util.List<Providers.P> l = Providers.list(this);
        for (int i = 0; i < l.size(); i++) if (l.get(i).id.equals(prov)) return i;
        return 0;
    }

    @Override
    public void onBackPressed() {
        if ((!repo.configured() || repo.channels.isEmpty()) && Providers.count(this) > 1) {
            // Backing out of a provider that was just added and never filled in: drop it, go back to the others.
            if (!repo.configured() && !Providers.combined(this)) {
                Providers.remove(this, prov);
                repo.switchProvider();
            }
            startActivity(new Intent(this, PlayerActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            return;
        }
        if (!repo.configured() || repo.channels.isEmpty()) finishAffinity();
        else finish();
    }
}

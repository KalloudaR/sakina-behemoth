package com.kj.glassiptv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Recording now, scheduled and finished recordings. OK or ☰ on one: play, stop, cancel or delete. */
public class RecordingsActivity extends Activity implements RecordService.Listener {
    private final List<Recorder.Rec> items = new ArrayList<>();
    private final Adapter ad = new Adapter();
    private TextView header, empty;
    private RecyclerView rv;
    private long sayUntil;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            reload();
            h.postDelayed(this, 5000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        Skin.apply(this);
        super.onCreate(b);
        float d = getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(Skin.background(this));
        root.setPadding((int) (60 * d), (int) (30 * d), (int) (60 * d), 0);
        TextView t = new TextView(this);
        t.setText("Recordings");
        t.setTextColor(Color.WHITE);
        t.setTextSize(28);
        root.addView(t);
        header = new TextView(this);
        header.setTextColor(Skin.color(this, R.attr.skSub));
        header.setTextSize(14);
        header.setPadding(0, (int) (4 * d), 0, (int) (14 * d));
        root.addView(header);
        empty = new TextView(this);
        empty.setTextColor(Skin.color(this, R.attr.skSub));
        empty.setTextSize(17);
        empty.setText("No recordings yet.\n\nTo record: on live TV press ☰ → \"● Record now\",\nor in the TV Guide highlight a programme and press ☰.\nNo guide? ☰ → \"⏱ Record at a set time\".");
        root.addView(empty);
        rv = new RecyclerView(this);
        rv.setLayoutManager(new LinearLayoutManager(this));
        rv.setAdapter(ad);
        rv.setItemAnimator(null);
        rv.setClipToPadding(false);
        rv.setPadding(0, 0, 0, (int) (24 * d));
        root.addView(rv, new LinearLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        RecordService.addListener(this);
        h.post(refresh);
        rv.postDelayed(() -> {
            RecyclerView.ViewHolder vh = rv.findViewHolderForAdapterPosition(0);
            if (vh != null) vh.itemView.requestFocus();
        }, 150);
    }

    @Override
    protected void onPause() {
        super.onPause();
        RecordService.removeListener(this);
        h.removeCallbacks(refresh);
    }

    @Override
    public void onRecordingChanged(Recorder.Rec active) {
        reload();
    }

    private void reload() {
        if (System.currentTimeMillis() > sayUntil)
            header.setText("OK on a recording: play or delete      ·      Saving to: " + Recorder.storageLabel(this));
        int old = items.size();
        items.clear();
        items.addAll(Recorder.sorted(this));
        // Same number of rows: refresh in place so the highlighted row keeps focus.
        if (old == items.size()) ad.notifyItemRangeChanged(0, items.size(), "refresh");
        else ad.notifyDataSetChanged();
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void play(Recorder.Rec r) {
        if (r.path.isEmpty() || !new File(r.path).exists()) {
            say("That file is missing (was the USB drive removed?)");
            return;
        }
        startActivity(new Intent(this, VodPlayerActivity.class)
                .putExtra(VodPlayerActivity.EXTRA_URLS, new String[]{Uri.fromFile(new File(r.path)).toString()})
                .putExtra(VodPlayerActivity.EXTRA_TITLES, new String[]{"● " + r.channelName + "  ·  " + r.title + "  ·  " + Fmt.day(r.start)})
                .putExtra(VodPlayerActivity.EXTRA_KEYS, new String[]{"r" + r.id})
                .putExtra(VodPlayerActivity.EXTRA_INDEX, 0)
                .putExtra(VodPlayerActivity.EXTRA_START, Resume.position(this, "r" + r.id)));
    }

    /** A message in the header, kept a while before the storage line comes back. */
    private void say(String s) {
        sayUntil = System.currentTimeMillis() + 6000;
        header.setText(s);
    }

    private void menu(Recorder.Rec r) {
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        boolean running = Recorder.isRunning(r), scheduled = Recorder.SCHEDULED.equals(r.state);
        boolean file = !r.path.isEmpty() && new File(r.path).exists();
        if (file && !scheduled) {
            names.add("▶   Play");
            acts.add(() -> play(r));
        }
        if (running) {
            names.add("■   Stop and keep it");
            acts.add(() -> {
                Recorder.cancel(this, r.id);
                say("Stopping " + r.title + " – what was recorded is kept");
            });
            names.add("✗   Stop and delete it");
            acts.add(() -> confirm("Stop recording and delete it?", r.title, () -> {
                Recorder.discard(this, r.id);
                say("Stopping and deleting " + r.title);
            }));
        } else if (scheduled) {
            names.add("⏰   Keep it");
            acts.add(() -> { });
            names.add("✗   Cancel this recording");
            acts.add(() -> {
                Recorder.cancel(this, r.id);
                say("Cancelled " + r.title);
                afterRemoval();
            });
        } else {
            names.add("✗   Delete");
            acts.add(() -> confirm("Delete this recording?", r.title + "\n" + r.channelName + "  ·  " + Fmt.day(r.start)
                    + (r.bytes > 0 ? "  ·  " + Recorder.size(r.bytes) : ""), () -> {
                say(Recorder.remove(this, r.id, true) ? "Deleted " + r.title
                        : "Couldn't delete " + r.title + " – is the USB drive write-protected?");
                afterRemoval();
            }));
            List<Recorder.Rec> all = finished();
            if (all.size() > 1) {
                names.add("✗   Delete all finished  (" + all.size() + ")");
                acts.add(() -> {
                    long sum = 0;
                    for (Recorder.Rec x : all) sum += x.bytes;
                    confirm("Delete all " + all.size() + " finished recordings?", "This frees " + Recorder.size(sum)
                            + ". Planned recordings are kept.", () -> {
                        int failed = 0;
                        for (Recorder.Rec x : all) if (!Recorder.remove(this, x.id, true)) failed++;
                        say(failed == 0 ? "Deleted " + all.size() + " recordings" : failed + " could not be deleted");
                        afterRemoval();
                    });
                });
            }
        }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(r.title)
                .setItems(names.toArray(new String[0]), (d, i) -> acts.get(i).run())
                .show();
    }

    private void confirm(String title, String text, Runnable yes) {
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(title)
                .setMessage(text)
                .setPositiveButton("Delete", (x, w) -> yes.run())
                .setNegativeButton("Keep", null)
                .show();
        d.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }

    private List<Recorder.Rec> finished() {
        List<Recorder.Rec> l = new ArrayList<>();
        for (Recorder.Rec r : Recorder.sorted(this))
            if (!Recorder.SCHEDULED.equals(r.state) && !Recorder.isRunning(r)) l.add(r);
        return l;
    }

    /** The highlighted row is gone: highlight the one that took its place. */
    private void afterRemoval() {
        View f = rv.getFocusedChild();
        int pos = f == null ? 0 : Math.max(0, rv.getChildAdapterPosition(f));
        reload();
        if (items.isEmpty()) return;
        int to = Math.min(pos, items.size() - 1);
        rv.scrollToPosition(to);
        rv.postDelayed(() -> {
            RecyclerView.ViewHolder vh = rv.findViewHolderForAdapterPosition(to);
            if (vh != null) vh.itemView.requestFocus();
        }, 100);
    }

    private final class Adapter extends RecyclerView.Adapter<Adapter.VH> {
        final class VH extends RecyclerView.ViewHolder {
            final TextView t, s;
            final ProgressBar p;
            Recorder.Rec r;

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
                if (vh.r != null) menu(vh.r);
            });
            v.setOnKeyListener((x, k, e) -> {
                if (k == KeyEvent.KEYCODE_MENU && e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0 && vh.r != null) {
                    menu(vh.r);
                    return true;
                }
                return false;
            });
            return vh;
        }

        @Override
        public void onBindViewHolder(@NonNull VH vh, int pos) {
            Recorder.Rec r = items.get(pos);
            vh.r = r;
            String icon;
            switch (r.state) {
                case Recorder.RECORDING:
                    icon = "●  REC  ";
                    break;
                case Recorder.SCHEDULED:
                    icon = "⏰  ";
                    break;
                case Recorder.DONE:
                    icon = "▶  ";
                    break;
                default:
                    icon = "✗  ";
            }
            vh.t.setText(icon + r.title);
            vh.t.setTextColor(Recorder.RECORDING.equals(r.state) ? 0xFFFF6B6B : Color.WHITE);
            String sub = r.channelName + "   ·   " + Fmt.day(r.start) + " " + Fmt.range(RecordingsActivity.this, r.start, r.end);
            if (r.bytes > 0) sub += "   ·   " + Recorder.size(r.bytes);
            if (Recorder.FAILED.equals(r.state)) sub += "   ·   failed: " + r.note;
            else if (!r.note.isEmpty()) sub += "   ·   " + r.note;
            vh.s.setText(sub);
            if (Recorder.RECORDING.equals(r.state)) {
                long now = System.currentTimeMillis();
                vh.p.setVisibility(View.VISIBLE);
                vh.p.setProgress((int) Math.max(0, Math.min(1000, (now - r.recordFrom()) * 1000 / Math.max(1, r.recordUntil() - r.recordFrom()))));
            } else vh.p.setVisibility(View.GONE);
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }
}

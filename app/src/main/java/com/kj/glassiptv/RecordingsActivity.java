package com.kj.glassiptv;

import android.app.Activity;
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

/** Recording now, scheduled and finished recordings. OK plays, ☰ stops / cancels / deletes. */
public class RecordingsActivity extends Activity implements RecordService.Listener {
    private final List<Recorder.Rec> items = new ArrayList<>();
    private final Adapter ad = new Adapter();
    private TextView header, empty;
    private RecyclerView rv;
    private long armedDelete = -1;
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
        empty.setText("No recordings yet.\n\nTo record: on live TV press ☰ → \"● Record now\",\nor in the TV Guide press OK on a programme that hasn't started yet.");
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
        header.setText("Saving to: " + Recorder.storageLabel(this));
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
            header.setText("That file is missing (was the USB drive removed?)");
            return;
        }
        startActivity(new Intent(this, VodPlayerActivity.class)
                .putExtra(VodPlayerActivity.EXTRA_URLS, new String[]{Uri.fromFile(new File(r.path)).toString()})
                .putExtra(VodPlayerActivity.EXTRA_TITLES, new String[]{"● " + r.channelName + "  ·  " + r.title + "  ·  " + Fmt.day(r.start)})
                .putExtra(VodPlayerActivity.EXTRA_KEYS, new String[]{"r" + r.id})
                .putExtra(VodPlayerActivity.EXTRA_INDEX, 0)
                .putExtra(VodPlayerActivity.EXTRA_START, Resume.position(this, "r" + r.id)));
    }

    private void menu(Recorder.Rec r) {
        if (Recorder.RECORDING.equals(r.state)) {
            Recorder.cancel(this, r.id);
            header.setText("Stopping " + r.title + " – what was recorded is kept");
        } else if (Recorder.SCHEDULED.equals(r.state)) {
            Recorder.cancel(this, r.id);
            header.setText("Cancelled " + r.title);
            reload();
        } else if (armedDelete == r.id) {
            Recorder.remove(this, r.id, true);
            armedDelete = -1;
            header.setText("Deleted " + r.title);
            reload();
        } else {
            armedDelete = r.id;
            header.setText("Press ☰ again to delete \"" + r.title + "\" (" + Recorder.size(r.bytes) + ")");
        }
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
                if (vh.r == null) return;
                if (Recorder.SCHEDULED.equals(vh.r.state)) header.setText("Not recorded yet – press ☰ to cancel it");
                else play(vh.r);
            });
            v.setOnKeyListener((x, k, e) -> {
                if (k == KeyEvent.KEYCODE_MENU && e.getAction() == KeyEvent.ACTION_DOWN && vh.r != null) {
                    menu(vh.r);
                    return true;
                }
                if (e.getAction() == KeyEvent.ACTION_DOWN && (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN)) armedDelete = -1;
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

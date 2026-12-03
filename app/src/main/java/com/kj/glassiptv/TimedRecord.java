package com.kj.glassiptv;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.KeyEvent;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/** Choose a channel, a day and a start and end time to record: works without a TV guide. */
final class TimedRecord {
    interface Save {
        void record(Channel c, String title, long start, long end);
    }

    private static final long MIN = 60_000L, STEP = 5 * MIN, MAX_LENGTH = 6 * 60 * MIN;  // the service's wake lock lasts 6 h
    private static final int MAX_DAYS = 14;

    private final Activity a;
    private final List<Channel> channels;
    private final String title;
    private final int firstCh;
    private final Save save;
    private int ch;
    private long start, end;
    private final TextView[] rows = new TextView[5];
    private final TextView msg;
    private final AlertDialog dialog;

    /** @param title kept as the recording's name unless another channel is picked; null for the channel's name. */
    TimedRecord(Activity a, List<Channel> channels, Channel c, String title, long start, long end, Save save) {
        this.a = a;
        this.channels = new ArrayList<>(channels);
        this.title = title;
        this.save = save;
        int i = 0;
        for (int k = 0; k < channels.size(); k++) if (channels.get(k).id.equals(c.id)) i = k;
        ch = firstCh = i;
        this.start = Math.max(start, floor(System.currentTimeMillis()));
        this.end = Math.max(end, this.start + STEP);
        if (this.end - this.start > MAX_LENGTH) this.end = this.start + MAX_LENGTH;
        float d = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (20 * d), (int) (10 * d), (int) (20 * d), (int) (14 * d));
        for (int r = 0; r < rows.length; r++) {
            final int row = r;
            TextView t = (TextView) a.getLayoutInflater().inflate(R.layout.item_menu, box, false);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setOnKeyListener((v, k, e) -> {
                if (k != KeyEvent.KEYCODE_DPAD_LEFT && k != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                if (e.getAction() == KeyEvent.ACTION_DOWN) change(row, k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1, e.getRepeatCount());
                return true;
            });
            t.setOnClickListener(v -> {
                if (row == 4) done();
                else change(row, 1, 0);
            });
            rows[r] = t;
            box.addView(t);
        }
        msg = new TextView(a);
        msg.setTextSize(14);
        msg.setPadding((int) (12 * d), (int) (8 * d), (int) (12 * d), 0);
        box.addView(msg);
        dialog = new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Record at a set time")
                .setView(box)
                .create();
        fill();
        hint();
    }

    void show() {
        dialog.show();
        rows[2].requestFocus();
    }

    private static long floor(long t) {
        return t - t % STEP;  // every time zone is a multiple of 15 minutes
    }

    private void change(int row, int dir, int repeat) {
        long now = floor(System.currentTimeMillis());
        int fast = repeat > 25 ? 6 : 1;  // held down: half hours
        hint();
        if (row == 0) {
            if (channels.isEmpty()) return;
            ch = Math.floorMod(ch + dir * (repeat > 25 ? 10 : 1), channels.size());
        } else if (row == 1) {
            long s = shiftDay(start, dir), e = shiftDay(end, dir);
            if (dir < 0 && s < now) {  // going back to today can't land before now
                e = now + (e - s);
                s = now;
            }
            if (s > shiftDay(now, MAX_DAYS)) return;
            start = s;
            end = e;
        } else if (row == 2) {
            long len = end - start;
            long s = Math.max(now, start + dir * fast * STEP);
            if (s > shiftDay(now, MAX_DAYS)) return;
            start = s;
            end = s + len;
        } else if (row == 3) {
            end = Math.max(start + STEP, Math.min(start + MAX_LENGTH, end + dir * fast * STEP));
        } else return;
        fill();
    }

    private static long shiftDay(long t, int days) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        c.add(Calendar.DAY_OF_MONTH, days);
        return c.getTimeInMillis();
    }

    private void fill() {
        Channel c = channels.get(ch);
        boolean now = start <= System.currentTimeMillis();
        rows[0].setText("Channel     ◀  " + c.number + "  " + c.name + "  ▶");
        rows[1].setText("Day            ◀  " + Fmt.day(start) + "  ▶");
        rows[2].setText("Start           ◀  " + (now ? "Now" : Fmt.hm(a, start)) + "  ▶");
        long m = (end - (now ? System.currentTimeMillis() : start)) / MIN;
        String len = m < 60 ? Math.max(1, m) + " min" : m / 60 + " h" + (m % 60 == 0 ? "" : " " + m % 60 + " min");
        rows[3].setText("End             ◀  " + Fmt.hm(a, end) + "   (" + len + ")  ▶");
        rows[4].setText("●   Record");
    }

    private void hint() {
        msg.setTextColor(0xFFB8C2CF);
        msg.setText("◀ ▶ to change, hold for faster. Adds 1 min before and 3 min after.");
    }

    private void done() {
        long now = System.currentTimeMillis();
        Channel c = channels.get(ch);
        String problem = end <= now ? "That time has already passed." : Recorder.clashText(a, start, end);
        if (problem != null) {
            msg.setTextColor(0xFFFF8A80);
            msg.setText(problem);
            return;
        }
        dialog.dismiss();
        save.record(c, title != null && ch == firstCh ? title : c.name, Math.max(start, now), end);
    }
}

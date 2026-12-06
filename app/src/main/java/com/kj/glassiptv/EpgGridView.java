package com.kj.glassiptv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.View;

import java.util.Collections;
import java.util.List;
import java.util.TimeZone;

/** TiviMate-style guide grid: channels down the left, 2 hours of programmes across, D-pad driven. */
public class EpgGridView extends View {
    interface Callback {
        /** p is null for a "No information" slot; start/end are the highlighted block's times. */
        void onPick(Channel c, Programme p, long start, long end);

        void onSelect(Channel c, Programme p, long start, long end);

        void onMenu(Channel c, Programme p, long start, long end);
    }

    private static final long MIN = 60_000L, SLOT = 30 * MIN, WINDOW = 120 * MIN, HOUR = 60 * MIN;
    // Skin colors (see Skin / skins.xml).
    private final int ACCENT, cSelRow, cLight, cSub;
    private int cSurface, cField, cAiring;

    private List<Channel> rows = Collections.emptyList();
    private Repo repo;
    private Callback cb;
    private final LogoCache logos;

    private int selRow, topRow;
    private long anchor, viewStart, selStart, selEnd;
    private Programme selProg;

    /** Scrolling ("marquee") of the highlighted text that doesn't fit its cell: when it started, and for which selection. */
    private static final long MQ_PAUSE = 1500L, MQ_FRAME = 33L;
    private static final float MQ_SPEED_DP = 45f, MQ_GAP_DP = 48f;
    private long mqStart, mqRow = -1, mqS, mqE;
    private boolean mqMoving;

    private final float d;
    private final float colW, rowH, headerH;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint title = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint sub = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF(), dst = new RectF();

    public EpgGridView(Context c, AttributeSet a) {
        super(c, a);
        d = getResources().getDisplayMetrics().density;
        float sp = getResources().getDisplayMetrics().scaledDensity;
        colW = 250 * d;
        rowH = 58 * d;
        headerH = 34 * d;
        title.setTextSize(15.5f * sp);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        sub.setTextSize(12.5f * sp);
        setFocusable(true);
        setFocusableInTouchMode(true);
        logos = new LogoCache(c, this::invalidate);
        ACCENT = Skin.color(c, R.attr.skAccent);
        cSelRow = Skin.color(c, R.attr.skAccentDim);
        skin();
        cLight = Skin.color(c, R.attr.skAccentLight);
        cSub = Skin.color(c, R.attr.skSub);
    }

    /** Takes over the see-through level (Glass). */
    void skin() {
        Context c = getContext();
        cSurface = Glass.cell(c, Skin.color(c, R.attr.skSurface));
        cField = Glass.cell(c, Skin.color(c, R.attr.skField));
        cAiring = Glass.cell(c, Skin.color(c, R.attr.skSurface2));
        glass = Glass.on(c);
        if (glass) {
            title.setShadowLayer(4 * d, 0, 1.5f * d, 0xE6000000);
            sub.setShadowLayer(4 * d, 0, 1.5f * d, 0xE6000000);
        } else {
            title.clearShadowLayer();
            sub.clearShadowLayer();
        }
        invalidate();
    }

    private boolean glass;

    void setup(Repo repo, Callback cb) {
        this.repo = repo;
        this.cb = cb;
    }

    void setData(List<Channel> list, int sel) {
        rows = list;
        archiveDays = 0;
        for (Channel c : list) archiveDays = Math.max(archiveDays, c.archiveDays);
        selRow = Math.max(0, Math.min(sel, list.size() - 1));
        long now = System.currentTimeMillis();
        viewStart = floor30(now);
        anchor = now;
        topRow = Math.max(0, selRow - 2);
        computeSel();
        ensureVisible();
        notifySel();
        invalidate();
    }

    /** Guide data reloaded: keep position, recompute the highlighted programme. */
    void refresh() {
        if (rows.isEmpty()) return;
        computeSel();
        notifySel();
        invalidate();
    }

    // ------------------------------------------------------------------ navigation

    private static long floor30(long t) {
        long off = TimeZone.getDefault().getOffset(t);
        return Math.floorDiv(t + off, SLOT) * SLOT - off;
    }

    private int archiveDays;

    /** How far back the guide scrolls: 2 h, or the recorded days when this list has catch-up channels. */
    private long minTime() {
        long back = archiveDays > 0 ? Math.min(archiveDays, Repo.ARCHIVE_DAYS_SHOWN) * 24 * HOUR : 2 * HOUR;
        return floor30(System.currentTimeMillis() - back);
    }

    private static boolean replayable(Channel c, Programme p, long now) {
        return c.archiveDays > 0 && p.stop <= now && p.start >= now - c.archiveDays * 24 * HOUR;
    }

    private long maxTime() {
        return System.currentTimeMillis() + 46 * HOUR;
    }

    private int visibleRows() {
        return Math.max(1, (int) ((getHeight() - headerH) / rowH));
    }

    private void computeSel() {
        selProg = null;
        if (rows.isEmpty()) return;
        Programme[] a = repo == null ? null : repo.epg.get(rows.get(selRow));
        long slot = floor30(anchor);
        selStart = slot;
        selEnd = slot + SLOT;
        if (a == null) return;
        int i = Epg.indexAt(a, anchor);
        if (i >= 0 && a[i].stop > anchor) {
            selProg = a[i];
            selStart = a[i].start;
            selEnd = a[i].stop;
            return;
        }
        if (i >= 0) selStart = Math.max(selStart, a[i].stop);
        if (i + 1 < a.length) selEnd = Math.min(selEnd, a[i + 1].start);
    }

    private void ensureVisible() {
        if (getHeight() == 0) return;
        int vis = visibleRows();
        if (selRow < topRow) topRow = selRow;
        if (selRow >= topRow + vis) topRow = selRow - vis + 1;
        topRow = Math.max(0, Math.min(topRow, Math.max(0, rows.size() - vis)));
    }

    List<Channel> list() {
        return rows;
    }

    /** Hands the highlighted programme to the listener. */
    void menuSel() {
        if (cb != null && !rows.isEmpty()) cb.onMenu(rows.get(selRow), selProg, selStart, selEnd);
    }

    private void notifySel() {
        if (cb != null && !rows.isEmpty()) cb.onSelect(rows.get(selRow), selProg, selStart, selEnd);
    }

    private void moveRow(int delta) {
        int n = rows.size();
        if (n == 0) return;
        int nr = selRow + delta;
        if (nr < 0) nr = delta == -1 ? n - 1 : 0;
        else if (nr >= n) nr = delta == 1 ? 0 : n - 1;
        selRow = nr;
        computeSel();
        ensureVisible();
        notifySel();
        invalidate();
    }

    private void moveTime(int dir) {
        if (rows.isEmpty()) return;
        if (dir > 0) {
            if (selEnd >= maxTime()) return;
            anchor = selEnd;
            computeSel();
            if (selStart >= viewStart + WINDOW - SLOT) viewStart = Math.max(viewStart, floor30(selStart) - SLOT);
        } else {
            long t = selStart - 1;
            long min = minTime();
            if (t < min) return;
            anchor = t;
            computeSel();
            if (selStart < viewStart) viewStart = Math.max(min, floor30(Math.max(selStart, viewStart - WINDOW + SLOT)));
        }
        anchor = Math.max(selStart, viewStart);
        notifySel();
        invalidate();
    }

    private void jumpNow() {
        long now = System.currentTimeMillis();
        viewStart = floor30(now);
        anchor = now;
        computeSel();
        notifySel();
        invalidate();
    }

    @Override
    public boolean onKeyDown(int k, KeyEvent e) {
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_UP:
                moveRow(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                moveRow(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                moveTime(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                moveTime(1);
                return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_CHANNEL_UP:
                moveRow(-visibleRows());
                return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                moveRow(visibleRows());
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                jumpNow();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (e.getRepeatCount() == 0 && !rows.isEmpty() && cb != null) cb.onPick(rows.get(selRow), selProg, selStart, selEnd);
                return true;
            default:
                return super.onKeyDown(k, e);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        ensureVisible();
    }

    // ------------------------------------------------------------------ drawing

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (repo == null) return;
        if (mqRow != selRow || mqS != selStart || mqE != selEnd) {  // new selection: start its scrolling from the beginning
            mqRow = selRow;
            mqS = selStart;
            mqE = selEnd;
            mqStart = SystemClock.uptimeMillis();
        }
        mqMoving = false;
        long now = System.currentTimeMillis();
        long vEnd = viewStart + WINDOW;
        float gx = colW;
        double ppm = (w - colW) / (double) WINDOW;

        // header with the day and half-hour marks
        fill.setColor(cSurface);
        c.drawRect(0, 0, w, headerH, fill);
        sub.setColor(0xFFB8C2CF);
        c.drawText(Fmt.day(viewStart), 14 * d, headerH * 0.66f, sub);
        for (long t = viewStart; t < vEnd; t += SLOT) {
            float x = (float) (gx + (t - viewStart) * ppm);
            fill.setColor(0x33FFFFFF);
            c.drawRect(x, headerH - 10 * d, x + d, headerH, fill);
            c.drawText(Fmt.hm(getContext(), t), x + 6 * d, headerH * 0.66f, sub);
        }

        Epg epg = repo.epg;
        int vis = visibleRows();
        for (int i = 0; i <= vis && topRow + i < rows.size(); i++) {
            int ri = topRow + i;
            Channel ch = rows.get(ri);
            float y = headerH + i * rowH;
            if (y >= h) break;
            boolean selR = ri == selRow;

            // channel cell
            fill.setColor(selR ? cSelRow : cField);
            r.set(0, y + d, colW - 2 * d, y + rowH - d);
            c.drawRect(r, fill);
            sub.setColor(glass ? 0xFFD5DBE4 : cSub);
            c.drawText(String.valueOf(ch.number), 10 * d, y + rowH * 0.58f, sub);
            if (ch.archiveDays > 0) {
                sub.setColor(cLight);
                c.drawText("↺", 10 * d, y + rowH * 0.88f, sub);
            }
            Bitmap b = logos.get(ch.logo, (int) (60 * d), (int) (38 * d));
            if (b != null) {
                float bw = 60 * d, bh = 38 * d, s = Math.min(bw / b.getWidth(), bh / b.getHeight());
                float dw = b.getWidth() * s, dh = b.getHeight() * s;
                float lx = 48 * d + (bw - dw) / 2, ly = y + (rowH - dh) / 2;
                dst.set(lx, ly, lx + dw, ly + dh);
                c.drawBitmap(b, null, dst, bmp);
            }
            c.save();
            c.clipRect(114 * d, y, colW - 8 * d, y + rowH);
            title.setColor(selR ? 0xFFFFFFFF : 0xFFDDE3EA);
            fitText(c, ch.name, 114 * d, y + rowH * 0.58f, colW - 8 * d, title, selR);
            c.restore();

            // programmes, with "No information" half-hour cells filling any gaps
            Programme[] a = epg.get(ch);
            long cursor = viewStart;
            if (a != null) {
                for (int j = Math.max(0, Epg.indexAt(a, viewStart)); j < a.length; j++) {
                    Programme p = a[j];
                    if (p.start >= vEnd) break;
                    if (p.stop <= cursor) continue;
                    if (p.start > cursor) gaps(c, ri, y, cursor, p.start, gx, ppm);
                    long s = Math.max(p.start, cursor), e = Math.min(p.stop, vEnd);
                    boolean sel = selR && selProg == p;
                    boolean airing = p.start <= now && p.stop > now;
                    String label = replayable(ch, p, now) ? "↺ " + p.title
                            : p.stop > now && Recorder.at(getContext(), ch.id, p.start, p.stop) != null ? "● " + p.title : p.title;
                    cell(c, y, s, e, gx, ppm, label, Fmt.range(getContext(), p.start, p.stop), sel, airing, p.start < viewStart);
                    cursor = Math.max(cursor, p.stop);
                }
            }
            if (cursor < vEnd) gaps(c, ri, y, cursor, vEnd, gx, ppm);
        }

        // "now" line
        if (now >= viewStart && now < vEnd) {
            float x = (float) (gx + (now - viewStart) * ppm);
            fill.setColor(0xFFFF4D4D);
            c.drawRect(x - d, headerH - 6 * d, x + d, h, fill);
        }
        if (mqMoving) postInvalidateDelayed(MQ_FRAME);
    }

    /**
     * Draws s from x; when it's highlighted and runs past right, it scrolls left in a loop (a pause at the
     * start of each round) so long names like "NFL 03: Bears vs Packers 8:20 PM" can be read.
     */
    private void fitText(Canvas c, String s, float x, float baseline, float right, Paint p, boolean move) {
        float tw = p.measureText(s);
        if (!move || x + tw <= right) {
            c.drawText(s, x, baseline, p);
            return;
        }
        mqMoving = true;
        float speed = MQ_SPEED_DP * d / 1000f, dist = tw + MQ_GAP_DP * d;
        long round = MQ_PAUSE + (long) (dist / speed);
        long t = (SystemClock.uptimeMillis() - mqStart) % round;
        float off = t < MQ_PAUSE ? 0 : (t - MQ_PAUSE) * speed;
        c.drawText(s, x - off, baseline, p);
        c.drawText(s, x - off + dist, baseline, p);
    }

    private void gaps(Canvas c, int ri, float y, long a, long b, float gx, double ppm) {
        for (long slot = floor30(a); slot < b; slot += SLOT) {
            long s = Math.max(slot, a), e = Math.min(slot + SLOT, b);
            if (e <= s) continue;
            boolean sel = ri == selRow && selProg == null && s < selEnd && e > selStart;
            Channel ch = rows.get(ri);
            long now = System.currentTimeMillis();
            boolean rec = ch.archiveDays > 0 && e <= now && s >= now - ch.archiveDays * 24 * HOUR;
            boolean set = e > now && Recorder.at(getContext(), ch.id, s, e) != null;
            cell(c, y, s, e, gx, ppm, rec ? "↺ Replay" : set ? "● Recording set" : "No information", rec ? Fmt.range(getContext(), s, e) : null, sel, false, false);
        }
    }

    private void cell(Canvas c, float y, long s, long e, float gx, double ppm, String label, String time,
                      boolean sel, boolean airing, boolean continued) {
        float x1 = (float) (gx + (s - viewStart) * ppm), x2 = (float) (gx + (e - viewStart) * ppm);
        r.set(x1 + 1.5f * d, y + 1.5f * d, x2 - 1.5f * d, y + rowH - 1.5f * d);
        if (r.width() < 1) return;
        fill.setColor(sel ? ACCENT : airing ? cAiring : cField);
        c.drawRoundRect(r, 4 * d, 4 * d, fill);
        c.save();
        c.clipRect(r.left + 6 * d, r.top, r.right - 6 * d, r.bottom);
        float tx = r.left + 10 * d;
        title.setColor(sel ? 0xFFFFFFFF : time == null ? (glass ? 0xFFC3CBD6 : 0xFF6B7584) : 0xFFE6EBF2);
        fitText(c, continued ? "‹ " + label : label, tx, y + rowH * (time == null ? 0.58f : 0.46f), r.right - 6 * d, title, sel);
        if (time != null) {
            sub.setColor(sel ? 0xFFDDE8FF : glass ? 0xFFC9D0DA : 0xFF8994A3);
            c.drawText(time, tx, y + rowH * 0.78f, sub);
        }
        c.restore();
    }
}

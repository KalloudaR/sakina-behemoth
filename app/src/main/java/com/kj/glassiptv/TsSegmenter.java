package com.kj.glassiptv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Cuts a running MPEG-TS stream into HLS segments that each start at a keyframe. No re-encoding: the packets
 * are passed on as they are, with the programme tables repeated at the start of every segment.
 */
final class TsSegmenter {
    interface Sink {
        void segment(byte[] data, int len, double seconds, boolean discontinuity) throws IOException;
    }

    private static final int P = 188;
    private static final double MIN_SEC = 3;
    private static final int MAX_BYTES = 48 * 1024 * 1024;

    private final Sink sink;
    private final byte[] pkt = new byte[P * 2];
    private int have;
    private boolean synced;
    private byte[] pat;
    private final List<byte[]> pmt = new ArrayList<>();
    private int pmtPid = -1, videoPid = -1, audioPid = -1;
    /** Stream types from the programme table: 0x1b H.264, 0x24 HEVC, 0x0f AAC, 0x81 AC-3… (-1 = none). */
    volatile int videoType = -1, audioType = -1;

    private static final class Buf extends ByteArrayOutputStream {
        Buf() {
            super(4 * 1024 * 1024);
        }

        byte[] raw() {
            return buf;
        }
    }

    private final Buf cur = new Buf();
    private boolean open, disc;
    private long startPts = -1, lastPts = -1;

    TsSegmenter(Sink sink) {
        this.sink = sink;
    }

    /** The upstream connection was renewed: timestamps may jump. */
    void restarted() {
        cur.reset();
        open = false;
        have = 0;
        synced = false;
        disc = true;
        pat = null;
        pmt.clear();
        pmtPid = videoPid = audioPid = -1;
    }

    void feed(byte[] b, int off, int len) throws IOException {
        int end = off + len;
        while (off < end) {
            if (have == 0 && synced && end - off >= P && b[off] == 0x47) {
                packet(b, off);
                off += P;
                continue;
            }
            int n = Math.min(P - have, end - off);
            System.arraycopy(b, off, pkt, have, n);
            have += n;
            off += n;
            if (have < P) return;
            if (pkt[0] == 0x47) {
                synced = true;
                have = 0;
                packet(pkt, 0);
                continue;
            }
            // Out of step: slide to the next sync byte.
            synced = false;
            int i = 1;
            while (i < P && pkt[i] != 0x47) i++;
            System.arraycopy(pkt, i, pkt, 0, P - i);
            have = P - i;
        }
    }

    /** End of the stream: what is left becomes the last segment. */
    void finish() throws IOException {
        if (open && cur.size() > 4 * P) flush(lastPts >= 0 && startPts >= 0 ? (lastPts - startPts) / 90000.0 : 1);
    }

    private void packet(byte[] b, int o) throws IOException {
        int pid = (b[o + 1] & 0x1f) << 8 | b[o + 2] & 0xff;
        boolean pusi = (b[o + 1] & 0x40) != 0;
        int afc = b[o + 3] >> 4 & 3;
        int p = o + 4;
        boolean rai = false;
        if ((afc & 2) != 0) {
            int al = b[p] & 0xff;
            if (al > 0) rai = (b[p + 1] & 0x40) != 0;
            p += al + 1;
        }
        boolean payload = (afc & 1) != 0 && p < o + P;
        if (pid == 0) {
            if (payload && pusi) {
                readPat(b, p, o + P);
                pat = java.util.Arrays.copyOfRange(b, o, o + P);
            }
        } else if (pid == pmtPid && payload) {
            if (pusi) {
                pmt.clear();
                readPmt(b, p, o + P);
            }
            if (pmt.size() < 4) pmt.add(java.util.Arrays.copyOfRange(b, o, o + P));
        }
        int lead = videoPid >= 0 ? videoPid : audioPid;
        if (lead >= 0 && pid == lead && pusi && payload && p + 14 <= o + P
                && b[p] == 0 && b[p + 1] == 0 && b[p + 2] == 1) {
            long pts = (b[p + 7] & 0x80) == 0 ? -1 : (long) (b[p + 9] >> 1 & 7) << 30 | (b[p + 10] & 0xffL) << 22
                    | (long) (b[p + 11] >> 1 & 0x7f) << 15 | (b[p + 12] & 0xffL) << 7 | b[p + 13] >> 1 & 0x7f;
            boolean key = videoPid < 0 || rai || keyframe(b, p + 9 + (b[p + 8] & 0xff), o + P);
            if (key) cut(pts);
            if (pts >= 0) lastPts = pts;
        }
        if (open) {
            cur.write(b, o, P);
            if (cur.size() > MAX_BYTES) {
                flush(lastPts > startPts ? (lastPts - startPts) / 90000.0 : MIN_SEC);
                begin(lastPts);
            }
        }
    }

    private void cut(long pts) throws IOException {
        if (!open) {
            if (pat == null || pmt.isEmpty()) return;
            begin(pts);
            return;
        }
        if (pts < 0 || startPts < 0) return;
        double d = (pts - startPts) / 90000.0;
        boolean jump = d < -1 || d > 60;
        if (!jump && d < MIN_SEC) return;
        flush(jump ? Math.max(1, lastPts > startPts ? (lastPts - startPts) / 90000.0 : MIN_SEC) : d);
        if (jump) disc = true;
        begin(pts);
    }

    private void begin(long pts) {
        cur.reset();
        if (pat != null) cur.write(pat, 0, P);
        for (byte[] x : pmt) cur.write(x, 0, P);
        startPts = pts;
        open = true;
    }

    private void flush(double sec) throws IOException {
        sink.segment(cur.raw(), cur.size(), Math.max(0.1, sec), disc);
        disc = false;
        open = false;
    }

    private boolean keyframe(byte[] b, int i, int end) {
        for (; i + 3 < end; i++) {
            if (b[i] != 0 || b[i + 1] != 0 || b[i + 2] != 1) continue;
            if (videoType == 0x24) {
                int t = b[i + 3] >> 1 & 0x3f;
                if (t >= 16 && t <= 21 || t == 32 || t == 33) return true;
            } else if (videoType == 0x1b) {
                int t = b[i + 3] & 0x1f;
                if (t == 5 || t == 7) return true;
            } else if ((b[i + 3] & 0xff) == 0xb3) return true;  // MPEG-2 sequence header
        }
        return false;
    }

    private void readPat(byte[] b, int p, int end) {
        p += (b[p] & 0xff) + 1;
        if (p + 8 > end || b[p] != 0) return;
        int stop = Math.min(end, p + 3 + ((b[p + 1] & 0x0f) << 8 | b[p + 2] & 0xff) - 4);
        for (p += 8; p + 4 <= stop; p += 4) {
            if (((b[p] & 0xff) << 8 | b[p + 1] & 0xff) == 0) continue;
            int pid = (b[p + 2] & 0x1f) << 8 | b[p + 3] & 0xff;
            if (pid != pmtPid) {
                pmtPid = pid;
                pmt.clear();
                videoPid = audioPid = -1;
            }
            return;
        }
    }

    private void readPmt(byte[] b, int p, int end) {
        p += (b[p] & 0xff) + 1;
        if (p + 12 > end || b[p] != 2) return;
        int stop = Math.min(end, p + 3 + ((b[p + 1] & 0x0f) << 8 | b[p + 2] & 0xff) - 4);
        p += 12 + ((b[p + 10] & 0x0f) << 8 | b[p + 11] & 0xff);
        int v = -1, a = -1, vt = -1, at = -1;
        while (p + 5 <= stop) {
            int t = b[p] & 0xff, pid = (b[p + 1] & 0x1f) << 8 | b[p + 2] & 0xff;
            int il = (b[p + 3] & 0x0f) << 8 | b[p + 4] & 0xff;
            if (v < 0 && (t == 0x1b || t == 0x24 || t == 0x02 || t == 0x01)) {
                v = pid;
                vt = t;
            } else if (a < 0 && (t == 0x0f || t == 0x11 || t == 0x03 || t == 0x04 || t == 0x81 || t == 0x87)) {
                a = pid;
                at = t;
            } else if (a < 0 && t == 0x06) {  // private data: AC-3 / E-AC-3 by descriptor
                for (int d = p + 5; d + 2 <= Math.min(stop, p + 5 + il); d += 2 + (b[d + 1] & 0xff)) {
                    int tag = b[d] & 0xff;
                    if (tag == 0x6a || tag == 0x7a) {
                        a = pid;
                        at = tag == 0x6a ? 0x81 : 0x87;
                    }
                }
            }
            p += 5 + il;
        }
        videoPid = v;
        audioPid = a;
        videoType = vt;
        audioType = at;
    }
}

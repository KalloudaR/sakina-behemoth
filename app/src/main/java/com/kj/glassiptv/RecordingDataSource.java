package com.kj.glassiptv;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;

/**
 * The picture of the recording that is running, read from its file while it is being written: on a plan with
 * one connection the recording has the only stream, so this is how its channel can be watched meanwhile.
 * Starts a few seconds before the newest picture, and waits for more at the end of the file.
 */
@OptIn(markerClass = UnstableApi.class)
final class RecordingDataSource extends BaseDataSource {
    static final Uri URI = Uri.parse("recording://now");
    /** How far behind the recording the picture is: a reserve for moments when the provider sends nothing. */
    private static final long BEHIND_MS = 8_000;

    private final String channelId;
    private String path;
    private RandomAccessFile in;

    private RecordingDataSource(String channelId) {
        super(false);
        this.channelId = channelId;
    }

    static DataSource.Factory factory(String channelId) {
        return () -> new RecordingDataSource(channelId);
    }

    @Override
    public long open(@NonNull DataSpec spec) throws IOException {
        transferInitializing(spec);
        Recorder.Rec r = RecordService.active();
        if (r == null || !r.channelId.equals(channelId)) throw new FileNotFoundException("not recording");
        path = r.path;
        File f = new File(path);
        while (!f.exists()) pause();  // the recording has just begun
        in = new RandomAccessFile(f, "r");
        long back = Math.max(1 << 20, Math.min(40 << 20, RecordService.bytesPerSecond() * BEHIND_MS / 1000));
        in.seek(Math.max(0, in.length() - back));
        transferStarted(spec);
        return C.LENGTH_UNSET;
    }

    @Override
    public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        while (true) {
            // Looked up before reading: what was written until the recording ended is still read.
            Recorder.Rec r = RecordService.active();
            int n = in.read(buffer, offset, length);
            if (n > 0) {
                bytesTransferred(n);
                return n;
            }
            if (r == null || !r.channelId.equals(channelId)) return C.RESULT_END_OF_INPUT;
            if (!r.path.equals(path)) {  // the next part of a long recording
                if (new File(r.path).exists()) {
                    in.close();
                    path = r.path;
                    in = new RandomAccessFile(path, "r");
                }
                continue;
            }
            pause();
        }
    }

    private static void pause() throws IOException {
        if (RecordService.active() == null) throw new FileNotFoundException("the recording ended");
        try {
            Thread.sleep(50);
        } catch (InterruptedException e) {  // another channel, or the screen closed
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }
    }

    @Nullable
    @Override
    public Uri getUri() {
        return in == null ? null : URI;
    }

    @Override
    public void close() throws IOException {
        if (in == null) return;
        try {
            in.close();
        } finally {
            in = null;
            transferEnded();
        }
    }
}

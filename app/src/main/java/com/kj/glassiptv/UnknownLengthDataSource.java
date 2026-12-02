package com.kj.glassiptv;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Hides the server's Content-Length. Replay servers announce a fake multi-GB length; trusting it makes
 * the player jump to the "end" of the stream to read the duration, which the server never answers.
 */
@OptIn(markerClass = UnstableApi.class)
final class UnknownLengthDataSource implements DataSource {
    private final DataSource d;

    private UnknownLengthDataSource(DataSource d) {
        this.d = d;
    }

    static DataSource.Factory wrap(DataSource.Factory base) {
        return () -> new UnknownLengthDataSource(base.createDataSource());
    }

    @Override
    public void addTransferListener(@NonNull TransferListener l) {
        d.addTransferListener(l);
    }

    @Override
    public long open(@NonNull DataSpec spec) throws IOException {
        d.open(spec);
        return C.LENGTH_UNSET;
    }

    @Override
    public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
        return d.read(buffer, offset, length);
    }

    @Nullable
    @Override
    public Uri getUri() {
        return d.getUri();
    }

    @NonNull
    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return d.getResponseHeaders();
    }

    @Override
    public void close() throws IOException {
        d.close();
    }
}

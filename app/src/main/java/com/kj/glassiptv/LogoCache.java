package com.kj.glassiptv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.bumptech.glide.Glide;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.transition.Transition;

import java.util.HashSet;

/** Channel logos as plain Bitmaps for the canvas-drawn guide (copies, so Glide can recycle its own). */
final class LogoCache {
    private final LruCache<String, Bitmap> mem = new LruCache<>(300);
    private final HashSet<String> busy = new HashSet<>(), bad = new HashSet<>();
    private final Context ctx;
    private final Runnable onLoaded;
    private final Handler h = new Handler(Looper.getMainLooper());

    LogoCache(Context ctx, Runnable onLoaded) {
        this.ctx = ctx;
        this.onLoaded = onLoaded;
    }

    Bitmap get(String url, int w, int hgt) {
        if (url == null || url.isEmpty() || bad.contains(url)) return null;
        Bitmap b = mem.get(url);
        if (b != null) return b;
        if (busy.add(url)) {
            h.post(() -> Glide.with(ctx).asBitmap().load(url).fitCenter().into(new CustomTarget<Bitmap>(w, hgt) {
                @Override
                public void onResourceReady(@NonNull Bitmap res, @Nullable Transition<? super Bitmap> t) {
                    busy.remove(url);
                    Bitmap copy = res.copy(Bitmap.Config.ARGB_8888, false);
                    if (copy != null) mem.put(url, copy);
                    onLoaded.run();
                }

                @Override
                public void onLoadFailed(@Nullable Drawable d) {
                    busy.remove(url);
                    bad.add(url);
                }

                @Override
                public void onLoadCleared(@Nullable Drawable p) {
                }
            }));
        }
        return null;
    }
}

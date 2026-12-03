package com.kj.glassiptv;

import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.RequestManager;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Movie and series pictures, fetched at the size they are shown (TMDB keeps every picture in several sizes). */
final class Poster {
    static final String GRID = "w342", LARGE = "w500", WIDE = "w1280";
    private static final Pattern TMDB = Pattern.compile("https?://(?:image\\.tmdb\\.org|www\\.themoviedb\\.org|media\\.themoviedb\\.org)/t/p/[^/]+/([^/?]+\\.(?:jpg|jpeg|png|webp))(?:\\?.*)?",
            Pattern.CASE_INSENSITIVE);

    private Poster() {}

    static String sized(String url, String size) {
        Matcher m = TMDB.matcher(url);
        return m.matches() ? "https://image.tmdb.org/t/p/" + size + "/" + m.group(1) : url;
    }

    /**
     * @param w,h     the size to prepare the picture for. Fixed, because a recycled row can report the size of its
     *                last place, which showed only a zoomed-in middle part.
     * @param hide    hidden once the picture is there (the title, shown meanwhile and when there is none), or null
     */
    static void load(RequestManager rm, String url, String size, int w, int h, ImageView into, @Nullable View hide) {
        RequestListener<Drawable> l = new RequestListener<Drawable>() {
            @Override
            public boolean onLoadFailed(@Nullable GlideException e, Object m, @NonNull Target<Drawable> t, boolean first) {
                String why = "";
                if (e != null) for (Throwable x : e.getRootCauses()) why = x.getClass().getSimpleName()
                        + (x instanceof com.bumptech.glide.load.HttpException ? " " + ((com.bumptech.glide.load.HttpException) x).getStatusCode() : "");
                Log.w("GlassIPTV", "no picture from " + Http.host(String.valueOf(m)) + ": " + why);
                return false;
            }

            @Override
            public boolean onResourceReady(@NonNull Drawable r, @NonNull Object m, Target<Drawable> t, @NonNull DataSource d, boolean first) {
                if (hide != null) hide.setVisibility(View.GONE);
                return false;
            }
        };
        if (hide != null) hide.setVisibility(View.VISIBLE);
        String best = sized(url, size);
        RequestBuilder<Drawable> b = one(rm, best, w, h, l);
        if (!best.equals(url)) b = b.error(one(rm, url, w, h, l));
        b.into(into);
    }

    private static RequestBuilder<Drawable> one(RequestManager rm, String url, int w, int h, RequestListener<Drawable> l) {
        // Some picture servers take several seconds to answer.
        return rm.load(url).timeout(15_000).override(w, h).centerCrop().listener(l);
    }

    static void load(RequestManager rm, String url, String size, ImageView into) {
        String best = sized(url, size);
        RequestBuilder<Drawable> b = rm.load(best).timeout(15_000).centerCrop();
        if (!best.equals(url)) b = b.error(rm.load(url).timeout(15_000).centerCrop());
        b.into(into);
    }
}

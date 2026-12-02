package com.kj.glassiptv;

import android.app.Activity;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** The channels watched lately, as a row of cards over the bottom of the picture. */
final class RecentStrip {
    private final Activity a;
    private final Repo repo;
    private final Consumer<Channel> onPick;
    private final LinearLayout box;
    private final RecyclerView rv;
    private List<Channel> list = new ArrayList<>();
    private final Cards cards = new Cards();
    private final float d;

    RecentStrip(Activity a, Repo repo, Consumer<Channel> onPick) {
        this.a = a;
        this.repo = repo;
        this.onPick = onPick;
        d = a.getResources().getDisplayMetrics().density;
        box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(32), dp(14), dp(32), dp(18));
        TextView t = new TextView(a);
        t.setText("Recent channels");
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(18);
        t.setShadowLayer(6, 0, 0, 0xFF000000);
        t.setPadding(dp(8), 0, 0, dp(8));
        box.addView(t);
        rv = new RecyclerView(a);
        rv.setLayoutManager(new LinearLayoutManager(a, LinearLayoutManager.HORIZONTAL, false));
        rv.setItemAnimator(null);
        rv.setAdapter(cards);
        box.addView(rv, new LinearLayout.LayoutParams(-1, dp(138)));
        box.setVisibility(View.GONE);
        a.addContentView(box, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
    }

    boolean showing() {
        return box.getVisibility() == View.VISIBLE;
    }

    void show(List<Channel> l) {
        list = l;
        cards.notifyDataSetChanged();
        box.setBackgroundColor(Glass.panel(a));
        box.setVisibility(View.VISIBLE);
        box.bringToFront();
        rv.scrollToPosition(0);
        focusFirst(8);
    }

    void hide() {
        box.removeCallbacks(autoHide);
        box.setVisibility(View.GONE);
    }

    private final Runnable autoHide = this::hide;

    void bump() {
        box.removeCallbacks(autoHide);
        box.postDelayed(autoHide, 12_000);
    }

    private void focusFirst(int tries) {
        bump();
        rv.postDelayed(() -> {
            if (!showing()) return;
            RecyclerView.ViewHolder vh = rv.hasPendingAdapterUpdates() ? null : rv.findViewHolderForAdapterPosition(0);
            if (vh != null) vh.itemView.requestFocus();
            else if (tries > 0) focusFirst(tries - 1);
        }, 40);
    }

    private int dp(float v) {
        return Math.round(v * d);
    }

    private final class Cards extends RecyclerView.Adapter<Cards.VH> {
        final class VH extends RecyclerView.ViewHolder {
            final ImageView logo;
            final TextView name, now;
            Channel c;

            VH(LinearLayout v) {
                super(v);
                v.setOrientation(LinearLayout.VERTICAL);
                v.setGravity(Gravity.CENTER_HORIZONTAL);
                v.setBackgroundResource(R.drawable.vod_btn);
                v.setFocusable(true);
                v.setClickable(true);
                v.setPadding(dp(10), dp(10), dp(10), dp(8));
                RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(dp(168), dp(132));
                lp.setMargins(dp(5), dp(3), dp(5), dp(3));
                v.setLayoutParams(lp);
                logo = new ImageView(a);
                logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
                v.addView(logo, new LinearLayout.LayoutParams(dp(96), dp(42)));
                name = text(v, 14, 0xFFFFFFFF, dp(5));
                name.setSingleLine(false);
                name.setLines(2);
                now = text(v, 12, 0xFFE0E4EA, dp(2));
                v.setOnClickListener(x -> {
                    if (c == null) return;
                    hide();
                    onPick.accept(c);
                });
            }

            private TextView text(LinearLayout v, int size, int color, int top) {
                TextView t = new TextView(a);
                t.setTextSize(size);
                t.setTextColor(color);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                t.setGravity(Gravity.CENTER);
                t.setShadowLayer(5, 0, 0, 0xFF000000);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.topMargin = top;
                v.addView(t, lp);
                return t;
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new VH(new LinearLayout(a));
        }

        @Override
        public void onBindViewHolder(@NonNull VH vh, int pos) {
            Channel c = list.get(pos);
            vh.c = c;
            vh.name.setText(c.name);
            Programme p = repo.epg.now(c, System.currentTimeMillis());
            vh.now.setText(p == null ? String.valueOf(c.number) : p.title);
            if (c.logo.isEmpty()) {
                Glide.with(a).clear(vh.logo);
                vh.logo.setImageDrawable(null);
            } else Glide.with(a).load(c.logo).fitCenter().into(vh.logo);
        }

        @Override
        public int getItemCount() {
            return list.size();
        }
    }
}

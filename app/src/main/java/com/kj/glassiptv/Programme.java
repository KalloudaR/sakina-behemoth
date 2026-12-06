package com.kj.glassiptv;

final class Programme {
    final long start;
    long stop;
    final String title, desc;

    Programme(long start, long stop, String title, String desc) {
        this.start = start;
        this.stop = stop;
        this.title = title;
        this.desc = desc;
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, String> FOLDS = new java.util.concurrent.ConcurrentHashMap<>();
    private String folded;

    /** The title as search compares it, see {@link Vod#fold}. */
    String folded() {
        String f = folded;
        if (f == null) {
            // Many programmes share a title (repeats, the same show on several channels): one copy each.
            f = FOLDS.get(title);
            if (f == null) {
                f = Vod.fold(title);
                if (FOLDS.size() > 200_000) FOLDS.clear();
                FOLDS.put(title, f);
            }
            folded = f;
        }
        return f;
    }
}

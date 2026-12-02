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
}

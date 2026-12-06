package com.kj.glassiptv;

import java.util.Locale;

final class Channel {
    final String id, name, logo, group, url, epgId;
    /** Key into the guide: the tvg-id / epg_channel_id, or the normalised name when the playlist has none. */
    final String epgKey;
    /** The normalised name as a guide key: tried when the guide has nothing under the tvg-id (ids differ between lists and guides). */
    final String nameKey;
    final int number;
    /** Days of catch-up (replay) the provider keeps for this channel; 0 = none. */
    final int archiveDays;
    /** Xtream stream id (needed to build replay links); empty for M3U channels. */
    final String streamId;
    /** Id of the provider this channel belongs to ("p1", "p2"…), taken from its id. */
    final String prov;

    Channel(String id, int number, String name, String logo, String group, String url, String epgId) {
        this(id, number, name, logo, group, url, epgId, 0, "");
    }

    Channel(String id, int number, String name, String logo, String group, String url, String epgId, int archiveDays, String streamId) {
        this.archiveDays = Math.max(0, archiveDays);
        this.streamId = streamId == null ? "" : streamId;
        this.id = id;
        this.prov = Providers.owner(id);
        this.number = number;
        this.name = name == null ? "" : name.trim();
        this.logo = logo == null ? "" : logo.trim();
        this.group = group == null ? "" : group;
        this.url = url == null ? "" : url.trim();
        this.epgId = epgId == null ? "" : epgId.trim();
        this.nameKey = "name:" + Epg.norm(this.name);
        this.epgKey = this.epgId.isEmpty() ? nameKey : this.epgId.toLowerCase(Locale.ROOT);
    }

    /** The same channel under another id and number (combined lists). */
    Channel as(String newId, int newNumber) {
        return new Channel(newId, newNumber, name, logo, group, url, epgId, archiveDays, streamId);
    }
}

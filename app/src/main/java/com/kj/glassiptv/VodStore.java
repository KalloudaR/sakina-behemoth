package com.kj.glassiptv;

import android.content.Context;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** The movie and series lists kept on the device, so they open at once instead of being downloaded each time. */
final class VodStore {
    private static final int MAGIC = 0x42564F31;

    private VodStore() {}

    private static File file(Context c, String key) {
        return new File(c.getCacheDir(), "vod_" + key + ".bin");
    }

    static long age(Context c, String key) {
        long t = file(c, key).lastModified();
        return t == 0 ? Long.MAX_VALUE : System.currentTimeMillis() - t;
    }

    /** A fingerprint of the login the list belongs to: the login itself is not written. */
    private static byte[] mark(String sig) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(sig.getBytes(StandardCharsets.UTF_8));
    }

    // Each string: length (2 bytes; 0xFFFF for a 4 byte length) and UTF-8.
    private static void put(DataOutputStream o, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        if (b.length < 0xFFFF) o.writeShort(b.length);
        else {
            o.writeShort(0xFFFF);
            o.writeInt(b.length);
        }
        o.write(b);
    }

    private static String get(ByteBuffer b) {
        int n = b.getShort() & 0xFFFF;
        if (n == 0xFFFF) n = b.getInt();
        if (n < 0 || n > b.remaining()) throw new BufferUnderflowException();
        String s = new String(b.array(), b.position(), n, StandardCharsets.UTF_8);
        b.position(b.position() + n);
        return s;
    }

    private static int index(HashMap<String, Integer> map, List<String> list, String s) {
        Integer i = map.get(s);
        if (i == null) {
            i = list.size();
            map.put(s, i);
            list.add(s);
        }
        return i;
    }

    static void save(Context c, String key, String sig, Vod.Library lib) {
        File f = file(c, key), tmp = new File(f.getPath() + ".tmp");
        try {
            HashMap<String, Integer> cm = new HashMap<>(), pm = new HashMap<>();
            List<String> cats = new ArrayList<>(), parts = new ArrayList<>();
            for (String n : lib.cats.keySet()) index(cm, cats, n);
            try (OutputStream raw = new FileOutputStream(tmp);
                 DataOutputStream o = new DataOutputStream(new java.io.BufferedOutputStream(raw, 1 << 16))) {
                o.writeInt(MAGIC);
                o.write(mark(sig));
                // The tables (categories; beginnings of picture addresses, file types) first.
                for (Vod.Item it : lib.all) {
                    index(cm, cats, it.cat);
                    index(pm, parts, it.poster.substring(0, it.poster.lastIndexOf('/') + 1));
                    index(pm, parts, it.ext);
                }
                o.writeInt(cats.size());
                for (String s : cats) put(o, s);
                o.writeInt(parts.size());
                for (String s : parts) put(o, s);
                o.writeInt(lib.all.size());
                for (Vod.Item it : lib.all) {
                    put(o, Providers.raw(it.id));
                    put(o, it.name);
                    int cut = it.poster.lastIndexOf('/') + 1;
                    o.writeInt(pm.get(it.poster.substring(0, cut)));
                    put(o, it.poster.substring(cut));
                    o.writeInt(cm.get(it.cat));
                    o.writeInt(pm.get(it.ext));
                    put(o, it.rating);
                    o.writeLong(it.added);
                }
                o.writeInt(MAGIC);
            }
            if (!tmp.renameTo(f)) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                //noinspection ResultOfMethodCallIgnored
                tmp.renameTo(f);
            }
        } catch (Throwable t) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    /** The kept list, or null when there is none for this login. */
    static Vod.Library load(Context c, String key, String sig, String provider, boolean series) {
        File f = file(c, key);
        if (!f.exists()) return null;
        try {
            byte[] all;
            try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
                all = new byte[(int) r.length()];
                r.readFully(all);
            }
            ByteBuffer b = ByteBuffer.wrap(all);
            if (b.getInt() != MAGIC) return null;
            byte[] m = new byte[32];
            b.get(m);
            if (!MessageDigest.isEqual(m, mark(sig))) return null;
            String[] cats = new String[b.getInt()];
            for (int i = 0; i < cats.length; i++) cats[i] = get(b);
            String[] parts = new String[b.getInt()];
            for (int i = 0; i < parts.length; i++) parts[i] = get(b);
            Vod.Library lib = new Vod.Library();
            for (String n : cats) lib.cats.put(n, new ArrayList<>());
            int n = b.getInt();
            lib.all.ensureCapacity(n);
            for (int i = 0; i < n; i++) {
                String id = get(b), name = get(b);
                String poster = parts[b.getInt()];
                poster += get(b);
                String cat = cats[b.getInt()], ext = parts[b.getInt()], rating = get(b);
                Vod.Item it = new Vod.Item(series, Providers.scope(provider, id), name, poster, cat, ext, rating, b.getLong());
                lib.all.add(it);
                lib.byId.put(it.id, it);
                lib.cats.get(cat).add(it);
            }
            if (b.getInt() != MAGIC) return null;
            lib.cats.values().removeIf(List::isEmpty);
            return lib.all.isEmpty() ? null : lib;
        } catch (Throwable t) {
            return null;  // damaged or too large: download it again
        }
    }
}

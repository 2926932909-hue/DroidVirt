package com.droidvirt.emulator.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashMap;

/** Linux/Android newc cpio (070701 / 070702) parser and serializer. Produces exact 110-byte headers. */
public final class Cpio {
    public static final class Entry {
        public String name;
        public long mode = 0100644L;
        public long uid;
        public long gid;
        public long nlink = 1;
        public long rdevMajor;
        public long rdevMinor;
        public byte[] data;

        public Entry(String name, long mode, byte[] data) {
            this.name = name;
            this.mode = mode;
            this.data = data != null ? data : new byte[0];
            if ((mode & 0170000L) == 0040000L) this.nlink = 2;
        }
        public boolean isDir() { return (mode & 0170000L) == 0040000L; }
    }

    private Cpio() {}

    public static boolean isNewc(byte[] d) {
        return isNewcAt(d, 0);
    }

    /** Parses entries until the first TRAILER!!! record (so trailing bootconfig bytes are ignored). */
    public static LinkedHashMap<String, Entry> parse(byte[] data) throws IOException {
        LinkedHashMap<String, Entry> map = new LinkedHashMap<>();
        int pos = 0;
        while (pos + 110 <= data.length) {
            if (!isNewcAt(data, pos)) {
                int p = pos;
                while (p < data.length && data[p] == 0) p++;
                if (p + 110 <= data.length && isNewcAt(data, p)) {
                    pos = p;
                } else {
                    break;
                }
            }
            long[] f = new long[13];
            for (int i = 0; i < 13; i++) f[i] = hexField(data, pos + 6 + i * 8);
            long mode = f[1], uid = f[2], gid = f[3], nlink = f[4];
            long filesize = f[6], rdevmaj = f[9], rdevmin = f[10], namesize = f[11];
            if (namesize <= 0 || namesize > 65536 || filesize < 0 || filesize > (1L << 30)) {
                throw new IOException("cpio 记录长度非法于偏移 " + pos);
            }
            int nameStart = pos + 110;
            int nameEnd = (int) (nameStart + namesize - 1);
            String name = new String(data, nameStart, nameEnd - nameStart, StandardCharsets.UTF_8);
            long dsLong = align4(nameStart + namesize);
            long nextLong = align4(dsLong + filesize);
            if (dsLong + filesize > data.length || nextLong > Integer.MAX_VALUE) {
                throw new IOException("cpio 文件体越界: " + name);
            }
            int ds = (int) dsLong;
            pos = (int) nextLong;
            if ("TRAILER!!!".equals(name)) break;
            name = normalize(name);
            if (name.isEmpty() || ".".equals(name)) continue;
            Entry e = new Entry(name, mode, java.util.Arrays.copyOfRange(data, ds, ds + (int) filesize));
            e.uid = uid;
            e.gid = gid;
            e.nlink = Math.max(1, nlink);
            e.rdevMajor = rdevmaj;
            e.rdevMinor = rdevmin;
            map.put(name, e);
        }
        return map;
    }

    static String normalize(String name) {
        if (name == null) return "";
        while (name.startsWith("./")) name = name.substring(2);
        while (name.startsWith("/")) name = name.substring(1);
        if (name.equals("..") || name.startsWith("../") || name.contains("/../")) {
            throw new IllegalArgumentException("非法 cpio 路径: " + name);
        }
        return name;
    }

    /** Builds a single newc archive terminated by one TRAILER!!! and 512-byte zero padding. */
    public static byte[] build(Collection<Entry> entries) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(4 * 1024 * 1024);
        long ino = 1;
        for (Entry e : entries) {
            String norm = normalize(e.name);
            if (norm.isEmpty()) continue;
            byte[] body = e.data != null ? e.data : new byte[0];
            byte[] nb = (norm + "\0").getBytes(StandardCharsets.UTF_8);
            writeRecord(out, ino++, e.mode, e.uid, e.gid, Math.max(1, e.nlink), body.length,
                    e.rdevMajor, e.rdevMinor, nb, body);
        }
        byte[] tnb = "TRAILER!!!\0".getBytes(StandardCharsets.US_ASCII);
        writeRecord(out, ino, 0755, 0, 0, 1, 0, 0, 0, tnb, new byte[0]);
        while (out.size() % 512 != 0) out.write(0);
        return out.toByteArray();
    }

    private static void writeRecord(ByteArrayOutputStream out, long ino, long mode, long uid, long gid,
                                    long nlink, long filesize, long rdevmaj, long rdevmin,
                                    byte[] nb, byte[] body) {
        StringBuilder sb = new StringBuilder(110).append("070701");
        long[] f = {ino, mode, uid, gid, nlink, 0, filesize, 0, 0, rdevmaj, rdevmin, nb.length, 0};
        for (long v : f) sb.append(String.format("%08x", v & 0xffffffffL));
        byte[] hdr = sb.toString().getBytes(StandardCharsets.US_ASCII);
        out.write(hdr, 0, hdr.length);
        out.write(nb, 0, nb.length);
        pad4(out);
        out.write(body, 0, body.length);
        pad4(out);
    }

    private static void pad4(ByteArrayOutputStream out) {
        while (out.size() % 4 != 0) out.write(0);
    }

    private static long align4(long v) { return (v + 3L) & ~3L; }

    private static boolean isNewcAt(byte[] d, int pos) {
        if (pos < 0 || pos + 6 > d.length) return false;
        return d[pos] == '0' && d[pos + 1] == '7' && d[pos + 2] == '0' && d[pos + 3] == '7'
                && d[pos + 4] == '0' && (d[pos + 5] == '1' || d[pos + 5] == '2');
    }

    private static long hexField(byte[] d, int off) throws IOException {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            int c = d[off + i] & 0xff;
            int h = Character.digit((char) c, 16);
            if (h < 0) throw new IOException("cpio 十六进制头字段损坏");
            v = (v << 4) | h;
        }
        return v;
    }
}

package com.droidvirt.emulator.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;

/** Pure-Java LZ4 legacy (0x184C2102) + LZ4 frame (0x184D2204) + gzip + uncompressed decoder. */
public final class Lz4Legacy {
    public static final int LEGACY_MAGIC = 0x184C2102;
    public static final int FRAME_MAGIC = 0x184D2204;
    private static final int MAX_OUTPUT = 768 * 1024 * 1024;

    private Lz4Legacy() {}

    private static final class Out {
        byte[] b;
        int size;
        Out(int initial) { b = new byte[Math.max(4096, initial)]; }
        void ensure(int extra) throws IOException {
            if (extra < 0 || (long) size + extra > MAX_OUTPUT) throw new IOException("解压后数据过大（超过 768MB 保护上限）");
            int need = size + extra;
            if (need > b.length) {
                int nl = Math.max(need, b.length + b.length / 2);
                if (nl > MAX_OUTPUT) nl = MAX_OUTPUT;
                b = Arrays.copyOf(b, nl);
            }
        }
        void putByte(int v) throws IOException { ensure(1); b[size++] = (byte) v; }
        void put(byte[] src, int off, int len) throws IOException {
            ensure(len);
            System.arraycopy(src, off, b, size, len);
            size += len;
        }
        void copyMatch(int dist, int len) throws IOException {
            if (dist <= 0 || dist > size) throw new IOException("LZ4 偏移非法: dist=" + dist + " size=" + size);
            ensure(len);
            int src = size - dist;
            for (int i = 0; i < len; i++) b[size++] = b[src + i];
        }
        byte[] toByteArray() { return Arrays.copyOf(b, size); }
    }

    public static boolean isCompressed(byte[] d) {
        if (d == null || d.length < 4) return false;
        long m = ByteUtils.le32(d, 0);
        return m == LEGACY_MAGIC || m == FRAME_MAGIC;
    }

    public static byte[] decompressAuto(byte[] d) throws IOException {
        if (d == null || d.length < 2) throw new IOException("ramdisk 数据为空");
        if (ByteUtils.le32(d, 0) == LEGACY_MAGIC) return decompressLegacy(d);
        if (ByteUtils.le32(d, 0) == FRAME_MAGIC) return decompressFrame(d);
        if ((d[0] & 0xff) == 0x1f && (d[1] & 0xff) == 0x8b) return decompressGzip(d);
        if (d.length >= 6) {
            String m = new String(d, 0, 6, java.nio.charset.StandardCharsets.US_ASCII);
            if ("070701".equals(m) || "070702".equals(m)) return d;
        }
        String hex = String.format("%02x%02x%02x%02x", d[0], d[1], d[2], d[3]);
        throw new IOException("不支持的 ramdisk 压缩格式（头 " + hex + "，支持 lz4/lz4 legacy/gzip/未压缩 cpio）");
    }

    public static byte[] decompressGzip(byte[] d) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(65536, d.length * 3));
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(d))) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) {
                bos.write(buf, 0, n);
                if (bos.size() > MAX_OUTPUT) throw new IOException("gzip 解压超过 768MB 上限");
            }
        }
        return bos.toByteArray();
    }

    public static byte[] decompressLegacy(byte[] data) throws IOException {
        int pos = 4;
        Out out = new Out(data.length * 2);
        while (pos + 4 <= data.length) {
            long bsizeL = ByteUtils.le32(data, pos) & 0xffffffffL; // LZ4 legacy block size is little-endian
            pos += 4;
            if (bsizeL == 0) break;
            if (bsizeL > Integer.MAX_VALUE || pos + bsizeL > data.length) {
                throw new IOException("LZ4 legacy 块长度越界: " + bsizeL);
            }
            int end = (int) (pos + bsizeL);
            decodeBlock(data, pos, end, out);
            pos = end;
        }
        return out.toByteArray();
    }

    public static byte[] decompressFrame(byte[] data) throws IOException {
        int pos = 4;
        if (pos + 4 > data.length) throw new IOException("LZ4 frame 头不完整");
        int flg = data[pos] & 0xff;
        pos += 2; // FLG + BD
        if ((flg & 0x08) != 0) pos += 8; // content size
        if ((flg & 0x01) != 0) pos += 4; // dict id
        pos += 1; // header checksum
        Out out = new Out(data.length * 3);
        while (pos + 4 <= data.length) {
            long bh = ByteUtils.le32(data, pos);
            pos += 4;
            if (bh == 0) break; // EndMark
            boolean uncompressed = (bh & 0x80000000L) != 0;
            int bs = (int) (bh & 0x7fffffffL);
            if (bs <= 0 || bs > 128 * 1024 * 1024 || pos + bs > data.length) {
                throw new IOException("LZ4 frame 块长度非法: " + bs);
            }
            if (uncompressed) {
                out.put(data, pos, bs);
            } else {
                decodeBlock(data, pos, pos + bs, out);
            }
            pos += bs;
            if ((flg & 0x10) != 0) pos += 4; // block checksum
        }
        return out.toByteArray();
    }

    static void decodeBlock(byte[] src, int sOff, int sEnd, Out out) throws IOException {
        int pos = sOff;
        while (pos < sEnd) {
            int tok = src[pos++] & 0xff;
            int lit = tok >>> 4;
            if (lit == 15) {
                int x;
                do {
                    if (pos >= sEnd) throw new IOException("LZ4 字面量长度截断");
                    x = src[pos++] & 0xff;
                    lit += x;
                } while (x == 255);
            }
            if (lit < 0 || pos + lit > sEnd) throw new IOException("LZ4 字面量越界");
            out.put(src, pos, lit);
            pos += lit;
            if (pos >= sEnd) break; // last sequence contains literals only
            if (pos + 2 > sEnd) throw new IOException("LZ4 偏移截断");
            int dist = (src[pos] & 0xff) | ((src[pos + 1] & 0xff) << 8);
            pos += 2;
            int ml = tok & 0x0f;
            if (ml == 15) {
                int x;
                do {
                    if (pos >= sEnd) throw new IOException("LZ4 匹配长度截断");
                    x = src[pos++] & 0xff;
                    ml += x;
                } while (x == 255);
            }
            out.copyMatch(dist, ml + 4);
        }
    }
}

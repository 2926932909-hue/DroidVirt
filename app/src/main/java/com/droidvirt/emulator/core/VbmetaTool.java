package com.droidvirt.emulator.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** AVB vbmeta verification/hashtree flag helper. Offsets per libavb / avbtool.py. */
public final class VbmetaTool {
    private static final byte[] MAGIC = "AVB0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] FOOTER_MAGIC = "AVBf".getBytes(StandardCharsets.US_ASCII);
    private static final int FLAGS_OFFSET = 120; // inside 256-byte AvbVBMetaImageHeader
    private static final int FLAG_HASHTREE_DISABLED = 1;
    private static final int FLAG_VERIFICATION_DISABLED = 2;

    private VbmetaTool() {}

    /** Writes a copy of src with verification + hashtree disabled. Returns new flags value. */
    public static int disableFlags(File src, File dst) throws IOException {
        if (src == null || !src.isFile()) throw new IOException("vbmeta 文件不存在");
        dst.getParentFile().mkdirs();
        try (java.io.InputStream in = new FileInputStream(src); FileOutputStream out = new FileOutputStream(dst)) {
            ByteUtils.copyTo(in, out);
        }
        long len = dst.length();
        long vbmetaOffset = -1;
        try (RandomAccessFile raf = new RandomAccessFile(dst, "rw")) {
            if (len >= 256) {
                byte[] start = ByteUtils.readAt(raf, 0, 4);
                if (startsWith(start, MAGIC)) vbmetaOffset = 0;
            }
            if (vbmetaOffset < 0 && len >= 64) {
                byte[] footer = ByteUtils.readAt(raf, len - 64, 64);
                if (startsWith(footer, FOOTER_MAGIC)) {
                    long candidate = ByteUtils.be64(footer, 20);
                    if (candidate >= 0 && candidate + 256 <= len) {
                        byte[] magicAt = ByteUtils.readAt(raf, candidate, 4);
                        if (startsWith(magicAt, MAGIC)) vbmetaOffset = candidate;
                    }
                }
            }
            if (vbmetaOffset < 0) {
                throw new IOException("未找到 AVB0 头或 AVBf 尾，无法作为 vbmeta 镜像使用");
            }
            byte[] oldFlagsBytes = ByteUtils.readAt(raf, vbmetaOffset + FLAGS_OFFSET, 4);
            int oldFlags = (int) ByteUtils.be32(oldFlagsBytes, 0);
            int newFlags = oldFlags | FLAG_HASHTREE_DISABLED | FLAG_VERIFICATION_DISABLED;
            byte[] nb = new byte[4];
            ByteUtils.putBe32(nb, 0, newFlags);
            raf.seek(vbmetaOffset + FLAGS_OFFSET);
            raf.write(nb);
            return newFlags;
        }
    }

    /** Creates a standalone AVB0 vbmeta image with verification disabled (algorithm NONE), padded to sizeBytes. */
    public static void writeMinimalDisabledVbmeta(File dst, long sizeBytes) throws IOException {
        if (sizeBytes < 4096) sizeBytes = 4096;
        sizeBytes = ByteUtils.alignUp(sizeBytes, 4096);
        dst.getParentFile().mkdirs();
        try (RandomAccessFile raf = new RandomAccessFile(dst, "rw")) {
            raf.setLength(0);
            byte[] h = new byte[256];
            System.arraycopy(MAGIC, 0, h, 0, 4);
            ByteUtils.putBe32(h, 4, 1); // required libavb major 1
            ByteUtils.putBe32(h, 8, 0); // minor 0
            // auth block size @12 = 0, aux block size @20 = 0, algorithm NONE @28 = 0
            ByteUtils.putBe32(h, 120, FLAG_HASHTREE_DISABLED | FLAG_VERIFICATION_DISABLED);
            byte[] rel = "avbtool 1.1.0".getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(rel, 0, h, 128, rel.length);
            raf.seek(0);
            raf.write(h);
            raf.setLength(sizeBytes);
        }
    }

    public static long readFlags(File f) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = f.length();
            long off = -1;
            if (len >= 256 && startsWith(ByteUtils.readAt(raf, 0, 4), MAGIC)) off = 0;
            if (off < 0 && len >= 64) {
                byte[] ft = ByteUtils.readAt(raf, len - 64, 64);
                if (startsWith(ft, FOOTER_MAGIC)) off = ByteUtils.be64(ft, 20);
            }
            if (off < 0) throw new IOException("无 vbmeta 结构");
            return ByteUtils.be32(ByteUtils.readAt(raf, off + FLAGS_OFFSET, 4), 0);
        }
    }

    private static boolean startsWith(byte[] a, byte[] b) {
        if (a == null || a.length < b.length) return false;
        for (int i = 0; i < b.length; i++) if (a[i] != b[i]) return false;
        return true;
    }
}

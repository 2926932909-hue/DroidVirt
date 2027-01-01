package com.droidvirt.emulator.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Arrays;

/** Android sparse image (magic 0xED26FF3A) to raw conversion; non-sparse files are copied raw. */
public final class SparseImage {
    private static final long SPARSE_MAGIC = 0xED26FF3AL;
    private static final int CHUNK_RAW = 0xCAC1;
    private static final int CHUNK_FILL = 0xCAC2;
    private static final int CHUNK_DONT_CARE = 0xCAC3;
    private static final int CHUNK_CRC32 = 0xCAC4;

    private SparseImage() {}

    public static boolean isSparse(File f) {
        if (f == null || !f.isFile() || f.length() < 28) return false;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            byte[] h = ByteUtils.readAt(raf, 0, 4);
            return ByteUtils.le32(h, 0) == SPARSE_MAGIC;
        } catch (Exception e) {
            return false;
        }
    }

    /** Returns the raw image File (converts sparse into dst if needed, otherwise returns src). */
    public static File ensureRaw(File src, File dst) throws IOException {
        if (!isSparse(src)) return src;
        dst.getParentFile().mkdirs();
        try (RandomAccessFile in = new RandomAccessFile(src, "r");
             RandomAccessFile out = new RandomAccessFile(dst, "rw")) {
            byte[] hdr = ByteUtils.readAt(in, 0, 28);
            if (ByteUtils.le32(hdr, 0) != SPARSE_MAGIC) throw new IOException("不是 Android sparse 镜像");
            int hdrSz = (int) ((ByteUtils.le32(hdr, 8) & 0xffff) << 16 >> 16);
            int chunkHdrSz = (int) (ByteUtils.le32(hdr, 10) & 0xffff);
            long blkSz = ByteUtils.le32(hdr, 12);
            long totalBlks = ByteUtils.le32(hdr, 16);
            long totalChunks = ByteUtils.le32(hdr, 20);
            if (hdrSz < 28 || chunkHdrSz < 12 || blkSz <= 0 || blkSz > 64 * 1024 * 1024) {
                throw new IOException("sparse 镜像头参数非法");
            }
            out.setLength(0);
            long pos = hdrSz;
            long outBlock = 0;
            byte[] fillVal = new byte[4];
            byte[] copyBuf = new byte[1024 * 1024];
            for (long i = 0; i < totalChunks; i++) {
                in.seek(pos);
                byte[] ch = ByteUtils.readAt(in, 0, chunkHdrSz);
                int type = (int) (ByteUtils.le32(ch, 0) & 0xffff);
                long chunkBlocks = ByteUtils.le32(ch, 4);
                long totalSize = ByteUtils.le32(ch, 8);
                long dataBytes = totalSize - chunkHdrSz;
                if (totalSize < chunkHdrSz) throw new IOException("sparse chunk 长度非法");
                long outPos = outBlock * blkSz;
                if (outPos + chunkBlocks * blkSz > totalBlks * blkSz + blkSz) {
                    throw new IOException("sparse 块数超出声明总数");
                }
                if (type == CHUNK_RAW) {
                    in.seek(pos + chunkHdrSz);
                    out.seek(outPos);
                    long left = chunkBlocks * blkSz;
                    while (left > 0) {
                        int n = in.read(copyBuf, 0, (int) Math.min(copyBuf.length, left));
                        if (n < 0) throw new IOException("sparse raw chunk 数据截断");
                        out.write(copyBuf, 0, n);
                        left -= n;
                    }
                } else if (type == CHUNK_FILL) {
                    in.seek(pos + chunkHdrSz);
                    byte[] fv = ByteUtils.readAt(in, 0, 4);
                    byte[] pattern = new byte[4096];
                    for (int k = 0; k < 4096; k += 4) System.arraycopy(fv, 0, pattern, k, 4);
                    out.seek(outPos);
                    long bytesLeft = chunkBlocks * blkSz;
                    while (bytesLeft > 0) {
                        int w = (int) Math.min(pattern.length, bytesLeft);
                        out.write(pattern, 0, w);
                        bytesLeft -= w;
                    }
                } else if (type == CHUNK_DONT_CARE) {
                    // leave hole (sparse)
                } else if (type == CHUNK_CRC32) {
                    // checksum chunk: data section is 4-byte CRC, skip it without advancing output blocks?
                    // AOSP libsparse: CRC32 chunk has chunk_blocks = 0; only advance when chunkBlocks > 0 below.
                } else {
                    throw new IOException("未知 sparse chunk 类型 0x" + Integer.toHexString(type));
                }
                if (type != CHUNK_CRC32) outBlock += chunkBlocks;
                pos += totalSize;
            }
            out.setLength(totalBlks * blkSz);
        }
        return dst;
    }
}

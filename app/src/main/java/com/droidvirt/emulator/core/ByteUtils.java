package com.droidvirt.emulator.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.zip.CRC32;

public final class ByteUtils {
    private ByteUtils() {}

    public static long alignUp(long value, long alignment) {
        if (alignment <= 0) throw new IllegalArgumentException("alignment must be > 0");
        long rem = value % alignment;
        return rem == 0 ? value : value + (alignment - rem);
    }

    public static long le32(byte[] b, int off) {
        return ((long) b[off] & 0xffL)
                | (((long) b[off + 1] & 0xffL) << 8)
                | (((long) b[off + 2] & 0xffL) << 16)
                | (((long) b[off + 3] & 0xffL) << 24);
    }

    public static long le64(byte[] b, int off) {
        return le32(b, off) | (le32(b, off + 4) << 32);
    }

    public static long be32(byte[] b, int off) {
        return (((long) b[off] & 0xffL) << 24)
                | (((long) b[off + 1] & 0xffL) << 16)
                | (((long) b[off + 2] & 0xffL) << 8)
                | ((long) b[off + 3] & 0xffL);
    }

    public static long be64(byte[] b, int off) {
        return (be32(b, off) << 32) | be32(b, off + 4);
    }

    public static void putLe32(byte[] b, int off, long v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    public static void putLe64(byte[] b, int off, long v) {
        putLe32(b, off, v);
        putLe32(b, off + 4, v >>> 32);
    }

    public static void putBe32(byte[] b, int off, long v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }

    public static void putBe64(byte[] b, int off, long v) {
        putBe32(b, off, v >>> 32);
        putBe32(b, off + 4, v);
    }

    public static void putAscii(byte[] b, int off, int len, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
        int n = Math.min(len, bytes.length);
        System.arraycopy(bytes, 0, b, off, n);
    }

    public static String cstr(byte[] b, int off, int len) {
        int end = off;
        int max = Math.min(b.length, off + len);
        while (end < max && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8).trim();
    }

    public static long crc32(byte[] data, int off, int len) {
        CRC32 c = new CRC32();
        c.update(data, off, len);
        return c.getValue();
    }

    public static byte[] readAt(RandomAccessFile raf, long pos, int len) throws IOException {
        if (pos < 0) throw new IOException("negative file offset");
        raf.seek(pos);
        byte[] out = new byte[len];
        int total = 0;
        while (total < len) {
            int n = raf.read(out, total, len - total);
            if (n < 0) break;
            total += n;
        }
        if (total < len) {
            byte[] exact = new byte[total];
            System.arraycopy(out, 0, exact, 0, total);
            return exact;
        }
        return out;
    }

    public static void copyFully(InputStream in, OutputStream out, long maxBytes) throws IOException {
        byte[] buf = new byte[256 * 1024];
        long left = maxBytes;
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) break;
            out.write(buf, 0, n);
            left -= n;
        }
    }

    public static long copyTo(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[256 * 1024];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
            total += n;
        }
        return total;
    }

    /** Copies a file into a sparse destination by skipping all-zero blocks. */
    public static long copySparse(RandomAccessFile in, long pos, File dst, long bytes) throws IOException {
        dst.getParentFile().mkdirs();
        try (RandomAccessFile out = new RandomAccessFile(dst, "rw")) {
            out.setLength(0);
            byte[] buf = new byte[1024 * 1024];
            byte[] zero = new byte[buf.length];
            long written = 0;
            while (written < bytes) {
                int want = (int) Math.min(buf.length, bytes - written);
                in.seek(pos + written);
                int got = 0;
                while (got < want) {
                    int r = in.read(buf, got, want - got);
                    if (r < 0) break;
                    got += r;
                }
                if (got <= 0) {
                    out.setLength(bytes);
                    return written;
                }
                boolean allZero = true;
                for (int i = 0; i < got; i++) {
                    if (buf[i] != zero[i]) { allZero = false; break; }
                }
                if (allZero) {
                    out.seek(out.getFilePointer() + got);
                } else {
                    out.write(buf, 0, got);
                }
                written += got;
            }
            out.setLength(bytes);
            return written;
        }
    }

    public static String sha256Short(File file) {
        try (InputStream in = new FileInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) sb.append(String.format("%02x", digest[i]));
            return sb.toString();
        } catch (Exception e) {
            return "unknown";
        }
    }

    public static String humanBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024L * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format("%.1f MB", bytes / 1048576.0);
        return String.format("%.2f GB", bytes / 1073741824.0);
    }
}

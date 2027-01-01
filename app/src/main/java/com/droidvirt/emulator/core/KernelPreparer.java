package com.droidvirt.emulator.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Conservative kernel preparer: only decompress outer gzip/LZ4 magic, never slice into uncompressed binaries. */
public final class KernelPreparer {
    public static final class Result {
        public File kernelFile;
        public boolean is32BitArm = false;
        public boolean changed = false;
        public String summary = "";
        byte[] preparedBytes;
    }

    private KernelPreparer() {}

    public static Result prepare(File rawKernel, File outFile) throws IOException {
        byte[] raw = readAllBytes(rawKernel, 256 * 1024 * 1024);
        Result r = analyzeBytes(raw);
        boolean validDecomp = r.changed && r.preparedBytes != null
                && r.preparedBytes.length >= 4096 && r.preparedBytes.length <= 256L * 1024 * 1024;
        if (validDecomp) {
            r.changed = true;
            r.kernelFile = outFile;
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(r.preparedBytes);
            }
            if (!outFile.isFile() || outFile.length() != r.preparedBytes.length || outFile.length() == 0) {
                r.changed = false;
                r.kernelFile = rawKernel;
                r.summary += "（写出校验失败，回退原始内核）";
            }
        } else {
            r.changed = false;
            r.kernelFile = rawKernel;
            if (r.summary.length() == 0) r.summary = raw.length > 0 ? "原始未压缩内核，直接交付 QEMU" : "空内核文件";
        }
        return r;
    }

    public static Result analyze(byte[] raw) { return analyzeBytes(raw); }

    private static Result analyzeBytes(byte[] raw) {
        Result r = new Result();
        byte[] cur = raw;
        StringBuilder notes = new StringBuilder();

        for (int pass = 0; pass < 2; pass++) {
            if (isGzip(cur) || isLz4(cur)) {
                try {
                    byte[] dec = Lz4Legacy.decompressAuto(cur);
                    if (dec != null && dec.length > 4096 && dec.length < 256L * 1024 * 1024) {
                        cur = dec;
                        notes.append(pass == 0 ? "外层压缩内核已自动解压" : " -> 第二层压缩已解压");
                        continue;
                    }
                } catch (Exception ignored) {}
            }
            break;
        }

        boolean arm64 = isArm64Image(cur);
        int elfMachine = elfMachine(cur);
        if (elfMachine == 183) arm64 = true;
        r.preparedBytes = cur;
        r.is32BitArm = !arm64;
        r.changed = (cur != raw);

        if (!r.changed) {
            r.summary = arm64 ? "未压缩 ARM64 Image（ARMd 魔数匹配，未做改动）" : "未压缩/非 ARM64 魔数内核（原样保留，32 位兼容引导）";
        } else {
            r.summary = notes + "；" + (arm64 ? "ARM64 内核" : "32 位 ARM 内核（自动使用 cortex-a15 与 GICv2）")
                    + "，解压后 " + ByteUtils.humanBytes(cur.length);
        }
        return r;
    }

    static boolean isGzip(byte[] b) {
        return b != null && b.length >= 3 && (b[0] & 0xff) == 0x1f && (b[1] & 0xff) == 0x8b && (b[2] & 0xff) == 8;
    }
    static boolean isLz4(byte[] b) {
        return b != null && b.length >= 4 && (ByteUtils.le32(b, 0) == Lz4Legacy.LEGACY_MAGIC || ByteUtils.le32(b, 0) == Lz4Legacy.FRAME_MAGIC);
    }
    static boolean isArm64Image(byte[] b) {
        return b != null && b.length >= 64 && b[56] == 'A' && b[57] == 'R' && b[58] == 'M' && b[59] == 'd';
    }
    static boolean isElf(byte[] b) {
        return b != null && b.length >= 64 && b[0] == 0x7f && b[1] == 'E' && b[2] == 'L' && b[3] == 'F';
    }
    static int elfMachine(byte[] b) {
        if (!isElf(b)) return -1;
        int m = (b[18] & 0xff) | ((b[19] & 0xff) << 8);
        return (m == 183 || m == 40) ? m : -1;
    }

    private static byte[] readAllBytes(File f, int maxBytes) throws IOException {
        long len = f.length();
        if (len > maxBytes) throw new IOException("内核文件过大: " + len);
        byte[] d = new byte[(int) len];
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            raf.readFully(d);
        }
        return d;
    }
}

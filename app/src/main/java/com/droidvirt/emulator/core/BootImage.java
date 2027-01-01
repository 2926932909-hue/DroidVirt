package com.droidvirt.emulator.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java Android boot image (ANDROID!) and vendor boot (VNDRBOOT) reader.
 * Offsets verified against AOSP system/tools/mkbootimg include/bootimg/bootimg.h (packed structs):
 * - boot v0: header_size 1632, cmdline @64 len 512, extra_cmdline @608 len 1024, header_version @40
 * - boot v1/v2: recovery_dtbo_size @1632, header_size @1644, dtb_size @1648
 * - boot v3/v4: kernel_size @8, ramdisk_size @12, header_size @20, header_version @40, cmdline @44 len 512 + extra 1024
 * - vendor v3/v4: page_size @12, ramdisk_size @24, cmdline @28, header_size @2096, dtb_size @2100
 * - vendor v4: table_size @2112, entry_num @2116, entry_size @2120, bootconfig_size @2124
 */
public final class BootImage {
    public static final String BOOT_MAGIC = "ANDROID!";
    public static final String VENDOR_MAGIC = "VNDRBOOT";

    public static final class Entry {
        public long size;
        public long offsetInSection;
        public long type;
        public String name;
    }

    public static final class Info {
        public boolean vendor;
        public int headerVersion;
        public int pageSize;
        public long headerSize;
        public long kernelSize;
        public long ramdiskSize;
        public long secondSize;
        public long dtbSize;
        public long kernelOffset;
        public long ramdiskOffset;
        public long tableSize;
        public long entryNum;
        public long entrySize;
        public long tableOffset;
        public long bootconfigSize;
        public long bootconfigOffset;
        public String name = "";
        public String cmdline = "";
        public final List<Entry> vendorEntries = new ArrayList<>();
    }

    private BootImage() {}

    public static boolean isBootImage(File f) {
        try {
            if (f == null || !f.isFile() || f.length() < 44) return false;
            try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                byte[] m = ByteUtils.readAt(raf, 0, 8);
                String s = new String(m, StandardCharsets.US_ASCII);
                return BOOT_MAGIC.equals(s) || VENDOR_MAGIC.equals(s);
            }
        } catch (Exception e) {
            return false;
        }
    }

    public static Info read(File file) throws IOException {
        if (file == null || !file.isFile() || file.length() < 64) throw new IOException("镜像不存在或过小: " + file);
        byte[] h;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            h = ByteUtils.readAt(raf, 0, (int) Math.min(8192, file.length()));
        }
        Info info = parseHeader(h, file.length(), file.getName());
        if (info.vendor && info.headerVersion >= 4 && info.entryNum > 0 && info.entrySize >= 108
                && info.entrySize <= 4096 && info.entryNum <= 512
                && info.tableOffset + info.entryNum * info.entrySize <= file.length()) {
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                int total = (int) Math.min(info.tableSize, info.entryNum * info.entrySize);
                byte[] table = ByteUtils.readAt(raf, info.tableOffset, total);
                for (int i = 0; i < info.entryNum; i++) {
                    int o = i * (int) info.entrySize;
                    if (o + 108 > table.length) break;
                    Entry e = new Entry();
                    e.size = ByteUtils.le32(table, o);
                    e.offsetInSection = ByteUtils.le32(table, o + 4);
                    e.type = ByteUtils.le32(table, o + 8);
                    e.name = ByteUtils.cstr(table, o + 12, 32);
                    info.vendorEntries.add(e);
                }
            }
        }
        return info;
    }

    public static Info parseHeader(byte[] h, long fileLen, String label) throws IOException {
        String magic = new String(h, 0, 8, StandardCharsets.US_ASCII);
        Info info = new Info();
        if (BOOT_MAGIC.equals(magic)) {
            info.vendor = false;
            int hvRaw = (int) ByteUtils.le32(h, 40);
            if (hvRaw < 0 || hvRaw > 4) hvRaw = 0; // legacy v0 images store dt_size (dtb size) at offset 40
            info.headerVersion = hvRaw;
            int hv = info.headerVersion;
            if (hv <= 2) {
                info.pageSize = (int) ByteUtils.le32(h, 36);
                if (info.pageSize < 512 || info.pageSize > 65536 || (info.pageSize & (info.pageSize - 1)) != 0) {
                    throw new IOException(label + ": 非法 page_size=" + info.pageSize);
                }
                info.kernelSize = ByteUtils.le32(h, 8);
                info.ramdiskSize = ByteUtils.le32(h, 16);
                info.secondSize = ByteUtils.le32(h, 24);
                info.name = ByteUtils.cstr(h, 48, 16);
                info.cmdline = joinNonEmpty(ByteUtils.cstr(h, 64, 512), ByteUtils.cstr(h, 608, 1024));
                info.headerSize = hv >= 1 ? ByteUtils.le32(h, 1644) : 1632;
                if (info.headerSize < 1632 || info.headerSize > 65536) info.headerSize = 1632;
                info.dtbSize = hv >= 2 ? ByteUtils.le32(h, 1648) : 0;
                info.kernelOffset = ByteUtils.alignUp(Math.max(info.pageSize, info.headerSize), info.pageSize);
            } else {
                info.pageSize = 4096;
                info.headerSize = ByteUtils.le32(h, 20);
                if (info.headerSize < 1580 || info.headerSize > 65536) info.headerSize = hv == 3 ? 1580 : 1584;
                info.kernelSize = ByteUtils.le32(h, 8);
                info.ramdiskSize = ByteUtils.le32(h, 12);
                info.cmdline = joinNonEmpty(ByteUtils.cstr(h, 44, 512), ByteUtils.cstr(h, 44 + 512, 1024));
                info.kernelOffset = ByteUtils.alignUp(info.headerSize, 4096);
            }
            info.ramdiskOffset = ByteUtils.alignUp(info.kernelOffset + info.kernelSize, info.pageSize);
            checkRange(fileLen, info.kernelOffset, info.kernelSize, label, "kernel");
            checkRange(fileLen, info.ramdiskOffset, info.ramdiskSize, label, "ramdisk");
            return info;
        }

        if (VENDOR_MAGIC.equals(magic)) {
            info.vendor = true;
            info.headerVersion = (int) ByteUtils.le32(h, 8);
            if (info.headerVersion < 3 || info.headerVersion > 4) {
                throw new IOException(label + ": 不支持的 vendor_boot 版本 " + info.headerVersion);
            }
            info.pageSize = (int) ByteUtils.le32(h, 12);
            if (info.pageSize < 512 || info.pageSize > 65536) info.pageSize = 4096;
            info.ramdiskSize = ByteUtils.le32(h, 24);
            info.cmdline = ByteUtils.cstr(h, 28, 2048);
            info.headerSize = ByteUtils.le32(h, 2096);
            if (info.headerSize < 2100 || info.headerSize > 65536) info.headerSize = info.headerVersion >= 4 ? 2128 : 2112;
            info.dtbSize = ByteUtils.le32(h, 2100);
            info.ramdiskOffset = ByteUtils.alignUp(info.headerSize, info.pageSize);
            long afterRamdisk = ByteUtils.alignUp(info.ramdiskOffset + info.ramdiskSize, info.pageSize);
            info.tableOffset = ByteUtils.alignUp(afterRamdisk + info.dtbSize, info.pageSize);
            if (info.headerVersion >= 4 && h.length >= 2128) {
                info.tableSize = ByteUtils.le32(h, 2112);
                info.entryNum = ByteUtils.le32(h, 2116);
                info.entrySize = ByteUtils.le32(h, 2120);
                info.bootconfigSize = ByteUtils.le32(h, 2124);
                info.bootconfigOffset = ByteUtils.alignUp(info.tableOffset + info.tableSize, info.pageSize);
            }
            checkRange(fileLen, info.ramdiskOffset, info.ramdiskSize, label, "vendor ramdisk section");
            return info;
        }
        throw new IOException(label + ": 找不到 ANDROID! 或 VNDRBOOT 魔数（不是 boot/vendor_boot 镜像）");
    }

    private static String joinNonEmpty(String a, String b) {
        if (a.isEmpty()) return b;
        if (b.isEmpty()) return a;
        return a + " " + b;
    }

    private static void checkRange(long fileLen, long off, long size, String label, String what) throws IOException {
        if (size < 0 || off < 0 || off + size > fileLen) {
            throw new IOException(label + ": " + what + " 超出文件长度（偏移 " + off + "，大小 " + size + "，文件 " + fileLen + "）");
        }
    }

    public static void extractKernel(File bootImage, File outKernel) throws IOException {
        Info info = read(bootImage);
        if (info.vendor) throw new IOException("vendor_boot 不包含内核");
        if (info.kernelSize <= 0) throw new IOException("boot 镜像 kernel_size 为 0（请指定独立内核 Image）");
        outKernel.getParentFile().mkdirs();
        try (RandomAccessFile raf = new RandomAccessFile(bootImage, "r");
             java.io.BufferedOutputStream out = new java.io.BufferedOutputStream(new FileOutputStream(outKernel))) {
            raf.seek(info.kernelOffset);
            copyRange(raf, info.kernelSize, out);
        }
    }

    /** Generic ramdisk first, then vendor ramdisks (skips recovery entries when includeRecovery=false). */
    public static void appendRamdisks(File image, OutputStream out, boolean includeRecovery, long[] totalWritten) throws IOException {
        Info info = read(image);
        if (!info.vendor) {
            if (info.ramdiskSize > 0) {
                writeSlice(image, info.ramdiskOffset, info.ramdiskSize, out);
                if (totalWritten != null) totalWritten[0] += info.ramdiskSize;
            }
            return;
        }
        long sectionSize = info.ramdiskSize;
        boolean usedTable = false;
        for (Entry e : info.vendorEntries) {
            if (!includeRecovery && e.type == 2) continue;
            if (e.size <= 0) continue;
            if (e.offsetInSection + e.size > sectionSize) {
                throw new IOException(image.getName() + ": vendor ramdisk 表项超出 section 范围: " + e.name);
            }
            writeSlice(image, info.ramdiskOffset + e.offsetInSection, e.size, out);
            if (totalWritten != null) totalWritten[0] += e.size;
            usedTable = true;
        }
        if (!usedTable && sectionSize > 0) {
            writeSlice(image, info.ramdiskOffset, sectionSize, out);
            if (totalWritten != null) totalWritten[0] += sectionSize;
        }
    }

    private static void writeSlice(File file, long offset, long size, OutputStream out) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(offset);
            copyRange(raf, size, out);
        }
    }

    private static void copyRange(RandomAccessFile raf, long size, OutputStream out) throws IOException {
        byte[] buf = new byte[262144];
        long left = size;
        while (left > 0) {
            int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) throw new IOException("读取镜像提前结束");
            out.write(buf, 0, n);
            left -= n;
        }
    }
}

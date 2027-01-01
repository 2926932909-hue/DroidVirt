package com.droidvirt.emulator.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds a single merged uncompressed cpio initrd for QEMU -initrd direct kernel boot:
 * vendor non-recovery fragments + optional extra ramdisk + generic (patched or stock) ramdisk,
 * followed by vendor_boot bootconfig + 20-byte #BOOTCONFIG trailer when present.
 */
public final class RamdiskMerger {
    public static final class Result {
        public String bootCmdline = "";
        public String vendorCmdline = "";
        public String cmdline = "";
        public int entryCount;
        public long outputSize;
        public boolean hasBootconfig;
        public int fstabRewrittenCount;
    }

    private RamdiskMerger() {}

    public static Result build(File genericBoot, File vendorBoot, File extraRamdisk,
                               boolean includeRecovery, File outInitrd) throws IOException {
        if (genericBoot == null || !genericBoot.isFile()) {
            throw new IOException("未找到通用 boot/init_boot 镜像，请先在分区设置里导入 boot 镜像");
        }
        BootImage.Info bi = BootImage.read(genericBoot);
        if (bi.vendor) throw new IOException("指定为通用 boot 的镜像却是 VNDRBOOT vendor_boot");

        List<byte[]> vendorBlobs = new ArrayList<>();
        String vcmd = "";
        byte[] bootconfig = null;
        if (vendorBoot != null && vendorBoot.isFile()) {
            byte[] head = readSlice(vendorBoot, 0, 8);
            String magic = new String(head, StandardCharsets.US_ASCII);
            if (BootImage.VENDOR_MAGIC.equals(magic)) {
                BootImage.Info vi = BootImage.read(vendorBoot);
                vcmd = vi.cmdline != null ? vi.cmdline : "";
                List<byte[]> fromTable = new ArrayList<>();
                Set<String> seenSlices = new LinkedHashSet<>();
                for (BootImage.Entry e : vi.vendorEntries) {
                    if (!includeRecovery && e.type == 2) continue;
                    if (e.type == 3) continue; // DLKM module fragments not needed for first stage
                    if (e.size <= 0) continue;
                    String key = e.offsetInSection + ":" + e.size;
                    if (!seenSlices.add(key)) continue;
                    if (e.offsetInSection < 0 || e.offsetInSection + e.size > vi.ramdiskSize) {
                        throw new IOException("vendor_boot 表项超出 ramdisk 区: " + e.name);
                    }
                    fromTable.add(readSlice(vendorBoot, vi.ramdiskOffset + e.offsetInSection, e.size));
                }
                if (fromTable.isEmpty() && vi.ramdiskSize > 0) {
                    fromTable.add(readSlice(vendorBoot, vi.ramdiskOffset, vi.ramdiskSize));
                }
                vendorBlobs.addAll(fromTable);
                if (vi.bootconfigSize > 0 && vi.bootconfigOffset + vi.bootconfigSize <= vendorBoot.length()) {
                    bootconfig = readSlice(vendorBoot, vi.bootconfigOffset, vi.bootconfigSize);
                }
            } else {
                // Allow a raw/compressed ramdisk file supplied in the vendor slot
                vendorBlobs.add(readAll(vendorBoot));
            }
        }

        LinkedHashMap<String, Cpio.Entry> merged = new LinkedHashMap<>();
        for (byte[] blob : vendorBlobs) mergeRamdiskBytes(blob, merged);
        if (extraRamdisk != null && extraRamdisk.isFile()) {
            mergeRamdiskBytes(readAll(extraRamdisk), merged);
        }
        if (bi.ramdiskSize > 0) {
            mergeRamdiskBytes(readSlice(genericBoot, bi.ramdiskOffset, bi.ramdiskSize), merged);
        }

        // Ensure implicit parent directory entries exist so Linux unpacks children cleanly
        int fstabFixed = FstabFixer.applyToCpio(merged);
        List<Cpio.Entry> entries = new ArrayList<>(merged.values());
        Set<String> names = new LinkedHashSet<>(merged.keySet());
        List<Cpio.Entry> dirsToAdd = new ArrayList<>();
        for (String name : new ArrayList<>(names)) {
            int slash = name.indexOf('/');
            while (slash > 0) {
                String parent = name.substring(0, slash);
                if (names.add(parent)) {
                    dirsToAdd.add(new Cpio.Entry(parent, 0040755L, new byte[0]));
                }
                slash = name.indexOf('/', slash + 1);
            }
        }
        // Put parent directories before regular entries by prepending
        List<Cpio.Entry> ordered = new ArrayList<>(dirsToAdd);
        ordered.addAll(entries);
        byte[] cpioArchive = Cpio.build(ordered);

        ByteArrayOutputStream finalOut = new ByteArrayOutputStream(cpioArchive.length + (bootconfig != null ? bootconfig.length + 64 : 0));
        finalOut.write(cpioArchive, 0, cpioArchive.length);
        Result res = new Result();
        if (bootconfig != null && bootconfig.length > 0) {
            while (finalOut.size() % 4 != 0) finalOut.write(0);
            finalOut.write(bootconfig, 0, bootconfig.length);
            long sum = 0;
            for (byte b : bootconfig) sum += (b & 0xff);
            byte[] trailer = new byte[20];
            ByteUtils.putLe32(trailer, 0, bootconfig.length);
            ByteUtils.putLe32(trailer, 4, sum & 0xffffffffL);
            byte[] magic = "#BOOTCONFIG\n".getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(magic, 0, trailer, 8, 12);
            finalOut.write(trailer, 0, trailer.length);
            res.hasBootconfig = true;
        }

        outInitrd.getParentFile().mkdirs();
        try (FileOutputStream fos = new FileOutputStream(outInitrd)) {
            fos.write(finalOut.toByteArray());
        }
        res.fstabRewrittenCount = fstabFixed;
        res.bootCmdline = bi.cmdline != null ? bi.cmdline : "";
        res.vendorCmdline = vcmd;
        res.cmdline = sanitizeCmdline(res.bootCmdline + " " + res.vendorCmdline);
        res.entryCount = ordered.size();
        res.outputSize = outInitrd.length();
        return res;
    }

    /** Strips ForceNormalBoot (which pivots into /first_stage_ramdisk and breaks non-recovery merged boot). */
    public static String sanitizeCmdline(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String tok : raw.trim().split("\\s+")) {
            if (tok.isEmpty()) continue;
            if (tok.startsWith("androidboot.force_normal_boot=")) continue;
            sb.append(tok).append(' ');
        }
        return sb.toString().trim();
    }

    private static void mergeRamdiskBytes(byte[] rawCompressed, Map<String, Cpio.Entry> target) throws IOException {
        byte[] raw = Lz4Legacy.decompressAuto(rawCompressed);
        Map<String, Cpio.Entry> parsed = Cpio.parse(raw);
        for (Map.Entry<String, Cpio.Entry> e : parsed.entrySet()) {
            target.put(e.getKey(), e.getValue());
        }
    }

    static byte[] readSlice(File f, long offset, long size) throws IOException {
        if (offset < 0 || size < 0 || size > 768L * 1024 * 1024 || offset + size > f.length()) {
            throw new IOException("读取镜像区间越界: off=" + offset + " size=" + size + " fileLen=" + f.length());
        }
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.seek(offset);
            byte[] out = new byte[(int) size];
            int total = 0;
            while (total < out.length) {
                int n = raf.read(out, total, out.length - total);
                if (n < 0) throw new IOException("读取镜像提前结束: " + f.getName());
                total += n;
            }
            return out;
        }
    }

    private static byte[] readAll(File f) throws IOException {
        return readSlice(f, 0, f.length());
    }
}

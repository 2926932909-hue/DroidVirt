package com.droidvirt.emulator.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Minimal protective-MBR + GPT 1.0 creator/reader and raw partition image flasher. */
public final class GptDisk {
    public static final long SECTOR = 512;
    public static final int NUM_ENTRIES = 128;
    public static final int ENTRY_SIZE = 128;
    public static final long ALIGN_SECTORS = 2048; // 1 MiB alignment

    private static final byte[] LINUX_FS_GUID = new byte[]{
            (byte) 0xaf, 0x3d, 0x63, 0x0f, (byte) 0x83, (byte) 0x84, 0x72, 0x47,
            (byte) 0x8e, 0x79, 0x3d, 0x69, (byte) 0xd8, 0x47, 0x7d, (byte) 0xe4
    };

    public static final class Spec {
        public final String name;
        public final long sizeBytes;
        public Spec(String name, long sizeBytes) { this.name = name; this.sizeBytes = sizeBytes; }
    }

    public static final class Partition {
        public String name;
        public long firstLba;
        public long lastLba;
        public byte[] typeGuid;
        public byte[] uniqueGuid;
        public long sizeBytes() { return (lastLba - firstLba + 1) * SECTOR; }
    }

    private GptDisk() {}

    public static File create(File diskFile, List<Spec> specs) throws IOException {
        if (specs.isEmpty()) throw new IllegalArgumentException("GPT 至少需要一个分区");
        long cursor = ALIGN_SECTORS;
        long[] starts = new long[specs.size()];
        long[] lens = new long[specs.size()];
        for (int i = 0; i < specs.size(); i++) {
            long bytes = Math.max(1024L * 1024, specs.get(i).sizeBytes);
            long sectors = ByteUtils.alignUp((bytes + SECTOR - 1) / SECTOR, ALIGN_SECTORS);
            starts[i] = cursor;
            lens[i] = sectors;
            cursor += sectors;
        }
        long totalSectors = ByteUtils.alignUp(cursor + 2048, ALIGN_SECTORS) + 34;
        long lastUsable = totalSectors - 34;
        byte[] diskGuid = randomGuidBytes();

        try (RandomAccessFile raf = new RandomAccessFile(diskFile, "rw")) {
            raf.setLength(0);
            raf.setLength(totalSectors * SECTOR); // sparse logical size
            byte[] protectiveMbr = new byte[512];
            protectiveMbr[446] = 0;
            protectiveMbr[450] = (byte) 0xEE;
            ByteUtils.putLe32(protectiveMbr, 454, 1);
            ByteUtils.putLe32(protectiveMbr, 458, Math.min(0xFFFFFFFFL, totalSectors - 1));
            protectiveMbr[510] = (byte) 0x55;
            protectiveMbr[511] = (byte) 0xAA;
            raf.seek(0);
            raf.write(protectiveMbr);

            byte[] entries = new byte[NUM_ENTRIES * ENTRY_SIZE];
            for (int i = 0; i < specs.size(); i++) {
                writeEntry(entries, i * ENTRY_SIZE, specs.get(i).name, starts[i], starts[i] + lens[i] - 1);
            }
            long entriesCrc = ByteUtils.crc32(entries, 0, entries.length);

            // Primary entries at LBA 2..33, backup at totalSectors-33..totalSectors-2
            raf.seek(2 * SECTOR);
            raf.write(entries);
            raf.seek((totalSectors - 33) * SECTOR);
            raf.write(entries);

            byte[] primaryHeader = buildHeader(1, lastUsable, 2, totalSectors - 1, diskGuid, entriesCrc);
            raf.seek(SECTOR);
            raf.write(primaryHeader);
            byte[] backupHeader = buildHeader(totalSectors - 1, lastUsable, totalSectors - 33, 1, diskGuid, entriesCrc);
            raf.seek((totalSectors - 1) * SECTOR);
            raf.write(backupHeader);
        }
        return diskFile;
    }

    private static byte[] buildHeader(long currentLba, long lastUsable, long entryStartLba, long backupLba, byte[] diskGuid, long entriesCrc) {
        byte[] h = new byte[512];
        ByteUtils.putAscii(h, 0, 8, "EFI PART");
        ByteUtils.putLe32(h, 8, 0x00010000L);
        ByteUtils.putLe32(h, 12, 92);
        // CRC at 16 initially zero
        ByteUtils.putLe64(h, 24, currentLba);
        ByteUtils.putLe64(h, 32, backupLba);
        ByteUtils.putLe64(h, 40, ALIGN_SECTORS);
        ByteUtils.putLe64(h, 48, lastUsable);
        System.arraycopy(diskGuid, 0, h, 56, 16);
        ByteUtils.putLe64(h, 72, entryStartLba);
        ByteUtils.putLe32(h, 80, NUM_ENTRIES);
        ByteUtils.putLe32(h, 84, ENTRY_SIZE);
        ByteUtils.putLe32(h, 88, entriesCrc);
        long headerCrc = ByteUtils.crc32(h, 0, 92);
        ByteUtils.putLe32(h, 16, headerCrc);
        return h;
    }

    private static void writeEntry(byte[] entries, int off, String name, long firstLba, long lastLba) {
        System.arraycopy(LINUX_FS_GUID, 0, entries, off, 16);
        byte[] ug = randomGuidBytes();
        System.arraycopy(ug, 0, entries, off + 16, 16);
        ByteUtils.putLe64(entries, off + 32, firstLba);
        ByteUtils.putLe64(entries, off + 40, lastLba);
        byte[] nameBytes = name.substring(0, Math.min(36, name.length())).getBytes(StandardCharsets.UTF_16LE);
        System.arraycopy(nameBytes, 0, entries, off + 56, Math.min(72, nameBytes.length));
    }

    private static byte[] randomGuidBytes() {
        UUID u = UUID.randomUUID();
        byte[] b = new byte[16];
        ByteUtils.putLe32(b, 0, u.getMostSignificantBits() >>> 32);
        ByteUtils.putLe32(b, 4, u.getMostSignificantBits() & 0xffffffffL); // simple unique 16 bytes
        long lo = u.getLeastSignificantBits();
        for (int i = 0; i < 8; i++) b[8 + i] = (byte) (lo >>> (56 - i * 8));
        return b;
    }

    public static List<Partition> read(File diskFile) throws IOException {
        List<Partition> out = new ArrayList<>();
        if (!diskFile.isFile()) throw new IOException("磁盘文件不存在: " + diskFile);
        long totalSectors = diskFile.length() / SECTOR;
        try (RandomAccessFile raf = new RandomAccessFile(diskFile, "r")) {
            byte[] hdr = ByteUtils.readAt(raf, SECTOR, 512);
            if (hdr.length < 92 || !"EFI PART".equals(new String(hdr, 0, 8, StandardCharsets.US_ASCII))) {
                return out; // no GPT
            }
            long entryLba = ByteUtils.le64(hdr, 72);
            long num = ByteUtils.le32(hdr, 80);
            long esz = ByteUtils.le32(hdr, 84);
            if (esz < 128 || esz > 4096 || num > 65536) throw new IOException("GPT 条目参数非法");
            long maxBytes = num * esz;
            if (maxBytes > 16 * 1024 * 1024) throw new IOException("GPT 表过大");
            byte[] raw = ByteUtils.readAt(raf, entryLba * SECTOR, (int) maxBytes);
            for (int i = 0; i < num; i++) {
                int off = (int) (i * esz);
                if (off + 128 > raw.length) break;
                boolean allZero = true;
                for (int j = 0; j < 16; j++) if (raw[off + j] != 0) { allZero = false; break; }
                if (allZero) continue;
                Partition p = new Partition();
                p.typeGuid = Arrays.copyOfRange(raw, off, off + 16);
                p.uniqueGuid = Arrays.copyOfRange(raw, off + 16, off + 32);
                p.firstLba = ByteUtils.le64(raw, off + 32);
                p.lastLba = ByteUtils.le64(raw, off + 40);
                if (p.firstLba <= 0 || p.lastLba < p.firstLba || p.lastLba >= totalSectors) continue;
                int end = 56;
                while (end < 128 && !(raw[off + end] == 0 && raw[off + end + 1] == 0)) end += 2;
                p.name = new String(raw, off + 56, Math.max(0, end - 56), StandardCharsets.UTF_16LE).trim();
                out.add(p);
            }
        }
        return out;
    }

    public static Map<String, Partition> readByName(File diskFile) throws IOException {
        Map<String, Partition> map = new LinkedHashMap<>();
        for (Partition p : read(diskFile)) {
            if (!map.containsKey(p.name)) map.put(p.name, p);
        }
        return map;
    }

    public static long writePartition(File diskFile, Partition p, File image, boolean zeroTail) throws IOException {
        if (!image.isFile()) throw new IOException("分区镜像不存在: " + image);
        if (image.length() > p.sizeBytes()) {
            throw new IOException("镜像 " + image.getName() + "（" + ByteUtils.humanBytes(image.length())
                    + "）超过分区 " + p.name + " 容量（" + ByteUtils.humanBytes(p.sizeBytes()) + "）");
        }
        long written = 0;
        try (FileInputStream in = new FileInputStream(image);
             RandomAccessFile raf = new RandomAccessFile(diskFile, "rw")) {
            raf.seek(p.firstLba * SECTOR);
            byte[] buf = new byte[262144];
            int n;
            while ((n = in.read(buf)) != -1) {
                raf.write(buf, 0, n);
                written += n;
            }
            if (zeroTail && p.sizeBytes() <= 512L * 1024 * 1024) {
                byte[] zeros = new byte[262144];
                long remain = p.sizeBytes() - written;
                while (remain > 0) {
                    int w = (int) Math.min(zeros.length, remain);
                    raf.write(zeros, 0, w);
                    remain -= w;
                }
            }
        }
        return written;
    }

    public static File extractPartition(File diskFile, Partition p, File outFile, long maxBytes) throws IOException {
        long bytes = p.sizeBytes();
        if (maxBytes > 0 && bytes > maxBytes) bytes = maxBytes;
        try (RandomAccessFile raf = new RandomAccessFile(diskFile, "r")) {
            ByteUtils.copySparse(raf, p.firstLba * SECTOR, outFile, bytes);
        }
        return outFile;
    }
}

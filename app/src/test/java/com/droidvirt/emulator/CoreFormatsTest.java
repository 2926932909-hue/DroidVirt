package com.droidvirt.emulator;

import com.droidvirt.emulator.core.BootImage;
import com.droidvirt.emulator.core.ByteUtils;
import com.droidvirt.emulator.core.Cpio;
import com.droidvirt.emulator.core.GptDisk;
import com.droidvirt.emulator.core.FstabFixer;
import com.droidvirt.emulator.core.ImageDoctor;
import com.droidvirt.emulator.core.KernelPreparer;
import com.droidvirt.emulator.core.Lz4Legacy;
import com.droidvirt.emulator.core.QemuArgs;
import com.droidvirt.emulator.core.RamdiskMerger;
import com.droidvirt.emulator.core.Sdat2Img;
import com.droidvirt.emulator.core.VbmetaTool;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import static org.junit.Assert.*;

public class CoreFormatsTest {

    private File tempFile(String name) throws IOException {
        File d = new File(System.getProperty("java.io.tmpdir"), "droidvirt_test_" + System.nanoTime());
        d.mkdirs();
        d.deleteOnExit();
        File f = new File(d, name);
        f.deleteOnExit();
        return f;
    }

    private static void writeFile(File f, byte[] b) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(f)) { fos.write(b); }
    }

    /** Builds a single valid LZ4 legacy block containing literal-only sequences (for testing our decoder). */
    private static byte[] lz4LegacyLiteralOnly(byte[] raw, int chunk) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{0x02, 0x21, 0x4c, 0x18}, 0, 4);
        int pos = 0;
        while (pos < raw.length) {
            int n = Math.min(chunk, raw.length - pos);
            byte[] block = encodeLiteralBlock(raw, pos, n);
            byte[] hdr = new byte[4];
            ByteUtils.putLe32(hdr, 0, block.length);
            out.write(hdr, 0, 4);
            out.write(block, 0, block.length);
            pos += n;
        }
        out.write(new byte[4], 0, 4); // end mark
        return out.toByteArray();
    }

    private static byte[] encodeLiteralBlock(byte[] raw, int off, int len) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int litNib = Math.min(len, 15);
        b.write(litNib << 4); // token: literal length in high nibble, match length = 0 (unused on last seq)
        if (len >= 15) {
            int rem = len - 15;
            while (rem >= 255) { b.write(255); rem -= 255; }
            b.write(rem);
        }
        b.write(raw, off, len);
        return b.toByteArray();
    }

    @Test public void testCpioRoundTrip() throws IOException {
        byte[] initBytes = new byte[270000];
        for (int i = 0; i < initBytes.length; i++) initBytes[i] = (byte) (i * 31);
        List<Cpio.Entry> list = new ArrayList<>();
        list.add(new Cpio.Entry("system", 0040755L, new byte[0]));
        list.add(new Cpio.Entry("system/etc", 0040755L, new byte[0]));
        list.add(new Cpio.Entry("system/etc/fstab.virtio", 0100644L, "root /data".getBytes(StandardCharsets.UTF_8)));
        list.add(new Cpio.Entry("init", 0100755L, initBytes));
        byte[] bin = Cpio.build(list);
        assertEquals(0, bin.length % 512);
        assertTrue(Cpio.isNewc(bin));
        LinkedHashMap<String, Cpio.Entry> parsed = Cpio.parse(bin);
        assertEquals(4, parsed.size());
        assertNotNull(parsed.get("system/etc/fstab.virtio"));
        assertArrayEquals(initBytes, parsed.get("init").data);
        assertTrue(parsed.get("system").isDir());
    }

    @Test public void testLz4LegacyDecompress() throws IOException {
        byte[] cpio = Cpio.build(Arrays.asList(new Cpio.Entry("hello.txt", 0100644L, "DroidVirt 启动测试".getBytes(StandardCharsets.UTF_8))));
        byte[] comp = lz4LegacyLiteralOnly(cpio, 70000);
        assertTrue(Lz4Legacy.isCompressed(comp));
        byte[] dec = Lz4Legacy.decompressAuto(comp);
        LinkedHashMap<String, Cpio.Entry> m = Cpio.parse(dec);
        assertEquals("DroidVirt 启动测试", new String(m.get("hello.txt").data, StandardCharsets.UTF_8));

        // gzip path
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(gz)) { g.write(cpio); }
        assertArrayEquals(cpio, Lz4Legacy.decompressAuto(gz.toByteArray()));

        // raw cpio passthrough
        assertArrayEquals(cpio, Lz4Legacy.decompressAuto(cpio));
    }

    @Test public void testLz4LegacyOverlappingMatch() throws Exception {
        // Manually craft one block: 3 literals "abc" then match dist=3 len=10 (token match nibble 6 -> len=6+4=10) then last literals "XYZ"
        byte[] block = new byte[]{ (byte)0x30|6, 'a', 'b', 'c', 3, 0, (byte)0x30, 'X', 'Y', 'Z' };
        byte[] hdr = new byte[4]; ByteUtils.putLe32(hdr, 0, block.length);
        byte[] magic = new byte[]{2, 0x21, 0x4c, 0x18};
        byte[] end = new byte[4];
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.write(magic); all.write(hdr); all.write(block); all.write(end);
        byte[] dec = Lz4Legacy.decompressLegacy(all.toByteArray());
        assertEquals("abc" + "abcabcabca" + "XYZ", new String(dec, StandardCharsets.US_ASCII));
    }

    @Test public void testBootV4HeaderAndKernelExtraction() throws IOException {
        byte[] kernel = new byte[5000];
        kernel[0] = 0x4d; kernel[1] = 0x5a; // MZ magic like ARM64 Linux Image
        byte[] ramdisk = Cpio.build(Arrays.asList(new Cpio.Entry("init", 0100755L, "init".getBytes())));

        byte[] hdr = new byte[1584];
        ByteUtils.putAscii(hdr, 0, 8, "ANDROID!");
        ByteUtils.putLe32(hdr, 8, kernel.length);
        ByteUtils.putLe32(hdr, 12, ramdisk.length);
        ByteUtils.putLe32(hdr, 20, 1584);
        ByteUtils.putLe32(hdr, 36, 4096);
        ByteUtils.putLe32(hdr, 40, 4);
        ByteUtils.putAscii(hdr, 44, 512, "console=tty0 bootconfig");

        int koff = 4096;
        int roff = (int) ByteUtils.alignUp(koff + kernel.length, 4096);
        byte[] full = new byte[roff + ramdisk.length];
        System.arraycopy(hdr, 0, full, 0, hdr.length);
        System.arraycopy(kernel, 0, full, koff, kernel.length);
        System.arraycopy(ramdisk, 0, full, roff, ramdisk.length);

        File bootFile = tempFile("boot.img");
        writeFile(bootFile, full);
        assertTrue(BootImage.isBootImage(bootFile));
        BootImage.Info info = BootImage.read(bootFile);
        assertFalse(info.vendor);
        assertEquals(4, info.headerVersion);
        assertEquals(kernel.length, info.kernelSize);
        assertEquals(ramdisk.length, info.ramdiskSize);
        assertTrue(info.cmdline.contains("console=tty0"));

        File kOut = tempFile("kernel");
        BootImage.extractKernel(bootFile, kOut);
        assertEquals(kernel.length, kOut.length());
    }

    @Test public void testVbmetaFlags() throws IOException {
        File src = tempFile("vbmeta.img");
        byte[] vb = new byte[2048];
        ByteUtils.putAscii(vb, 0, 4, "AVB0");
        ByteUtils.putBe32(vb, 120, 0x10); // pre-existing flag bit
        writeFile(src, vb);
        File dst = tempFile("vbmeta_disabled.img");
        VbmetaTool.disableFlags(src, dst);
        assertEquals(0x13L, VbmetaTool.readFlags(dst));
    }

    @Test public void testGptCreateWriteExtract() throws IOException {
        File disk = tempFile("vda.raw");
        List<GptDisk.Spec> specs = new ArrayList<>();
        specs.add(new GptDisk.Spec("EFI", 4L * 1024 * 1024));
        specs.add(new GptDisk.Spec("boot", 8L * 1024 * 1024));
        specs.add(new GptDisk.Spec("vendor_boot", 16L * 1024 * 1024));
        GptDisk.create(disk, specs);

        List<GptDisk.Partition> parts = GptDisk.read(disk);
        assertEquals(3, parts.size());
        Map<String, GptDisk.Partition> byName = GptDisk.readByName(disk);
        assertTrue(byName.containsKey("vendor_boot"));

        byte[] pattern = new byte[65536];
        for (int i = 0; i < pattern.length; i++) pattern[i] = (byte) (i & 0x5a);
        File img = tempFile("boot_part.img");
        writeFile(img, pattern);
        GptDisk.writePartition(disk, byName.get("boot"), img, true);
        File extracted = tempFile("extracted.img");
        GptDisk.extractPartition(disk, GptDisk.readByName(disk).get("boot"), extracted, pattern.length);
        assertArrayEquals(pattern, readAll(extracted));
    }

    private static byte[] readAll(File f) throws IOException {
        byte[] b = new byte[(int) f.length()];
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            int off = 0;
            while (off < b.length) { int n = in.read(b, off, b.length - off); if (n < 0) break; off += n; }
        }
        return b;
    }

    @Test public void testRamdiskMergerOverridesAndBootconfig() throws IOException {
        // Vendor cpio: init="vendor", fstab present, bootconfig text
        List<Cpio.Entry> vendorEntries = new ArrayList<>();
        vendorEntries.add(new Cpio.Entry("init", 0100755L, "vendor".getBytes()));
        vendorEntries.add(new Cpio.Entry("system/etc/fstab.virtio", 0100644L, "vda /".getBytes()));
        byte[] vCpio = lz4LegacyLiteralOnly(Cpio.build(vendorEntries), 65536);

        // Generic boot cpio: init="magisk-init" (should override vendor), plus Magisk module file
        List<Cpio.Entry> genEntries = new ArrayList<>();
        genEntries.add(new Cpio.Entry("init", 0100755L, "magisk-init".getBytes()));
        genEntries.add(new Cpio.Entry(".backup/.magisk", 0100644L, "magisk".getBytes()));
        byte[] gCpio = lz4LegacyLiteralOnly(Cpio.build(genEntries), 65536);

        // Build synthetic boot v4
        File bootF = tempFile("boot.img");
        byte[] hdr = new byte[1584];
        ByteUtils.putAscii(hdr, 0, 8, "ANDROID!");
        ByteUtils.putLe32(hdr, 8, 1024); // kernel size
        ByteUtils.putLe32(hdr, 12, gCpio.length);
        ByteUtils.putLe32(hdr, 20, 1584);
        ByteUtils.putLe32(hdr, 36, 4096);
        ByteUtils.putLe32(hdr, 40, 4);
        ByteUtils.putAscii(hdr, 44, 512, "bootopt=64S1,32S1");
        int roff = (int) ByteUtils.alignUp(4096 + 1024, 4096);
        byte[] bFull = new byte[roff + gCpio.length];
        System.arraycopy(hdr, 0, bFull, 0, hdr.length);
        System.arraycopy(gCpio, 0, bFull, roff, gCpio.length);
        writeFile(bootF, bFull);

        // Build synthetic vendor_boot v4 with 1 PLATFORM entry and bootconfig
        File vbF = tempFile("vendor_boot.img");
        byte[] bootconfig = "androidboot.hardware=virtio\nandroidboot.fstab_suffix=virtio\n".getBytes(StandardCharsets.UTF_8);
        int page = 2048;
        int entrySize = 108;
        int tableSize = entrySize; // 1 entry * 108
        long vHdrSize = 2128;
        int vRoff = (int) ByteUtils.alignUp(vHdrSize, page);
        long tOff = ByteUtils.alignUp(vRoff + vCpio.length, page);
        long bcOff = ByteUtils.alignUp(tOff + tableSize, page);
        byte[] vh = new byte[(int) bcOff + bootconfig.length];
        ByteUtils.putAscii(vh, 0, 8, "VNDRBOOT");
        ByteUtils.putLe32(vh, 8, 4);
        ByteUtils.putLe32(vh, 12, page);
        ByteUtils.putLe32(vh, 24, vCpio.length);
        ByteUtils.putAscii(vh, 28, 2048, "arm64.nobti bootconfig");
        ByteUtils.putLe32(vh, 2096, vHdrSize);
        ByteUtils.putLe32(vh, 2112, tableSize);
        ByteUtils.putLe32(vh, 2116, 1);
        ByteUtils.putLe32(vh, 2120, entrySize);
        ByteUtils.putLe32(vh, 2124, bootconfig.length);
        System.arraycopy(vCpio, 0, vh, vRoff, vCpio.length);
        int tInt = (int) tOff;
        ByteUtils.putLe32(vh, tInt + 0, vCpio.length);
        ByteUtils.putLe32(vh, tInt + 4, 0); // offset relative to ramdisk section
        ByteUtils.putLe32(vh, tInt + 8, 1); // type = PLATFORM
        ByteUtils.putAscii(vh, tInt + 12, 32, "vendor_ramdisk00");
        System.arraycopy(bootconfig, 0, vh, (int) bcOff, bootconfig.length);
        writeFile(vbF, vh);

        File outInitrd = tempFile("merged_initrd.img");
        RamdiskMerger.Result r = RamdiskMerger.build(bootF, vbF, null, false, outInitrd);
        assertTrue(r.hasBootconfig);
        assertTrue(r.cmdline.contains("arm64.nobti"));
        assertTrue(r.cmdline.contains("bootopt=64S1,32S1"));

        // Strip bootconfig trailer at the tail before cpio parse (Cpio.parse stops at first TRAILER anyway)
        byte[] merged = readAll(outInitrd);
        assertTrue(merged.length % 4 == 0);
        byte[] trailerTag = "#BOOTCONFIG\n".getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < trailerTag.length; i++) {
            assertEquals(trailerTag[i], merged[merged.length - trailerTag.length + i]);
        }
        int bcLen = ByteUtils.le32(merged, merged.length - 20) == 0 ? (int) (ByteUtils.le32(merged, merged.length - 20) & 0xffffffffL)
                : (int) (ByteUtils.le32(merged, merged.length - 20) & 0xffffffffL);
        assertEquals(bootconfig.length, bcLen);

        LinkedHashMap<String, Cpio.Entry> mergedEntries = Cpio.parse(merged);
        assertEquals("magisk-init", new String(mergedEntries.get("init").data, StandardCharsets.UTF_8));
        assertNotNull(mergedEntries.get("system/etc/fstab.virtio"));
        assertNotNull(mergedEntries.get(".backup/.magisk"));
    }

    @Test public void testQemuArgsDiskOrderAndKernelCmdline() throws IOException {
        QemuArgs.Input in = new QemuArgs.Input();
        in.nativeLibraryDir = "/data/app/com.example/lib/arm64";
        in.qemuShareDir = "/data/user/0/com.example/files/qemu-share";
        in.bootMode = QemuArgs.MODE_KERNEL;
        in.kernelPath = "/tmp/k";
        in.initrdPath = null; // nonexistent initrd is skipped by QemuArgs
        in.cmdline = "console=ttyAMA0,115200 androidboot.hardware=virtio";
        in.systemDiskPath = "/tmp/vda.qcow2";
        in.userdataDiskPath = "/tmp/vdb.raw";
        in.vncDisplay = 45;
        in.monitorPort = 17321;
        in.adbPort = 15677;
        QemuArgs.Plan plan = QemuArgs.build(in);
        assertEquals(5945, plan.vncPort);
        assertEquals(Integer.valueOf(5945).intValue(), 5945);
        String joined = String.join("\n", plan.command);
        assertTrue(joined.contains("libqemu_system_aarch64.so"));
        assertTrue(joined.contains("-kernel\n/tmp/k"));
        assertFalse(joined.contains("-initrd"));
        assertTrue(joined.indexOf("disk_main") < joined.indexOf("disk_userdata"));
        assertTrue(joined.contains("format=qcow2"));
        assertTrue(joined.contains("hostfwd=tcp:127.0.0.1:15677-:5555"));
        assertEquals(in.nativeLibraryDir, plan.environment.get("LD_LIBRARY_PATH"));
    }

    @Test public void testTokenizeQuotes() throws Exception {
        java.lang.reflect.Method m = QemuArgs.class.getDeclaredMethod("tokenize", String.class);
        m.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<String> toks = (List<String>) m.invoke(null, "-device virtio-gpu \"a b c\" 'x y'");
        assertEquals(Arrays.asList("-device", "virtio-gpu", "a b c", "x y"), toks);
    }
    @Test public void testFstabFixerRewritesOemPaths() {
        String in = "# vendor fstab\n/dev/block/platform/soc/1d84000.ufshc/by-name/vendor_a /vendor ext4 ro 0 0\n"
                + "/dev/block/mmcblk0p78 /data f2fs noatime 0 0\n"
                + "/dev/block/dm-10 /system_ext ext4 ro 0 0\n";
        String out = FstabFixer.rewriteText(in);
        assertTrue(out.contains("/dev/block/by-name/vendor_a /vendor"));
        assertFalse(out.contains("/dev/block/platform/"));
        assertTrue(out.contains("/dev/block/vdb /data"));
        assertTrue(out.contains("/dev/block/dm-10 /system_ext"));
        assertEquals("/dev/block/by-name/system /system ext4 ro wait,first_stage_mount", FstabFixer.rewriteLine("/dev/block/by-name/system /system ext4 ro wait,first_stage_mount,avb=vbmeta,verify"));
        assertTrue(out.startsWith("# vendor fstab"));
    }

    @Test public void testImageDoctorFlagsOemDriverAndAcceptsVirtio() throws Exception {
        File boot = tempFile("boot.img");
        byte[] emptyGen = Cpio.build(Arrays.asList(new Cpio.Entry("init", 0100755L, "x".getBytes()), new Cpio.Entry("init.virtio.rc", 0100644L, "on init\n".getBytes())));
        byte[] hdr = new byte[1584];
        ByteUtils.putAscii(hdr, 0, 8, "ANDROID!");
        ByteUtils.putLe32(hdr, 8, 1024);
        ByteUtils.putLe32(hdr, 12, emptyGen.length);
        ByteUtils.putLe32(hdr, 20, 1584);
        ByteUtils.putLe32(hdr, 36, 4096);
        ByteUtils.putLe32(hdr, 40, 4);
        int roff = 8192;
        byte[] b = new byte[roff + emptyGen.length];
        System.arraycopy(hdr, 0, b, 0, hdr.length);
        System.arraycopy(emptyGen, 0, b, roff, emptyGen.length);
        // Put ARM64 Image magic "ARMd" at kernel offset 4096+56
        b[4096 + 56] = 'A'; b[4096 + 57] = 'R'; b[4096 + 58] = 'M'; b[4096 + 59] = 'd';
        writeFile(boot, b);

        // Helper builds synthetic vendor_boot with given cpio entries
        List<Cpio.Entry> oemList = new ArrayList<>();
        oemList.add(new Cpio.Entry("fstab.qcom", 0100644L,
                "/dev/block/platform/soc/1d84000.ufshc/by-name/super /super ext4 ro 0 0\n".getBytes()));
        oemList.add(new Cpio.Entry("lib/modules/msm_drm.ko", 0100644L, new byte[16]));
        oemList.add(new Cpio.Entry("lib/modules/adreno_kgsl.ko", 0100644L, new byte[16]));
        oemList.add(new Cpio.Entry("lib/modules/mtk_gpu.ko", 0100644L, new byte[16]));
        File oemVb = buildSyntheticVendorBoot(oemList);
        ImageDoctor.Report repOem = ImageDoctor.inspect(boot, oemVb);
        assertEquals(2, repOem.riskLevel);
        assertTrue(repOem.lines.toString().contains("厂商专有硬件驱动"));
        assertTrue(ImageDoctor.inspect(boot, oemVb, true).riskLevel == 2); // customBootMode does not hide real proprietary GPU drivers

        List<Cpio.Entry> virtList = new ArrayList<>();
        virtList.add(new Cpio.Entry("system/etc/fstab.virtio", 0100644L,
                "/dev/block/vdb /data ext4 rw 0 0\n".getBytes()));
        virtList.add(new Cpio.Entry("lib/modules/virtio_blk.ko", 0100644L, new byte[16]));
        virtList.add(new Cpio.Entry("lib/modules/virtio_gpu.ko", 0100644L, new byte[16]));
        File virtVb = buildSyntheticVendorBoot(virtList);
        ImageDoctor.Report repVirt = ImageDoctor.inspect(boot, virtVb);
        assertEquals(0, repVirt.riskLevel);
    }

    private static File buildSyntheticVendorBoot(List<Cpio.Entry> entries) throws Exception {
        File tmpDir = new File(System.getProperty("java.io.tmpdir"), "vbtest_" + System.nanoTime());
        tmpDir.mkdirs();
        byte[] cpio = Cpio.build(entries);
        int page = 4096;
        int vRoff = 4096;
        byte[] vh = new byte[vRoff + cpio.length];
        ByteUtils.putAscii(vh, 0, 8, "VNDRBOOT");
        ByteUtils.putLe32(vh, 8, 3);
        ByteUtils.putLe32(vh, 12, page);
        ByteUtils.putLe32(vh, 24, cpio.length);
        ByteUtils.putLe32(vh, 2096, 2112);
        System.arraycopy(cpio, 0, vh, vRoff, cpio.length);
        File f = new File(tmpDir, "vendor_boot.img");
        writeFile(f, vh);
        return f;
    }

    @Test public void testKernelPreparerGunzipAndDetect32BitZimage() throws Exception {
        // 1) ARM64 uncompressed Image compressed with gzip -> must decompress to exact original
        byte[] img64 = new byte[8192];
        img64[56] = 'A'; img64[57] = 'R'; img64[58] = 'M'; img64[59] = 'd';
        for (int i = 64; i < 8192; i++) img64[i] = (byte)(i % 13);
        byte[] gz64;
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream g = new java.util.zip.GZIPOutputStream(bos)) { g.write(img64); }
        gz64 = bos.toByteArray();
        File f = new File(System.getProperty("java.io.tmpdir"), "k64_" + System.nanoTime() + ".bin");
        writeFile(f, gz64);
        KernelPreparer.Result r1 = KernelPreparer.prepare(f, new File(f.getParentFile(), "k64_out.bin"));
        assertTrue(r1.changed);
        assertFalse(r1.is32BitArm);
        assertEquals(img64.length, r1.kernelFile.length());
        assertTrue(r1.kernelFile.exists());

        // 2) uncompressed 32-bit zImage should be passed through untouched and flagged 32-bit
        byte[] z32raw = new byte[512 * 1024];
        ByteUtils.putLe32(z32raw, 0, 0xea000020);
        File f2 = new File(System.getProperty("java.io.tmpdir"), "z32_" + System.nanoTime() + ".bin");
        writeFile(f2, z32raw);
        KernelPreparer.Result r2 = KernelPreparer.prepare(f2, new File(f2.getParentFile(), "z32_out.bin"));
        assertFalse(r2.changed);
        assertTrue(r2.is32BitArm);
        assertEquals(f2.getAbsolutePath(), r2.kernelFile.getAbsolutePath());
        

        QemuArgs.Input qi = new QemuArgs.Input();
        qi.nativeLibraryDir = "/tmp/lib";
        qi.systemDiskPath = "/tmp/vda.raw";
        qi.legacyGic = true;
        qi.cpuModel = "cortex-a15";
        String joined = String.join("\n", QemuArgs.build(qi).command);
        assertTrue(joined.contains("virt,gic-version=2"));
        assertTrue(joined.contains("cortex-a15"));
    }


    @Test public void testKernelPreparerDoesNotMangleUncompressed32BitKernel() throws Exception {
        // Uncompressed 32-bit kernel containing a coincidental gzip header decoy + 1/16 branch word after it:
        byte[] raw32 = new byte[512 * 1024];
        ByteUtils.putLe32(raw32, 0, 0xeafffffe);
        int decoy = 0x4000;
        raw32[decoy] = 0x1f; raw32[decoy + 1] = (byte) 0x8b; raw32[decoy + 2] = 0x08;
        File src = new File(System.getProperty("java.io.tmpdir"), "raw32_" + System.nanoTime() + ".bin");
        writeFile(src, raw32);
        File out = new File(src.getParentFile(), "out32.bin");
        KernelPreparer.Result r = KernelPreparer.prepare(src, out);
        assertFalse(r.changed);
        assertTrue(r.is32BitArm);
        assertEquals(src.getAbsolutePath(), r.kernelFile.getAbsolutePath());
        assertEquals(raw32.length, r.kernelFile.length());
    }

    @Test public void testSdat2ImgConversion() throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "sdat_" + System.nanoTime());
        dir.mkdirs();
        File dat = new File(dir, "system.new.dat");
        // 6 blocks total source data, blocks 0..1 -> output blocks 10..11, blocks 2..4 -> output blocks 0..2
        byte[] src = new byte[6 * 4096];
        for (int i = 0; i < 6; i++) {
            for (int j = 0; j < 4096; j++) src[i * 4096 + j] = (byte) (65 + i);
        }
        writeFile(dat, src);
        String list = "2\n11\n0\n0\n" +
                "new 6,10,12,5,6,0,3\n" +
                "erase 2,3,4\n" +
                "zero 2,3,4\n";
        // Note: new has 3 ranges (12-10=2, 6-5=1, 3-0=3) = 6 source blocks consumed
        File tl = new File(dir, "system.transfer.list");
        writeFile(tl, list.getBytes("UTF-8"));
        File out = new File(dir, "out.img");
        Sdat2Img.Stats st = Sdat2Img.convert(tl, dat, out);
        assertEquals(12L * 4096, st.outputBytes);
        byte[] got = java.nio.file.Files.readAllBytes(out.toPath());
        // new range 1: dest blocks 10..11 get source blocks 0..1 ('A','B')
        assertEquals('A', got[10 * 4096]);
        assertEquals('B', got[11 * 4096]);
        // new range 2: dest block 5 gets source block 2 ('C')
        assertEquals('C', got[5 * 4096]);
        // new range 3: dest blocks 0..2 get source blocks 3,4,5 ('D','E','F')
        assertEquals('D', got[0]);
        assertEquals('E', got[4096]);
        assertEquals('F', got[2 * 4096]);
    }

    @Test public void testPatchManagerManifestAndBase64() throws Exception {
        String json = "{\"baseUrl\":\"https://raw.example.com/r/main/patches/\",\"patches\":[{\"id\":\"p1\",\"name\":\"测试补丁\",\"version\":2,\"file\":\"p1.dex.b64\",\"description\":\"demo\"},{\"id\":\"bad id!\",\"file\":\"x.dex.b64\"}]}";
        java.util.List<com.droidvirt.emulator.core.PatchManager.PatchInfo> list = com.droidvirt.emulator.core.PatchManager.parseManifest(json, "https://fallback/");
        assertEquals(1, list.size());
        assertEquals("p1", list.get(0).id);
        assertEquals(2L, list.get(0).version);
        assertEquals("https://raw.example.com/r/main/patches/p1.dex.b64", list.get(0).url);

        byte[] fakeDex = ("dex\n035\0" + "hello-patch-bytes").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        String b64 = java.util.Base64.getMimeEncoder().encodeToString(fakeDex);
        byte[] dec = com.droidvirt.emulator.core.PatchManager.decodePayload(b64.getBytes(java.nio.charset.StandardCharsets.US_ASCII), "p1.dex.b64");
        assertEquals(fakeDex.length, dec.length);
        String hex = com.droidvirt.emulator.core.PatchManager.sha256Hex(dec);
        assertEquals(64, hex.length());
        assertEquals(hex, com.droidvirt.emulator.core.PatchManager.sha256Hex(fakeDex));
    }
}

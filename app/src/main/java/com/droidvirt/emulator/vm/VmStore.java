package com.droidvirt.emulator.vm;

import android.content.Context;
import android.content.res.AssetManager;
import android.net.Uri;

import com.droidvirt.emulator.core.BootImage;
import com.droidvirt.emulator.core.ByteUtils;
import com.droidvirt.emulator.core.GptDisk;
import com.droidvirt.emulator.core.QemuArgs;
import com.droidvirt.emulator.core.SparseImage;
import com.droidvirt.emulator.core.Sdat2Img;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.BufferedInputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/** VM directory/config store, SAF/URL/package import, GPT partition placement and qemu-img helpers. */
public final class VmStore {
    public interface ProgressCb { void onProgress(String message, long doneBytes, long totalBytes); }

    private static final String SHARE_MARKER = ".share_done_v5";
    private final Context context;
    private final File vmsRoot;
    private final File shareDir;

    public VmStore(Context ctx) {
        this.context = ctx.getApplicationContext();
        this.vmsRoot = new File(context.getFilesDir(), "vms");
        this.shareDir = new File(context.getFilesDir(), "qemu-share");
        this.vmsRoot.mkdirs();
    }

    public File vmDir(String id) { return new File(vmsRoot, id); }

    public File fileOf(VmConfig c, String rel) {
        if (rel == null || rel.trim().isEmpty()) return null;
        try {
            File base = vmDir(c.id);
            File f = new File(base, rel);
            if (!f.getCanonicalPath().startsWith(base.getCanonicalPath())) return null;
            return f;
        } catch (Exception e) {
            return null;
        }
    }

    public List<VmConfig> listVms() {
        List<VmConfig> out = new ArrayList<>();
        File[] dirs = vmsRoot.listFiles();
        if (dirs != null) {
            for (File d : dirs) {
                File cfg = new File(d, "config.json");
                if (cfg.isFile()) {
                    try {
                        VmConfig c = VmConfig.fromJson(new org.json.JSONObject(
                                new String(readSmallFile(cfg), StandardCharsets.UTF_8)));
                        if (c.id == null || c.id.isEmpty()) c.id = d.getName();
                        out.add(c);
                    } catch (Exception ignored) {}
                }
            }
        }
        Collections.sort(out, new Comparator<VmConfig>() {
            @Override public int compare(VmConfig a, VmConfig b) { return Long.compare(a.createdAt, b.createdAt); }
        });
        return out;
    }

    public VmConfig load(String id) {
        File cfg = new File(vmDir(id), "config.json");
        if (!cfg.isFile()) return null;
        try {
            VmConfig c = VmConfig.fromJson(new org.json.JSONObject(
                    new String(readSmallFile(cfg), StandardCharsets.UTF_8)));
            c.id = id;
            return c;
        } catch (Exception e) {
            return null;
        }
    }

    public void save(VmConfig c) throws IOException {
        File dir = vmDir(c.id);
        dir.mkdirs();
        File cfg = new File(dir, "config.json");
        File tmp = new File(dir, "config.json.tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            String json;
            try { json = c.toJson().toString(2); } catch (org.json.JSONException je) { throw new IOException(je); }
            fos.write(json.getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(cfg)) {
            copyFile(tmp, cfg);
            tmp.delete();
        }
    }

    public static int findFreeTcpPort(int preferred) {
        for (int p = preferred; p < preferred + 500 && p < 65000; p++) {
            if (isPortFree(p)) return p;
        }
        return preferred;
    }

    static boolean isPortFree(int port) {
        try (ServerSocket ss = new ServerSocket(port, 1, InetAddress.getByName("127.0.0.1"))) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public VmConfig createVm(String name, int cpu, int memoryMb, String mode, long userdataMb) throws IOException {
        Set<Integer> usedVd = new HashSet<>();
        Set<Integer> usedMon = new HashSet<>();
        Set<Integer> usedAdb = new HashSet<>();
        for (VmConfig old : listVms()) {
            usedVd.add(old.vncDisplay);
            usedMon.add(old.monitorPort);
            usedAdb.add(old.adbPort);
        }
        VmConfig c = new VmConfig();
        c.id = UUID.randomUUID().toString().substring(0, 8);
        c.name = (name == null || name.trim().isEmpty()) ? ("Android VM " + c.id) : name.trim();
        c.cpuCores = Math.max(1, Math.min(8, cpu));
        c.memoryMb = Math.max(1024, Math.min(16384, memoryMb));
        c.bootMode = mode;
        c.userdataMb = Math.max(2048, userdataMb);
        int vd = 40;
        while (usedVd.contains(vd) || !isPortFree(5900 + vd)) vd++;
        c.vncDisplay = vd;
        c.monitorPort = findFreeTcpPort(17000 + vd * 10);
        while (usedMon.contains(c.monitorPort) || !isPortFree(c.monitorPort)) c.monitorPort++;
        c.adbPort = findFreeTcpPort(15555 + vd * 2);
        while (usedAdb.contains(c.adbPort) || !isPortFree(c.adbPort)) c.adbPort++;
        vmDir(c.id).mkdirs();
        ensureUserdataFile(c);
        save(c);
        return c;
    }

    public File ensureUserdataFile(VmConfig c) throws IOException {
        File existing = fileOf(c, c.userdataDisk);
        if (existing != null && existing.isFile()) return existing;
        File ud = new File(vmDir(c.id), "vdb.raw");
        if (!ud.isFile() || ud.length() == 0) {
            try (RandomAccessFile raf = new RandomAccessFile(ud, "rw")) {
                raf.setLength(0);
                raf.setLength(c.userdataMb * 1024L * 1024L); // sparse allocation on ext4/f2fs
            }
        }
        c.userdataDisk = "vdb.raw";
        return ud;
    }

    public void deleteVm(VmConfig c) throws IOException {
        VmEngine.kill(c.id);
        deleteRecursive(vmDir(c.id));
    }

    /** Extracts bundled qemu-share assets to a real directory for QEMU -L (sparse-aware for .fd templates). */
    public synchronized File ensureShare(boolean forUefi) throws IOException {
        File marker = new File(shareDir, SHARE_MARKER + (forUefi ? "_uefi" : ""));
        if (marker.isFile()) return shareDir;
        AssetManager am = context.getAssets();
        extractAssetTree(am, "qemu-share", shareDir, !forUefi);
        try (FileOutputStream fos = new FileOutputStream(marker)) {
            fos.write("ok".getBytes(StandardCharsets.UTF_8));
        }
        return shareDir;
    }

    private void extractAssetTree(AssetManager am, String assetPath, File dst, boolean skipFirmwareCode) throws IOException {
        String[] children = am.list(assetPath);
        if (children != null && children.length > 0) {
            dst.mkdirs();
            for (String child : children) {
                extractAssetTree(am, assetPath + "/" + child, new File(dst, child), skipFirmwareCode);
            }
        } else {
            if (skipFirmwareCode && (assetPath.endsWith("edk2-aarch64-code.fd") || assetPath.endsWith("edk2-x86_64-code.fd"))) {
                return;
            }
            dst.getParentFile().mkdirs();
            try (InputStream in = am.open(assetPath)) {
                writeSparseStream(in, dst);
            }
            dst.setReadable(true, false);
        }
    }

    private static void writeSparseStream(InputStream in, File dst) throws IOException {
        byte[] buf = new byte[262144];
        try (RandomAccessFile raf = new RandomAccessFile(dst, "rw")) {
            raf.setLength(0);
            int n;
            while ((n = in.read(buf)) != -1) {
                boolean allZero = true;
                for (int i = 0; i < n; i++) if (buf[i] != 0) { allZero = false; break; }
                if (allZero) raf.seek(raf.getFilePointer() + n);
                else raf.write(buf, 0, n);
            }
            raf.setLength(raf.getFilePointer());
        }
    }

    public String importSlot(VmConfig c, String slot, Uri uri, String displayName, ProgressCb cb) throws Exception {
        File dir = vmDir(c.id);
        dir.mkdirs();
        String lower = displayName != null ? displayName.toLowerCase(Locale.ROOT) : "";
        String targetName = slotFileName(slot, lower);
        File target = new File(dir, targetName);
        File tmp = new File(dir, targetName + ".importing");
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法打开所选文件");
            copyWithProgress(in, tmp, cb);
        }
        if (SparseImage.isSparse(tmp)) {
            File rawOut = new File(dir, "mainDisk".equals(slot) ? "vda.raw" : targetName + ".raw");
            SparseImage.ensureRaw(tmp, rawOut);
            tmp.delete();
            tmp = rawOut;
            target = new File(dir, "mainDisk".equals(slot) ? "vda.raw" : rawOut.getName());
        }
        if (!tmp.renameTo(target)) {
            copyFile(tmp, target);
            tmp.delete();
        }
        applySlotName(c, slot, target.getName());
        save(c);
        return target.getAbsolutePath();
    }

    private static String slotFileName(String slot, String lower) {
        boolean qcow = lower.endsWith(".qcow2");
        switch (slot) {
            case "bootStock": return "boot_stock.img";
            case "bootPatched": return "boot_patched.img";
            case "initBootStock": return "init_boot_stock.img";
            case "initBootPatched": return "init_boot_patched.img";
            case "vendorBoot": return "vendor_boot.img";
            case "vbmeta": return "vbmeta.img";
            case "dtbo": return "dtbo.img";
            case "extraRamdisk": return "extra_ramdisk.img";
            case "kernelImage": return "kernel_raw.bin";
            case "mainDisk": return qcow ? "vda.qcow2" : "vda.raw";
            case "userdataDisk": return qcow ? "vdb.qcow2" : "vdb.raw";
            default: return "extra_" + System.currentTimeMillis() + ".img";
        }
    }

    private static void applySlotName(VmConfig c, String slot, String fileName) {
        switch (slot) {
            case "bootStock": c.bootStock = fileName; break;
            case "bootPatched": c.bootPatched = fileName; break;
            case "initBootStock": c.initBootStock = fileName; break;
            case "initBootPatched": c.initBootPatched = fileName; break;
            case "vendorBoot": c.vendorBoot = fileName; break;
            case "vbmeta": c.vbmeta = fileName; break;
            case "dtbo": c.dtbo = fileName; break;
            case "extraRamdisk": c.extraRamdisk = fileName; break;
            case "kernelImage": c.kernelImage = fileName; break;
            case "mainDisk": c.mainDisk = fileName; break;
            case "userdataDisk": c.userdataDisk = fileName; break;
            default:
                if (!c.extraDisks.contains(fileName)) c.extraDisks.add(fileName);
        }
    }

    /** Imports a system package (.zip / .qcow2 / raw GPT disk / boot.img) into a brand-new VM. */
    public VmConfig importPackage(Uri uri, String displayName, int cpu, int memoryMb, String mode,
                                  long userdataMb, ProgressCb cb) throws Exception {
        String lower = displayName != null ? displayName.toLowerCase(Locale.ROOT) : "package.bin";
        VmConfig c = createVm("VM-" + System.currentTimeMillis() % 10000, cpu, memoryMb, mode, userdataMb);
        File dir = vmDir(c.id);
        File staging = new File(dir, "staging");
        staging.mkdirs();
        try {
            if (lower.endsWith(".zip")) {
                try (InputStream rawIn = context.getContentResolver().openInputStream(uri)) {
                    if (rawIn == null) throw new IOException("无法读取压缩包");
                    try (ZipInputStreamCompat zin = new ZipInputStreamCompat(rawIn)) {
                        extractZipEntries(zin.zin, staging, cb);
                    }
                }
            } else {
                File out = new File(staging, lower.replaceAll("[^a-zA-Z0-9._-]", "_"));
                try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("无法读取所选文件");
                    copyWithProgress(in, out, cb);
                }
            }
            processStagedPackage(c, staging, cb);
            save(c);
            cbSafe(cb, "导入完成", 1, 1);
            return c;
        } catch (Exception e) {
            // Clean up failed VM so half-imported VMs do not clutter the list
            deleteRecursive(dir);
            throw e;
        } finally {
            deleteRecursive(staging);
        }
    }

    private static boolean tryExtractPayloadEntry(String rawName, InputStream in, File staging, ProgressCb cb) throws IOException {
        if (rawName == null) return false;
        String name = rawName.replace('\\', '/');
        while (name.startsWith("./")) name = name.substring(2);
        String base = new File(name).getName();
        String bLow = base.toLowerCase(Locale.ROOT);
        if (bLow.equals("system.new.dat") || bLow.equals("system.transfer.list")) {
            File out = new File(new File(staging, "_payload"), bLow);
            out.getParentFile().mkdirs();
            try (OutputStream fos = new BufferedOutputStream(new FileOutputStream(out))) { ByteUtils.copyTo(in, fos); }
            cbSafe(cb, "已提取 " + bLow + "（" + ByteUtils.humanBytes(out.length()) + "）", out.length(), 0);
            return true;
        }
        // Unpacked system/ folder inside OTA zip (like older MIUI packages)
        String[] segs = name.split("/");
        int skipPrefix = 0;
        if (segs.length >= 2 && segs[0].equals("system")) skipPrefix = 1;
        else if (segs.length >= 3 && segs[1].equals("system") && !segs[0].equals("META-INF") && !segs[0].equals("_payload")) skipPrefix = 2;
        if (skipPrefix > 0) {
            int sysSegIndex = skipPrefix - 1;
            StringBuilder sub = new StringBuilder();
            for (int i = sysSegIndex + 1; i < segs.length; i++) { if (sub.length() > 0) sub.append('/'); sub.append(segs[i]); }
            if (sub.length() == 0 || sub.toString().contains("..")) return true;
            File out = new File(new File(new File(staging, "_payload"), "sys_root/system"), sub.toString());
            String baseCanon = new File(staging, "_payload/sys_root").getCanonicalPath();
            if (!out.getCanonicalPath().startsWith(baseCanon)) throw new IOException("非法压缩路径");
            out.getParentFile().mkdirs();
            try (OutputStream fos = new BufferedOutputStream(new FileOutputStream(out))) { ByteUtils.copyTo(in, fos); }
            return true;
        }
        return false;
    }

    private void ensureMke2fsConf() throws IOException {
        File cfg = new File(context.getFilesDir(), "mke2fs.conf");
        if (cfg.isFile() && cfg.length() > 0) return;
        try (InputStream in = context.getAssets().open("mke2fs/mke2fs.conf"); OutputStream out = new FileOutputStream(cfg)) {
            ByteUtils.copyTo(in, out);
        }
    }

    private static long dirSizeBytes(File f) {
        long sum = 0;
        if (f.isFile()) return f.length();
        File[] ch = f.listFiles();
        if (ch != null) for (File c : ch) sum += dirSizeBytes(c);
        return sum;
    }

    private void buildLegacySystemIfNeeded(VmConfig c, File staging, ProgressCb cb) throws Exception {
        File payload = new File(staging, "_payload");
        File sysDat = new File(payload, "system.new.dat");
        File sysList = new File(payload, "system.transfer.list");
        File sysDir = new File(payload, "sys_root/system");
        boolean hasDat = sysDat.isFile() && sysList.isFile();
        boolean hasDir = sysDir.isDirectory() && sysDir.listFiles() != null && sysDir.listFiles().length > 0;
        if (!hasDat && !hasDir) return;

        cbSafe(cb, "检测到 OTA 系统载荷，正在重建 /system 镜像与虚拟磁盘…", 0, 0);
        File systemImg = new File(staging, "rebuilt_system.img");
        if (hasDat) {
            Sdat2Img.Stats st = com.droidvirt.emulator.core.Sdat2Img.convert(sysList, sysDat, systemImg);
            cbSafe(cb, "system.new.dat 已还原为 system.img（" + ByteUtils.humanBytes(st.outputBytes) + "）", st.outputBytes, st.outputBytes);
        } else {
            ensureMke2fsConf();
            long dirBytes = dirSizeBytes(sysDir);
            long partBytes = ((dirBytes * 115L / 100L + 64L * 1024 * 1024 + 4L * 1024 * 1024 - 1) / (4L * 1024 * 1024)) * 4L * 1024 * 1024;
            partBytes = Math.max(256L * 1024 * 1024, partBytes);
            long blocks = partBytes / 4096;
            if (systemImg.exists()) systemImg.delete();
            StringBuilder log = new StringBuilder();
            java.util.Map<String, String> env = new java.util.HashMap<>();
            env.put("MKE2FS_CONFIG", new File(context.getFilesDir(), "mke2fs.conf").getAbsolutePath());
            cbSafe(cb, "正在用 mke2fs 将 system/ 目录打包为 ext4（约 " + ByteUtils.humanBytes(partBytes) + "）…", 0, 0);
            int rc = runNativeBinary("libmke2fs.so", Arrays.asList("-t", "ext4", "-F", "-q", "-b", "4096", "-L", "system", "-d", sysDir.getAbsolutePath(), systemImg.getAbsolutePath(), String.valueOf(blocks)), staging, log, 600, env);
            if (rc != 0 || !systemImg.isFile() || systemImg.length() == 0) {
                throw new IOException("mke2fs 打包 system 目录失败（rc=" + rc + "）：\n" + tail(log.toString(), 1500));
            }
            cbSafe(cb, "ext4 系统镜像打包完成", systemImg.length(), systemImg.length());
        }

        // Create GPT vda.raw with a system partition that fits the image, plus a boot slot
        File vda = new File(vmDir(c.id), "vda.raw");
        if (vda.exists()) vda.delete();
        long sysPartBytes = com.droidvirt.emulator.core.ByteUtils.alignUp(Math.max(systemImg.length(), 64L * 1024 * 1024) + 8L * 1024 * 1024, 1024L * 1024);
        List<GptDisk.Spec> specs = new ArrayList<>();
        specs.add(new GptDisk.Spec("system", sysPartBytes));
        specs.add(new GptDisk.Spec("boot", 64L * 1024 * 1024));
        GptDisk.create(vda, specs);
        c.mainDisk = "vda.raw";
        flashToGptPartition(c, "system", systemImg);
        cbSafe(cb, "已写入主盘 GPT 的 system 分区", 1, 1);

        // Format vdb userdata raw as ext4 so /data is mountable (old kernels do not auto-mkfs raw disks)
        try {
            File vdb = ensureUserdataFile(c);
            ensureMke2fsConf();
            StringBuilder vlog = new StringBuilder();
            java.util.Map<String, String> env = new java.util.HashMap<>();
            env.put("MKE2FS_CONFIG", new File(context.getFilesDir(), "mke2fs.conf").getAbsolutePath());
            int vrc = runNativeBinary("libmke2fs.so", Arrays.asList("-t", "ext4", "-F", "-q", "-b", "4096", vdb.getAbsolutePath()), vmDir(c.id), vlog, 300, env);
            cbSafe(cb, "userdata (vdb) ext4 格式化" + (vrc == 0 ? "成功" : "返回码 " + vrc), 1, 1);
        } catch (Exception ex) {
            cbSafe(cb, "userdata 格式化跳过: " + ex.getMessage(), 0, 1);
        }
        save(c);
    }

    private static String tail(String s, int n) {
        return s == null ? "" : (s.length() <= n ? s : s.substring(s.length() - n));
    }

    private static final class ZipInputStreamCompat implements AutoCloseable {
        final java.util.zip.ZipInputStream zin;
        ZipInputStreamCompat(InputStream in) { zin = new java.util.zip.ZipInputStream(in); }
        @Override public void close() throws IOException { zin.close(); }
    }

    private void extractZipEntries(java.util.zip.ZipInputStream zin, File staging, ProgressCb cb) throws IOException {
        ZipEntry ze;
        while ((ze = zin.getNextEntry()) != null) {
            if (!ze.isDirectory() && tryExtractPayloadEntry(ze.getName(), zin, staging, cb)) {
                zin.closeEntry();
                continue;
            }
            String base = new File(ze.getName()).getName();
            String bLow = base.toLowerCase(Locale.ROOT);
            boolean interesting = (bLow.endsWith(".img") || bLow.endsWith(".qcow2") || bLow.endsWith(".raw"))
                    && !bLow.startsWith("vdb") && !bLow.contains("userdata") && !base.startsWith(".");
            if (!ze.isDirectory() && interesting) {
                File out = new File(staging, base);
                if (!out.getCanonicalPath().startsWith(staging.getCanonicalPath() + File.separator)) {
                    throw new IOException("压缩包包含非法路径");
                }
                try (OutputStream fos = new BufferedOutputStream(new FileOutputStream(out))) {
                    ByteUtils.copyTo(zin, fos);
                }
                cbSafe(cb, "已解压 " + base, out.length(), 0);
            }
            zin.closeEntry();
        }
    }

    /** Local-file counterpart used by URL downloader. */
    public VmConfig importLocalPackage(File srcFile, String displayName, int cpu, int memoryMb,
                                       String mode, long userdataMb, ProgressCb cb) throws Exception {
        String lower = displayName.toLowerCase(Locale.ROOT);
        VmConfig c = createVm("VM-" + System.currentTimeMillis() % 10000, cpu, memoryMb, mode, userdataMb);
        File dir = vmDir(c.id);
        File staging = new File(dir, "staging");
        staging.mkdirs();
        try {
            if (lower.endsWith(".zip")) {
                try (ZipFile zf = new ZipFile(srcFile)) {
                    java.util.Enumeration<? extends ZipEntry> en = zf.entries();
                    while (en.hasMoreElements()) {
                        ZipEntry ze = en.nextElement();
                        if (!ze.isDirectory()) {
                            java.io.InputStream payloadIn = zf.getInputStream(ze);
                            boolean handled;
                            try { handled = tryExtractPayloadEntry(ze.getName(), payloadIn, staging, cb); }
                            finally { payloadIn.close(); }
                            if (handled) continue;
                        }
                        String base = new File(ze.getName()).getName();
                        String bLow = base.toLowerCase(Locale.ROOT);
                        boolean interesting = (bLow.endsWith(".img") || bLow.endsWith(".qcow2") || bLow.endsWith(".raw"))
                                && !bLow.startsWith("vdb") && !bLow.contains("userdata") && !base.startsWith(".");
                        if (!ze.isDirectory() && interesting) {
                            File out = new File(staging, base);
                            try (InputStream in = zf.getInputStream(ze); OutputStream fos = new BufferedOutputStream(new FileOutputStream(out))) {
                                ByteUtils.copyTo(in, fos);
                            }
                            cbSafe(cb, "已解压 " + base, out.length(), 0);
                        }
                    }
                }
            } else {
                File out = new File(staging, lower.replaceAll("[^a-zA-Z0-9._-]", "_"));
                copyFile(srcFile, out);
            }
            processStagedPackage(c, staging, cb);
            save(c);
            cbSafe(cb, "导入完成", 1, 1);
            return c;
        } catch (Exception e) {
            deleteRecursive(dir);
            throw e;
        } finally {
            deleteRecursive(staging);
        }
    }

    public VmConfig importFromUrl(String urlStr, int cpu, int memoryMb, String mode, long userdataMb,
                                  ProgressCb cb) throws Exception {
        URL url = new URL(urlStr);
        String path = url.getPath().toLowerCase(Locale.ROOT);
        String name = path.substring(path.lastIndexOf('/') + 1);
        if (name.isEmpty()) name = "download.bin";
        File tmpDir = new File(context.getCacheDir(), "url_dl_" + System.currentTimeMillis());
        tmpDir.mkdirs();
        File tmp = new File(tmpDir, name.replaceAll("[^a-zA-Z0-9._-]", "_"));
        try {
            URLConnection conn = url.openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(60000);
            long total = conn.getContentLengthLong();
            try (InputStream in = conn.getInputStream()) {
                copyWithProgress(in, tmp, cb, total);
            }
            return importLocalPackage(tmp, tmp.getName(), cpu, memoryMb, mode, userdataMb, cb);
        } finally {
            deleteRecursive(tmpDir);
        }
    }

    private void processStagedPackage(VmConfig c, File staging, ProgressCb cb) throws Exception {
        File dir = vmDir(c.id);
        if (staging.listFiles() != null) {
            // Single loose boot image with no big disk
            File[] fs = staging.listFiles();
            File onlyBoot = null;
            boolean hasBig = false;
            for (File f : fs) {
                if (f.length() > 256 * 1024 * 1024) hasBig = true;
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (n.startsWith("boot") && n.endsWith(".img")) onlyBoot = f;
            }
            if (!hasBig && onlyBoot != null && fs.length <= 2 && !new File(new File(staging, "_payload"), "system.new.dat").isFile() && !new File(staging, "_payload/sys_root/system").isDirectory()) {
                copyFile(onlyBoot, new File(dir, "boot_stock.img"));
                c.bootStock = "boot_stock.img";
                return;
            }
        }

        File mainSource = null;
        File[] files = staging.listFiles();
        if (files != null) {
            for (File f : files) {
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (n.endsWith(".qcow2") || n.equals("vda.raw") || n.equals("vda.img")) {
                    if (f.length() > 32 * 1024 * 1024 && (mainSource == null || "vda.qcow2".equalsIgnoreCase(f.getName()))) {
                        mainSource = f;
                    }
                }
            }
            if (mainSource == null) {
                for (File f : files) if (f.length() > 256 * 1024 * 1024) { mainSource = f; break; }
            }
        }
        if (mainSource != null) {
            placeMainDisk(c, mainSource);
            File mainFile = fileOf(c, c.mainDisk);
            File rawForGpt = mainFile;
            File tmpRaw = new File(staging, "tmp_gpt_extract.raw");
            if (mainFile != null && mainFile.getName().endsWith(".qcow2")) {
                cbSafe(cb, "正在读取主盘 GPT…", 0, 0);
                convertQcow2ToRaw(mainFile, tmpRaw);
                rawForGpt = tmpRaw;
            }
            if (rawForGpt != null) {
                List<GptDisk.Partition> parts = GptDisk.read(rawForGpt);
                if (!parts.isEmpty()) {
                    extractGptBootImages(rawForGpt, dir, c);
                    save(c);
                }
            }
        }
        if (files != null) {
            for (File f : files) {
                if (!f.isFile() || f.equals(mainSource)) continue;
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (!n.endsWith(".img") || n.startsWith("tmp_")) continue;
                if (n.startsWith("boot") && !n.startsWith("boot_")) {
                    File dst = new File(dir, "boot_stock.img");
                    if (c.bootStock.isEmpty()) { copyFile(f, dst); c.bootStock = "boot_stock.img"; }
                } else if (n.startsWith("boot")) {
                    if (n.contains("patched") || n.contains("magisk")) {
                        copyFile(f, new File(dir, "boot_patched.img"));
                        c.bootPatched = "boot_patched.img";
                    } else if (c.bootStock.isEmpty()) {
                        copyFile(f, new File(dir, "boot_stock.img"));
                        c.bootStock = "boot_stock.img";
                    }
                } else if (n.startsWith("init_boot")) {
                    copyFile(f, new File(dir, "init_boot_stock.img"));
                    c.initBootStock = "init_boot_stock.img";
                } else if (n.startsWith("vendor_boot")) {
                    copyFile(f, new File(dir, "vendor_boot.img"));
                    c.vendorBoot = "vendor_boot.img";
                } else if (n.startsWith("vbmeta")) {
                    copyFile(f, new File(dir, "vbmeta.img"));
                    c.vbmeta = "vbmeta.img";
                } else if (n.startsWith("dtbo")) {
                    copyFile(f, new File(dir, "dtbo.img"));
                    c.dtbo = "dtbo.img";
                }
            }
        }
        buildLegacySystemIfNeeded(c, staging, cb);
    }

    private static void extractGptBootImages(File rawDisk, File dir, VmConfig c) {
        try {
            Map<String, GptDisk.Partition> map = GptDisk.readByName(rawDisk);
            if (c.bootStock.isEmpty() && map.containsKey("boot")) {
                GptDisk.Partition p = map.get("boot");
                GptDisk.extractPartition(rawDisk, p, new File(dir, "boot_stock.img"),
                        Math.min(p.sizeBytes(), 256L * 1024 * 1024));
                c.bootStock = "boot_stock.img";
            }
            if (c.vendorBoot.isEmpty() && map.containsKey("vendor_boot")) {
                GptDisk.Partition p = map.get("vendor_boot");
                GptDisk.extractPartition(rawDisk, p, new File(dir, "vendor_boot.img"),
                        Math.min(p.sizeBytes(), 256L * 1024 * 1024));
                c.vendorBoot = "vendor_boot.img";
            }
        } catch (Exception ignored) {}
    }

    private static boolean isBareExt4File(File f) {
        if (f == null || !f.isFile() || f.length() < 4096) return false;
        try {
            if (!GptDisk.read(f).isEmpty()) return false;
            byte[] sb = new byte[2];
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
                raf.seek(1080);
                raf.readFully(sb);
            }
            return (sb[0] & 0xff) == 0x53 && (sb[1] & 0xff) == 0xEF;
        } catch (Exception e) { return false; }
    }

    /** If mainDisk is a bare ext4 (typical GSI system.img) with no GPT, wrap it into a GPT disk with a partition named "system". */
    public void wrapBareExt4MainDiskIfNeeded(VmConfig c, ProgressCb cb) throws Exception {
        File dir = vmDir(c.id);
        File vda = fileOf(c, c.mainDisk);
        if (vda == null || !vda.isFile()) {
            vda = new File(dir, "vda.raw");
            if (!vda.isFile()) return;
            c.mainDisk = "vda.raw";
        }
        if (!isBareExt4File(vda)) return;

        cbSafe(cb, "检测到 GSI 裸 ext4 系统镜像：正在包装进带 system 分区的 GPT 主盘…", 0, 0);
        File payload = new File(dir, "system_bare_payload.img");
        if (payload.exists()) payload.delete();
        if (!vda.renameTo(payload)) { copyFile(vda, payload); vda.delete(); }
        long sysPartBytes = com.droidvirt.emulator.core.ByteUtils.alignUp(Math.max(payload.length() + 16L * 1024 * 1024, 512L * 1024 * 1024), 4L * 1024 * 1024);
        List<GptDisk.Spec> specs = new ArrayList<>();
        specs.add(new GptDisk.Spec("system", sysPartBytes));
        specs.add(new GptDisk.Spec("boot", 64L * 1024 * 1024));
        File newVda = new File(dir, "vda.raw");
        GptDisk.create(newVda, specs);
        c.mainDisk = "vda.raw";
        save(c);
        flashToGptPartition(c, "system", payload);
        payload.delete();
        formatUserdataExt4Quiet(c);
        cbSafe(cb, "GSI system 已写入 GPT system 分区，vdb userdata 已格式化为 ext4", 1, 1);
        save(c);
    }

    public boolean formatUserdataExt4Quiet(VmConfig c) {
        try {
            File vdb = ensureUserdataFile(c);
            ensureMke2fsConf();
            StringBuilder vlog = new StringBuilder();
            java.util.Map<String, String> env = new java.util.HashMap<>();
            env.put("MKE2FS_CONFIG", new File(context.getFilesDir(), "mke2fs.conf").getAbsolutePath());
            int vrc = runNativeBinary("libmke2fs.so", Arrays.asList("-t", "ext4", "-F", "-q", "-b", "4096", vdb.getAbsolutePath()), vmDir(c.id), vlog, 300, env);
            return vrc == 0;
        } catch (Exception e) { return false; }
    }

    /** Download a virt boot image directly into this VM's bootStock slot and apply clean boot defaults. */
    public void downloadAndAttachVirtBoot(VmConfig c, String urlStr, ProgressCb cb) throws Exception {
        File tmpDir = new File(context.getCacheDir(), "virt_boot_" + System.currentTimeMillis());
        tmpDir.mkdirs();
        File tmp = new File(tmpDir, "boot_virt.img");
        try {
            URLConnection conn = new URL(urlStr).openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(60000);
            long total = conn.getContentLengthLong();
            try (InputStream in = conn.getInputStream()) {
                copyWithProgress(in, tmp, cb, total);
            }
            if (tmp.length() < 64 * 1024) throw new IOException("下载的 boot 文件过小（" + tmp.length() + " 字节），可能不是有效镜像");
            File dst = new File(vmDir(c.id), "boot_stock.img");
            renameOrCopy(tmp, dst);
            c.bootStock = "boot_stock.img";
            c.rawInitrd = false;
            c.keepHardwareCmdline = false;
            c.hardwareValue = "";
            c.cmdlineExtra = "";
            save(c);
        } finally {
            deleteRecursive(tmpDir);
        }
    }

    private static boolean hasNonZeroHeader(File f, int maxScan) {
        try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[maxScan];
            int n = fis.read(buf);
            for (int i = 0; i < n; i++) if (buf[i] != 0) return true;
        } catch (Exception ignored) {}
        return false;
    }

    /** Format vdb as ext4 only if it is a brand-new all-zero blank disk; never wipe an existing filesystem. */
    public boolean formatUserdataIfBlank(VmConfig c) {
        try {
            File vdb = ensureUserdataFile(c);
            if (isBareExt4File(vdb)) return true;
            if (hasNonZeroHeader(vdb, 65536)) return false; // unknown non-empty FS, do not touch
            return formatUserdataExt4Quiet(c);
        } catch (Exception e) { return false; }
    }

    /** Import a GSI (bare system.img or zip containing system.img) as raw /vdc (first extra disk), in UEFI mode. */
    public VmConfig importGsiAsThirdDisk(Uri uri, String displayName, int cpu, int memoryMb, long userdataMb, ProgressCb cb) throws Exception {
        VmConfig c = createVm("GSI-" + (System.currentTimeMillis() % 10000), cpu, memoryMb, QemuArgs.MODE_UEFI, userdataMb);
        File dir = vmDir(c.id);
        c.bootMode = QemuArgs.MODE_UEFI;
        c.displayDevice = "virtio-gpu-pci";
        c.rawInitrd = false;
        c.keepHardwareCmdline = false;
        c.hardwareValue = "";
        c.cmdlineExtra = "";
        File rawPayload = new File(dir, "gsi_payload.img");
        try {
            boolean isZip = displayName != null && displayName.toLowerCase(Locale.ROOT).endsWith(".zip");
            if (!isZip) {
                try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                    byte[] m4 = new byte[4];
                    int r = in.read(m4);
                    isZip = r == 4 && m4[0] == 'P' && m4[1] == 'K';
                }
            }
            if (isZip) {
                cbSafe(cb, "正在从 zip 中提取 system.img…", 0, 0);
                boolean found = false;
                try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(context.getContentResolver().openInputStream(uri)))) {
                    ZipEntry ze;
                    while ((ze = zin.getNextEntry()) != null) {
                        if (ze.isDirectory()) continue;
                        String base = new File(ze.getName()).getName().toLowerCase(Locale.ROOT);
                        if (base.equals("system.img") || base.equals("system.raw.img") || base.equals("system-arm64.img")) {
                            try (OutputStream fos = new BufferedOutputStream(new FileOutputStream(rawPayload))) {
                                ByteUtils.copyTo(zin, fos);
                            }
                            found = true;
                            break;
                        }
                        zin.closeEntry();
                    }
                }
                if (!found) throw new IOException("zip 内未找到顶层 system.img（纯 GSI 包应包含 system.img）；若是完整手机 ROM 包请改用「导入系统包」。");
            } else {
                cbSafe(cb, "正在复制 GSI system.img…", 0, 0);
                try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                    copyWithProgress(in, rawPayload, cb);
                }
            }
            cbSafe(cb, "正在转换为 raw 并挂接为 vdc…", 0, 0);
            File gsiOut = new File(dir, "gsi_system.img");
            File conv = SparseImage.ensureRaw(rawPayload, new File(dir, "gsi_system_conv.tmp"));
            renameOrCopy(conv, gsiOut);
            if (conv != rawPayload && conv.getName().endsWith(".tmp")) conv.delete();
            rawPayload.delete();
            c.extraDisks.clear();
            c.extraDisks.add("gsi_system.img");
            formatUserdataIfBlank(c);
            save(c);
            return c;
        } catch (Exception e) {
            deleteRecursive(dir);
            throw e;
        }
    }

    private static String baseDiskExt(String name) {
        return (name != null && name.toLowerCase(Locale.ROOT).endsWith(".qcow2")) ? ".qcow2" : ".raw";
    }

    public void importBaseIntoVm(VmConfig c, InputStream in, String displayName, ProgressCb cb) throws Exception {
        File dir = vmDir(c.id);
        boolean isZip = displayName != null && displayName.toLowerCase(Locale.ROOT).endsWith(".zip");
        PushbackInputStream pbin = new PushbackInputStream(new BufferedInputStream(in), 4);
        byte[] head = new byte[4];
        int hr = pbin.read(head);
        if (hr > 0) pbin.unread(head, 0, hr);
        isZip = hr == 4 && head[0] == 'P' && head[1] == 'K' && head[2] == 3 && head[3] == 4;
        File target = null;
        if (isZip) {
            cbSafe(cb, "正在从 UTM 包中抽取完整底座 vda.qcow2…", 0, 0);
            try (ZipInputStream zin = new ZipInputStream(pbin)) {
                ZipEntry ze;
                File foundFile = null;
                String foundName = null;
                while ((ze = zin.getNextEntry()) != null) {
                    String base = new File(ze.getName()).getName().toLowerCase(Locale.ROOT);
                    if (ze.isDirectory()) continue;
                    if (base.equals("vda.qcow2")) {
                        target = new File(dir, "vda.qcow2");
                        try (OutputStream fos = new BufferedOutputStream(new FileOutputStream(target))) {
                            ByteUtils.copyTo(zin, fos);
                        }
                        foundFile = target; foundName = target.getName();
                        break;
                    } else if (foundFile == null && (base.equals("vda.raw") || base.equals("vda.img"))) {
                        target = new File(dir, "vda.raw");
                        try (OutputStream fos = new BufferedOutputStream(new FileOutputStream(target))) {
                            ByteUtils.copyTo(zin, fos);
                        }
                        foundFile = target; foundName = target.getName();
                    }
                    zin.closeEntry();
                }
                if (foundFile == null) throw new IOException("压缩包内未找到 Data/vda.qcow2 底座磁盘文件");
            }
        } else {
            File tmp = new File(dir, "vda_base_import.bin");
            try (OutputStream fos = new BufferedOutputStream(new FileOutputStream(tmp))) {
                copyWithProgress(pbin, tmp, cb);
            }
            target = new File(dir, "vda" + baseDiskExt(displayName));
            renameOrCopy(tmp, target);
        }
        c.mainDisk = target.getName();
        formatUserdataIfBlank(c);
        save(c);
        cbSafe(cb, "底座主盘 vda 已就绪: " + target.getName(), 1, 1);
    }

    public void importBaseIntoVmFromUri(VmConfig c, Uri uri, String displayName, ProgressCb cb) throws Exception {
        InputStream in = context.getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("无法打开底座文件");
        try { importBaseIntoVm(c, in, displayName, cb); } finally { in.close(); }
    }

    public void downloadBaseIntoVm(VmConfig c, String urlStr, ProgressCb cb) throws Exception {
        URLConnection conn = new URL(urlStr).openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(60000);
        String path = conn.getURL().getPath();
        String name = path.substring(path.lastIndexOf('/') + 1);
        InputStream in = conn.getInputStream();
        try { importBaseIntoVm(c, in, name, cb); } finally { try { in.close(); } catch (Exception ignored) {} }
    }

    private void placeMainDisk(VmConfig c, File src) throws IOException {
        File dir = vmDir(c.id);
        String n = src.getName().toLowerCase(Locale.ROOT);
        if (n.endsWith(".qcow2")) {
            File target = new File(dir, "vda.qcow2");
            renameOrCopy(src, target);
            c.mainDisk = "vda.qcow2";
        } else {
            File rawConverted = SparseImage.ensureRaw(src, new File(dir, "vda_sparse_conv.tmp"));
            File target = new File(dir, "vda.raw");
            renameOrCopy(rawConverted, target);
            if (rawConverted != src) rawConverted.delete();
            src.delete();
            c.mainDisk = "vda.raw";
        }
    }

    public void convertQcow2ToRaw(File qcow, File rawOut) throws Exception {
        StringBuilder log = new StringBuilder();
        List<String> args = new ArrayList<>();
        args.add("convert");
        args.add("-U");
        args.add("-f");
        args.add("qcow2");
        args.add("-O");
        args.add("raw");
        args.add(qcow.getAbsolutePath());
        args.add(rawOut.getAbsolutePath());
        int rc = runNativeBinary("libqemu_img.so", args, qcow.getParentFile(), log, 600);
        if (rc != 0) throw new IOException("qemu-img convert 失败 (rc=" + rc + "): " + tailStr(log.toString(), 600));
    }

    public void convertMainDiskQcow2ToRaw(VmConfig c, ProgressCb cb) throws Exception {
        if (c.mainDisk == null || !c.mainDisk.endsWith(".qcow2")) return;
        File qcow = fileOf(c, c.mainDisk);
        File raw = new File(vmDir(c.id), "vda.raw");
        File tmp = new File(vmDir(c.id), "vda.converting.raw");
        cbSafe(cb, "正在将主盘转换为 raw（稀疏写入）…", 0, 0);
        convertQcow2ToRaw(qcow, tmp);
        if (raw.exists()) raw.delete();
        if (!tmp.renameTo(raw)) { copyFile(tmp, raw); tmp.delete(); }
        qcow.delete();
        c.mainDisk = "vda.raw";
        save(c);
    }

    public long flashToGptPartition(VmConfig c, String partName, File image) throws Exception {
        File disk = fileOf(c, c.mainDisk);
        if (disk == null || !disk.isFile()) throw new IOException("当前虚拟机还没有主 GPT 磁盘（vda）");
        if (disk.getName().toLowerCase(Locale.ROOT).endsWith(".qcow2")) {
            throw new IOException("主盘是 qcow2，请先点“主盘转 raw”再刷入分区（KERNEL 直启模式无需刷入即可用 boot 文件启动）");
        }
        Map<String, GptDisk.Partition> map = GptDisk.readByName(disk);
        GptDisk.Partition p = map.get(partName);
        if (p == null) throw new IOException("主盘 GPT 中找不到分区: " + partName + "（现有: " + map.keySet() + "）");
        File img = SparseImage.ensureRaw(image, new File(image.getParentFile(), image.getName() + ".raw"));
        return GptDisk.writePartition(disk, p, img, true);
    }

    public int runNativeBinary(String soName, List<String> args, File workDir, StringBuilder logOut, long timeoutSec) throws Exception {
        return runNativeBinary(soName, args, workDir, logOut, timeoutSec, null);
    }

    public int runNativeBinary(String soName, List<String> args, File workDir, StringBuilder logOut, long timeoutSec, java.util.Map<String, String> extraEnv) throws Exception {
        String nativeDir = context.getApplicationInfo().nativeLibraryDir;
        List<String> cmd = new ArrayList<>();
        cmd.add(new File(nativeDir, soName).getAbsolutePath());
        cmd.addAll(args);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workDir != null && workDir.isDirectory() ? workDir : context.getFilesDir());
        pb.redirectErrorStream(true);
        pb.environment().put("LD_LIBRARY_PATH", nativeDir);
        if (extraEnv != null) pb.environment().putAll(extraEnv);
        Process p = pb.start();
        final StringBuilder buffer = new StringBuilder();
        Thread reader = new Thread(new Runnable() {
            @Override public void run() {
                try (java.io.BufferedReader br = new java.io.BufferedReader(
                        new java.io.InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        synchronized (buffer) {
                            if (buffer.length() < 200000) buffer.append(line).append('\n');
                        }
                    }
                } catch (Exception ignored) {}
            }
        });
        reader.start();
        boolean finished = p.waitFor(timeoutSec, TimeUnit.SECONDS);
        if (!finished) {
            p.destroyForcibly();
            throw new IOException(soName + " 执行超时");
        }
        reader.join(3000);
        if (logOut != null) synchronized (buffer) { logOut.append(buffer); }
        return p.exitValue();
    }

    private static void copyWithProgress(InputStream in, File out, ProgressCb cb) throws IOException {
        copyWithProgress(in, out, cb, -1);
    }

    private static void copyWithProgress(InputStream in, File out, ProgressCb cb, long total) throws IOException {
        out.getParentFile().mkdirs();
        long done = 0;
        try (OutputStream fos = new BufferedOutputStream(new FileOutputStream(out))) {
            byte[] buf = new byte[262144];
            int n;
            long lastReport = 0;
            while ((n = in.read(buf)) != -1) {
                fos.write(buf, 0, n);
                done += n;
                if (cb != null && done - lastReport > 1024 * 1024) {
                    lastReport = done;
                    cb.onProgress("正在复制/下载镜像…", done, total);
                }
            }
        }
    }

    private static void cbSafe(ProgressCb cb, String msg, long done, long total) {
        if (cb != null) cb.onProgress(msg, done, total);
    }

    public static byte[] readSmallFile(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            ByteUtils.copyTo(in, bos);
            return bos.toByteArray();
        }
    }

    public static void copyFile(File src, File dst) throws IOException {
        if (src == null || dst == null) return;
        if (src.getCanonicalPath().equals(dst.getCanonicalPath())) return;
        dst.getParentFile().mkdirs();
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            ByteUtils.copyTo(in, out);
        }
    }

    private static void renameOrCopy(File src, File dst) throws IOException {
        if (src.getCanonicalPath().equals(dst.getCanonicalPath())) return;
        if (dst.exists()) dst.delete();
        if (!src.renameTo(dst)) {
            copyFile(src, dst);
            src.delete();
        }
    }

    public static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }

    static String tailStr(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(s.length() - max);
    }

    public static String tail(File f, int maxBytes) {
        try {
            if (!f.exists()) return "（尚无文件 " + f.getName() + "）";
            long len = f.length();
            long start = Math.max(0, len - maxBytes);
            try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                raf.seek(start);
                byte[] b = new byte[(int) (len - start)];
                raf.readFully(b);
                return new String(b, StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            return "读取日志失败: " + e.getMessage();
        }
    }
}

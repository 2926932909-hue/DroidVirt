package com.droidvirt.emulator.vm;

import android.content.Context;
import android.content.Intent;

import com.droidvirt.emulator.core.BootImage;
import com.droidvirt.emulator.core.ByteUtils;
import com.droidvirt.emulator.core.GptDisk;
import com.droidvirt.emulator.core.QemuArgs;
import com.droidvirt.emulator.core.RamdiskMerger;
import com.droidvirt.emulator.core.VbmetaTool;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Manages QEMU guest processes (one independent process + work directory per VM), HMP control and boot prep. */
public final class VmEngine {
    public interface EventCb {
        void onEvent(String vmId, String message, boolean ok);
    }

    private static final class Inst {
        final Process proc;
        final VmConfig cfg;
        final long startedAt = System.currentTimeMillis();
        Inst(Process p, VmConfig c) { proc = p; cfg = c; }
    }

    private static final Map<String, Inst> RUNNING = new HashMap<>();
    private static final Map<String, String> LAST_ERROR = new HashMap<>();

    private VmEngine() {}

    public static synchronized boolean isRunning(String vmId) {
        Inst i = RUNNING.get(vmId);
        if (i == null) return false;
        if (!i.proc.isAlive()) {
            RUNNING.remove(vmId);
            return false;
        }
        return true;
    }

    public static synchronized int vncPortFor(String vmId, int fallbackDisplay) {
        Inst i = RUNNING.get(vmId);
        return i != null ? 5900 + i.cfg.vncDisplay : 5900 + fallbackDisplay;
    }

    public static synchronized String lastError(String vmId) { return LAST_ERROR.get(vmId); }

    public static void startAsync(final Context context, final String vmId, final EventCb cb) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String msg = startBlocking(context.getApplicationContext(), vmId);
                    notifyCb(cb, vmId, msg, true);
                } catch (Exception e) {
                    LAST_ERROR.put(vmId, e.getMessage() == null ? String.valueOf(e) : e.getMessage());
                    notifyCb(cb, vmId, "启动失败: " + e.getMessage(), false);
                }
            }
        }, "qemu-start-" + vmId);
        t.start();
    }

    private static String startBlocking(final Context ctx, final String vmId) throws Exception {
        synchronized (VmEngine.class) {
            if (isRunning(vmId)) return "虚拟机已在运行中";
        }
        VmStore store = new VmStore(ctx);
        VmConfig cfg = store.load(vmId);
        if (cfg == null) throw new IOException("虚拟机配置不存在: " + vmId);
        File dir = store.vmDir(vmId);
        dir.mkdirs();

        killStaleOrphans(dir.getCanonicalPath());

        com.droidvirt.emulator.core.PatchManager.init(ctx);
        QemuArgs.Input in = new QemuArgs.Input();
        in.nativeLibraryDir = ctx.getApplicationInfo().nativeLibraryDir;
        boolean uefi = QemuArgs.MODE_UEFI.equals(cfg.bootMode);
        File share = store.ensureShare(uefi);
        in.qemuShareDir = share.getAbsolutePath();
        in.arch = cfg.arch;
        in.bootMode = cfg.bootMode;
        in.displayDevice = cfg.displayDevice;
        in.cpuModel = cfg.cpuModel;

        in.cpuCores = cfg.cpuCores;
        in.memoryMb = cfg.memoryMb;
        File kvm = new File("/dev/kvm");
        in.kvmAvailable = kvm.canRead() && kvm.canWrite();

        // Main GPT disk (vda): if missing, create a blank standard GPT partition layout as sparse raw
        File mainDisk = store.fileOf(cfg, cfg.mainDisk);
        if (mainDisk == null || !mainDisk.isFile()) {
            mainDisk = new File(dir, "vda.raw");
            createDefaultMainGpt(mainDisk);
            cfg.mainDisk = "vda.raw";
            store.save(cfg);
        }
        in.systemDiskPath = mainDisk.getAbsolutePath();

        // Userdata disk (vdb): must be second virtio-blk because fstab mounts /dev/block/vdb at /data
        File userdata = store.ensureUserdataFile(cfg);
        store.save(cfg);
        in.userdataDiskPath = userdata.getAbsolutePath();

        List<String> extraAbs = new ArrayList<>();
        for (String rel : cfg.extraDisks) {
            File f = store.fileOf(cfg, rel);
            if (f != null && f.isFile()) extraAbs.add(f.getAbsolutePath());
        }
        in.extraDiskPaths = extraAbs;

        if (!uefi) {
            File activeBoot = pickGenericBoot(cfg, store);
            File rawKernelOut = new File(dir, "runtime_kernel.bin");
            File customK = cfg.kernelImage != null && !cfg.kernelImage.isEmpty() ? store.fileOf(cfg, cfg.kernelImage) : null;
            if (customK != null && customK.isFile()) {
                copyFile(customK, rawKernelOut);
            } else {
                BootImage.extractKernel(activeBoot, rawKernelOut);
            }
            File kernelOut = new File(dir, "runtime_kernel_prepared.bin");
            com.droidvirt.emulator.core.KernelPreparer.Result kr;
            try {
                kr = com.droidvirt.emulator.core.KernelPreparer.prepare(rawKernelOut, kernelOut);
            } catch (Exception ke) {
                kr = new com.droidvirt.emulator.core.KernelPreparer.Result();
                kr.kernelFile = rawKernelOut;
                kr.summary = "内核自动解压未执行（" + ke.getMessage() + "），使用原始内核文件";
            }
            try (java.io.FileWriter fw = new java.io.FileWriter(new File(dir, "kernel_prep.txt"))) {
                fw.write(kr.summary + "\n");
            } catch (Exception ignored) {}
            in.legacyGic = kr.is32BitArm || (BootImage.read(activeBoot).headerVersion <= 2);
            File vendorFile = store.fileOf(cfg, cfg.vendorBoot);
            File extraRam = store.fileOf(cfg, cfg.extraRamdisk);
            File initrdOut = new File(dir, "runtime_initrd.img");
            String baseCmd;
            if (cfg.rawInitrd) {
                extractRawRamdisk(activeBoot, initrdOut);
                BootImage.Info rawBi = BootImage.read(activeBoot);
                baseCmd = rawBi.cmdline != null ? rawBi.cmdline : "";
            } else {
                RamdiskMerger.Result mr = RamdiskMerger.build(activeBoot, vendorFile, extraRam, false, initrdOut);
                baseCmd = mr.cmdline == null ? "" : mr.cmdline;
            }
            if (kr.is32BitArm && (in.cpuModel == null || in.cpuModel.trim().isEmpty() || in.cpuModel.trim().startsWith("max"))) {
                in.cpuModel = "cortex-a15";
            }
            in.kernelPath = kernelOut.getAbsolutePath();
            in.initrdPath = initrdOut.getAbsolutePath();
            StringBuilder cmd = new StringBuilder(baseCmd);
            if (!cfg.keepHardwareCmdline) {
                if (!cmd.toString().contains("console=ttyAMA0")) cmd.append(" console=ttyAMA0,115200");
                if (!cmd.toString().contains("androidboot.console=")) cmd.append(" androidboot.console=ttyAMA0");
            }
            if (cfg.hardwareValue != null && !cfg.hardwareValue.trim().isEmpty()) {
                // Remove any existing androidboot.hardware= token so our override wins cleanly
                StringBuilder clean = new StringBuilder();
                for (String tok : baseCmd.split("\\s+")) {
                    if (!tok.isEmpty() && !tok.startsWith("androidboot.hardware=")) clean.append(tok).append(' ');
                }
                cmd = clean;
                cmd.append(" androidboot.hardware=").append(cfg.hardwareValue.trim());
            } else if (!cfg.keepHardwareCmdline && !cmd.toString().contains("androidboot.hardware=")) {
                cmd.append(" androidboot.hardware=virtio");
            }
            if (cfg.cmdlineExtra != null && !cfg.cmdlineExtra.trim().isEmpty()) {
                cmd.append(' ').append(cfg.cmdlineExtra.trim());
            }
            if (cfg.rootEnabled) {
                cmd.append(" androidboot.verifiedbootstate=orange androidboot.vbmeta.device_state=unlocked")
                        .append(" androidboot.veritymode=disabled androidboot.vbmeta.flags=3");
            }
            in.cmdline = RamdiskMerger.sanitizeCmdline(cmd.toString());
            try {
                java.util.Map<String, Object> mctx = new java.util.HashMap<>();
                mctx.put("cmdline", in.cmdline); mctx.put("config", cfg);
                Object pr = com.droidvirt.emulator.core.PatchManager.apply("cmdline", mctx);
                if (pr instanceof String && !((String) pr).isEmpty()) in.cmdline = (String) pr;
            } catch (Throwable ignored) {}
        } else {
            File code = new File(share, "edk2-aarch64-code.fd");
            if (!code.isFile()) code = new File(share, "edk2-x86_64-code.fd");
            File varsTemplate = new File(share, "edk2-aarch64-vars.fd");
            File varsLocal = new File(dir, "efi_vars.fd");
            if (!varsLocal.isFile() || varsLocal.length() != varsTemplate.length()) {
                copySparseFile(varsTemplate, varsLocal);
            }
            in.firmwareCode = code.getAbsolutePath();
            in.firmwareVars = varsLocal.getAbsolutePath();
        }

        // Ensure ports are free (in case another process occupied them while stopped)
        if (!portFree(5900 + cfg.vncDisplay)) {
            while (!portFree(5900 + cfg.vncDisplay)) cfg.vncDisplay++;
        }
        cfg.monitorPort = VmStore.findFreeTcpPort(cfg.monitorPort);
        while (!portFree(cfg.monitorPort)) cfg.monitorPort++;
        cfg.adbPort = VmStore.findFreeTcpPort(cfg.adbPort);
        while (!portFree(cfg.adbPort)) cfg.adbPort++;
        store.save(cfg);

        in.vncDisplay = cfg.vncDisplay;
        in.monitorPort = cfg.monitorPort;
        in.adbPort = cfg.adbPort;
        in.serialLogPath = new File(dir, "serial.log").getAbsolutePath();
        File prevSerial = new File(dir, "serial.prev.log");
        File curSerial = new File(dir, "serial.log");
        if (curSerial.isFile()) {
            if (prevSerial.exists()) prevSerial.delete();
            curSerial.renameTo(prevSerial);
        }

        File kernelRawFallback = rawKernelOutFile(dir);
        String prepSummary = readSmallText(new File(dir, "kernel_prep.txt"));
        Process proc = null;
        String lastExitTail = "";
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                java.util.Map<String, Object> pctx = new java.util.HashMap<>();
                pctx.put("input", in); pctx.put("config", cfg); pctx.put("dir", dir);
                com.droidvirt.emulator.core.PatchManager.apply("qemuInput", pctx);
            } catch (Throwable ignored) {}
            QemuArgs.Plan plan = QemuArgs.build(in);
            try {
                java.util.Map<String, Object> actx = new java.util.HashMap<>();
                actx.put("args", plan.command); actx.put("config", cfg); actx.put("dir", dir);
                com.droidvirt.emulator.core.PatchManager.apply("qemuArgs", actx);
            } catch (Throwable ignored) {}
            ProcessBuilder pb = new ProcessBuilder(plan.command);
            pb.directory(dir);
            pb.redirectErrorStream(true);
            File qemuLog = new File(dir, "qemu.log");
            pb.redirectOutput(qemuLog);
            for (Map.Entry<String, String> e : plan.environment.entrySet()) {
                pb.environment().put(e.getKey(), e.getValue());
            }
            proc = pb.start();
            synchronized (VmEngine.class) {
                RUNNING.put(vmId, new Inst(proc, cfg));
            }

            if (attempt == 0) {
                try {
                    Intent svc = new Intent(ctx, com.droidvirt.emulator.android.VmService.class);
                    ctx.startForegroundService(svc);
                } catch (Exception ignored) {}
            }

            Thread.sleep(3000);
            if (proc.isAlive()) break;
            int rc = proc.exitValue();
            lastExitTail = VmStore.tail(qemuLog, 6000);
            synchronized (VmEngine.class) { RUNNING.remove(vmId); }
            // Fallback: if prepared kernel was rejected by QEMU loader, retry once with original boot kernel bytes
            if (attempt == 0 && lastExitTail.contains("could not load kernel") && kernelRawFallback != null
                    && kernelRawFallback.isFile() && kernelRawFallback.length() > 0
                    && !kernelRawFallback.getAbsolutePath().equals(in.kernelPath)) {
                in.kernelPath = kernelRawFallback.getAbsolutePath();
                continue;
            }
            throw new IOException(buildKernelFailMessage(rc, dir, in, krSummary(prepSummary), lastExitTail));
        }

        final Process finalProc = proc;
        final String id = vmId;
        final Context appCtx = ctx;
        Thread watcher = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    int exit = finalProc.waitFor();
                    synchronized (VmEngine.class) { RUNNING.remove(id); }
                    String tail = VmStore.tail(new File(store.vmDir(id), "qemu.log"), 1500);
                    LAST_ERROR.put(id, "QEMU 退出 (code=" + exit + "): " + tail);
                    stopServiceIfIdle(appCtx);
                } catch (Exception ignored) {}
            }
        }, "qemu-watcher-" + vmId);
        watcher.setDaemon(true);
        watcher.start();

        LAST_ERROR.remove(vmId);
        return "虚拟机已启动 (VNC 127.0.0.1:" + (5900 + cfg.vncDisplay) + "，ADB 127.0.0.1:" + cfg.adbPort + ")";
    }

    private static File rawKernelOutFile(File dir) {
        File f = new File(dir, "runtime_kernel.bin");
        return f.isFile() ? f : null;
    }
    private static String readSmallText(File f) {
        if (!f.isFile()) return "(无 kernel_prep.txt)";
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            byte[] b = new byte[(int) Math.min(2048, f.length())];
            raf.readFully(b);
            return new String(b, StandardCharsets.UTF_8).trim();
        } catch (Exception e) { return "(读取失败)"; }
    }
    private static String krSummary(String s) { return s == null ? "" : s; }

    private static String buildKernelFailMessage(int rc, File dir, QemuArgs.Input in, String prepSummary, String logTail) {
        StringBuilder sb = new StringBuilder("QEMU 进程启动后立即退出 (exitCode=" + rc + ")\n");
        sb.append(logTail);
        try {
            File kf = in.kernelPath != null ? new File(in.kernelPath) : null;
            sb.append("\n—— 内核诊断信息 ——\n");
            sb.append("kernel 路径: ").append(in.kernelPath).append('\n');
            if (kf != null && kf.isFile()) {
                sb.append("kernel 大小: ").append(kf.length()).append(" 字节，文件头 32B: ");
                try (java.io.FileInputStream fis = new java.io.FileInputStream(kf)) {
                    byte[] h = new byte[32];
                    int n = fis.read(h);
                    StringBuilder hx = new StringBuilder();
                    for (int i = 0; i < Math.max(0, n); i++) hx.append(String.format("%02x ", h[i] & 0xff));
                    sb.append(hx.toString()).append('\n');
                }
            }
            sb.append("预处理记录: ").append(prepSummary).append('\n');
            sb.append("CPU 型号: ").append(in.cpuModel).append(" | 机器: ").append(in.legacyGic ? "virt,gic-version=2" : "virt")
                    .append(" | 内存: ").append(in.memoryMb).append("MB | -smp: ").append(in.cpuCores).append('\n');
        } catch (Exception ignored) {}
        return sb.toString();
    }

    private static File pickGenericBoot(VmConfig cfg, VmStore store) throws IOException {
        File bootStock = store.fileOf(cfg, cfg.bootStock);
        File bootPatch = store.fileOf(cfg, cfg.bootPatched);
        File ibStock = store.fileOf(cfg, cfg.initBootStock);
        File ibPatch = store.fileOf(cfg, cfg.initBootPatched);

        if (cfg.rootEnabled) {
            if (!"init_boot".equals(cfg.rootTarget) && bootPatch != null && bootPatch.isFile()) return bootPatch;
            if (!"boot".equals(cfg.rootTarget) && ibPatch != null && ibPatch.isFile()) return ibPatch;
            // Root requested but patched image missing -> fail clearly instead of silently booting non-root
            throw new IOException("已开启 Root，但找不到对应的已修补 boot 镜像。请在“一键 Root”里导入或在线修补，或关闭 Root 切回原版启动。");
        }
        if ("init_boot".equals(cfg.rootTarget) && ibStock != null && ibStock.isFile()) return ibStock;
        if (bootStock != null && bootStock.isFile()) return bootStock;
        if (ibStock != null && ibStock.isFile()) return ibStock;
        throw new IOException("尚未导入 boot / init_boot 镜像，且虚拟机没有可启动内核。请在“分区/boot 挂载”导入 boot，或导入完整系统包。");
    }

    public static File stockBootForPatch(VmConfig cfg, VmStore store) {
        File b = store.fileOf(cfg, cfg.bootStock);
        if (b != null && b.isFile() && (!"init_boot".equals(cfg.rootTarget))) return b;
        File ib = store.fileOf(cfg, cfg.initBootStock);
        if (ib != null && ib.isFile()) return ib;
        return b != null && b.isFile() ? b : ib;
    }

    public static File patchedDestFor(VmConfig cfg, VmStore store, File stock) {
        String name = (stock != null && stock.getName().startsWith("init_boot")) ? "init_boot_patched.img" : "boot_patched.img";
        return new File(store.vmDir(cfg.id), name);
    }

    private static void copyFile(File src, File dst) throws IOException {
        if (src.getAbsolutePath().equals(dst.getAbsolutePath())) return;
        try (java.io.InputStream inS = new java.io.FileInputStream(src); java.io.OutputStream outS = new java.io.FileOutputStream(dst)) {
            byte[] b = new byte[65536]; int n;
            while ((n = inS.read(b)) != -1) outS.write(b, 0, n);
        }
    }

    private static void extractRawRamdisk(File bootImage, File outFile) throws IOException {
        BootImage.Info bi = BootImage.read(bootImage);
        if (bi.ramdiskSize <= 0) throw new IOException("boot 镜像没有 ramdisk（ramdiskSize=0）");
        try (RandomAccessFile raf = new RandomAccessFile(bootImage, "r"); FileOutputStream fos = new FileOutputStream(outFile)) {
            raf.seek(bi.ramdiskOffset);
            byte[] buf = new byte[65536];
            long left = bi.ramdiskSize;
            while (left > 0) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) throw new IOException("读取原始 ramdisk 提前结束");
                fos.write(buf, 0, n);
                left -= n;
            }
        }
    }

    private static void createDefaultMainGpt(File disk) throws IOException {
        List<GptDisk.Spec> specs = new ArrayList<>();
        specs.add(new GptDisk.Spec("EFI", 256L * 1024 * 1024));
        specs.add(new GptDisk.Spec("super", 6144L * 1024 * 1024));
        specs.add(new GptDisk.Spec("metadata", 64L * 1024 * 1024));
        specs.add(new GptDisk.Spec("misc", 8L * 1024 * 1024));
        specs.add(new GptDisk.Spec("cache", 64L * 1024 * 1024));
        specs.add(new GptDisk.Spec("boot", 64L * 1024 * 1024));
        specs.add(new GptDisk.Spec("vendor_boot", 128L * 1024 * 1024));
        specs.add(new GptDisk.Spec("vbmeta", 16L * 1024 * 1024));
        specs.add(new GptDisk.Spec("dtbo", 16L * 1024 * 1024));
        specs.add(new GptDisk.Spec("persist", 16L * 1024 * 1024));
        GptDisk.create(disk, specs);
    }

    private static void copySparseFile(File src, File dst) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(src, "r")) {
            ByteUtils.copySparse(in, 0, dst, src.length());
        }
    }

    /** Scans /proc for orphaned QEMU processes launched from this VM directory and terminates them. */
    private static void killStaleOrphans(String vmDirCanonical) {
        File procDir = new File("/proc");
        File[] pids = procDir.listFiles();
        if (pids == null) return;
        for (File p : pids) {
            if (!p.getName().matches("\\d+")) continue;
            int pid;
            try { pid = Integer.parseInt(p.getName()); } catch (NumberFormatException e) { continue; }
            if (pid == android.os.Process.myPid()) continue;
            try (InputStream in = new FileInputStream(new File(p, "cmdline"))) {
                byte[] b = new byte[4096];
                int n = in.read(b);
                if (n <= 0) continue;
                String cmd = new String(b, 0, n, StandardCharsets.UTF_8).replace('\0', ' ');
                if (cmd.contains("libqemu_system_") && cmd.contains(vmDirCanonical)) {
                    try { android.os.Process.killProcess(pid); } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {}
        }
    }

    private static boolean portFree(int port) {
        try (java.net.ServerSocket ss = new java.net.ServerSocket(port, 1, InetAddress.getByName("127.0.0.1"))) {
            return true;
        } catch (Exception e) { return false; }
    }

    private static void notifyCb(EventCb cb, String vmId, String msg, boolean ok) {
        if (cb != null) cb.onEvent(vmId, msg, ok);
    }

    private static void stopServiceIfIdle(Context ctx) {
        boolean any;
        synchronized (VmEngine.class) {
            any = !RUNNING.isEmpty();
        }
        if (!any) {
            try { ctx.stopService(new Intent(ctx, com.droidvirt.emulator.android.VmService.class)); } catch (Exception ignored) {}
        }
    }

    public static synchronized void stop(String vmId, boolean force) {
        Inst i = RUNNING.get(vmId);
        if (i == null) return;
        if (force) {
            i.proc.destroyForcibly();
            RUNNING.remove(vmId);
        } else {
            hmpPort(i.cfg.monitorPort, "system_powerdown");
            i.proc.destroy(); // SIGTERM fallback alongside ACPI shutdown
            Thread t = new Thread(() -> {
                try { Thread.sleep(8000); } catch (Exception ignored) {}
                if (i.proc.isAlive()) i.proc.destroyForcibly();
            });
            t.setDaemon(true);
            t.start();
        }
    }

    public static void kill(String vmId) {
        synchronized (VmEngine.class) {
            Inst i = RUNNING.get(vmId);
            if (i != null) {
                try { i.proc.destroyForcibly(); } catch (Exception ignored) {}
                RUNNING.remove(vmId);
            }
        }
    }

    public static String hmp(String vmId, String cmd) {
        Inst i;
        synchronized (VmEngine.class) { i = RUNNING.get(vmId); }
        if (i != null) return hmpPort(i.cfg.monitorPort, cmd);
        return "虚拟机未在运行";
    }

    public static String hmpPort(int monitorPort, String cmd) {
        StringBuilder sb = new StringBuilder();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", monitorPort), 1500);
            s.setSoTimeout(500);
            OutputStream out = s.getOutputStream();
            out.write((cmd + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            Thread.sleep(250);
            InputStream in = s.getInputStream();
            byte[] buf = new byte[4096];
            while (in.available() > 0 || sb.length() == 0) {
                int n = in.read(buf);
                if (n < 0) break;
                sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                if (sb.lastIndexOf("(qemu)") >= 0) break;
            }
        } catch (Exception e) {
            sb.append("HMP 连接失败: ").append(e.getMessage());
        }
        return sb.toString();
    }
}

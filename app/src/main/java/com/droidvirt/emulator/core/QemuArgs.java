package com.droidvirt.emulator.core;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Builds QEMU argv directly as a List<String> for ProcessBuilder (no shell, no command injection). */
public final class QemuArgs {
    public static final String MODE_KERNEL = "KERNEL";
    public static final String MODE_UEFI = "UEFI";

    public static final class Input {
        public String nativeLibraryDir;
        public String qemuShareDir;
        public String arch = "arm64"; // arm64 or x86_64 (guest)
        public String bootMode = MODE_KERNEL;
        public int cpuCores = 4;
        public int memoryMb = 3072;
        public boolean kvmAvailable = false;
        public int vncDisplay = 45; // TCP port = 5900 + vncDisplay
        public int monitorPort = 15445;
        public int adbPort = 15555;
        public boolean networkEnabled = true;
        public String kernelPath;
        public String initrdPath;
        public String cmdline;
        public String firmwareCode;
        public String firmwareVars;
        public String systemDiskPath;
        public boolean systemDiskSnapshot = false;
        public String userdataDiskPath;
        public String partitionDiskPath;
        public boolean partitionDiskEnabled = true;
        public List<String> extraDiskPaths = new ArrayList<>();
        public String serialLogPath;
        public String extraArgs;
        public String displayDevice = "virtio-gpu-pci";
        public String cpuModel;
        public boolean legacyGic = false;
    }

    public static final class Plan {
        public final List<String> command = new ArrayList<>();
        public final Map<String, String> environment = new HashMap<>();
        public int vncPort;
        public int monitorPort;
        public int adbPort;
    }

    private QemuArgs() {}

    public static Plan build(Input in) {
        if (in.nativeLibraryDir == null || in.nativeLibraryDir.isEmpty()) throw new IllegalArgumentException("nativeLibraryDir 不能为空");
        boolean x86 = "x86_64".equals(in.arch);
        Plan plan = new Plan();
        String binaryName = x86 ? "libqemu_system_x86_64.so" : "libqemu_system_aarch64.so";
        List<String> c = plan.command;
        c.add(in.nativeLibraryDir + File.separator + binaryName);

        if (in.qemuShareDir != null && !in.qemuShareDir.isEmpty()) {
            add(c, "-L", in.qemuShareDir);
        }
        add(c, "-machine", in.legacyGic ? "virt,gic-version=2" : "virt");
        if (in.kvmAvailable) {
            add(c, "-accel", "kvm");
            add(c, "-cpu", "host");
        } else {
            add(c, "-accel", "tcg,tb-size=1024,thread=multi");
            add(c, "-cpu", (in.cpuModel != null && !in.cpuModel.trim().isEmpty()) ? in.cpuModel.trim() : (x86 ? "max" : "max,pauth-impdef=on"));
        }
        add(c, "-m", String.valueOf(Math.max(512, in.memoryMb)));
        add(c, "-smp", String.valueOf(Math.max(1, Math.min(16, in.cpuCores))));

        add(c, "-device", (in.displayDevice == null || in.displayDevice.trim().isEmpty()) ? "virtio-gpu-pci" : in.displayDevice.trim());
        plan.vncPort = 5900 + in.vncDisplay;
        add(c, "-vnc", "127.0.0.1:" + in.vncDisplay);

        add(c, "-device", "qemu-xhci,id=usb0");
        add(c, "-device", "usb-tablet,bus=usb0.0");
        add(c, "-device", "usb-kbd,bus=usb0.0");
        add(c, "-device", "virtio-rng-pci");

        plan.monitorPort = in.monitorPort;
        add(c, "-monitor", "tcp:127.0.0.1:" + in.monitorPort + ",server,nowait");
        if (in.serialLogPath != null && !in.serialLogPath.isEmpty()) {
            add(c, "-serial", "file:" + in.serialLogPath);
        }

        plan.adbPort = in.adbPort;
        if (in.networkEnabled) {
            int fastbootPort = in.adbPort + 1;
            add(c, "-netdev", "user,id=net0,hostfwd=tcp:127.0.0.1:" + in.adbPort + "-:5555,hostfwd=tcp:127.0.0.1:" + fastbootPort + "-:5554");
            add(c, "-device", "virtio-net-pci,netdev=net0,romfile=");
        } else {
            add(c, "-nic", "none");
        }

        if (MODE_UEFI.equals(in.bootMode)) {
            if (isNonEmpty(in.firmwareCode)) {
                add(c, "-drive", "file=" + in.firmwareCode + ",if=pflash,unit=0,format=raw,readonly=on,file.locking=off");
            }
            if (isNonEmpty(in.firmwareVars)) {
                add(c, "-drive", "file=" + in.firmwareVars + ",if=pflash,unit=1,format=raw,file.locking=off");
            }
        } else {
            if (isNonEmpty(in.kernelPath)) add(c, "-kernel", in.kernelPath);
            if (isNonEmpty(in.initrdPath) && new File(in.initrdPath).exists()) add(c, "-initrd", in.initrdPath);
            String cmd = in.cmdline == null ? "" : in.cmdline.trim();
            if (cmd.isEmpty()) cmd = "console=tty0 console=ttyAMA0,115200 androidboot.console=ttyAMA0 androidboot.hardware=virtio";
            add(c, "-append", cmd);
        }

        Set<String> usedDrives = new LinkedHashSet<>();
        int bootIndex = 1;
        // Disk order matters for Android fstab: first virtio-blk -> /dev/block/vda (GPT system/super/boot),
        // second virtio-blk -> /dev/block/vdb (userdata). Keep stable order in both KERNEL and UEFI modes.
        if (isNonEmpty(in.systemDiskPath)) {
            addDrive(c, in.systemDiskPath, "disk_main", bootIndex++, in.systemDiskSnapshot);
            usedDrives.add(canonicalOrAbsolute(in.systemDiskPath));
        }
        String userdata = isNonEmpty(in.userdataDiskPath) ? in.userdataDiskPath
                : (in.partitionDiskEnabled ? in.partitionDiskPath : null);
        if (isNonEmpty(userdata)) {
            String p = canonicalOrAbsolute(userdata);
            if (usedDrives.add(p)) {
                addDrive(c, userdata, "disk_userdata", bootIndex++, false);
            }
        }
        if (in.extraDiskPaths != null) {
            int idx = 0;
            for (String extra : in.extraDiskPaths) {
                if (!isNonEmpty(extra)) continue;
                String p = canonicalOrAbsolute(extra);
                if (!usedDrives.add(p)) continue;
                addDrive(c, extra, "disk_extra" + (idx++), bootIndex++, false);
            }
        }

        if (in.extraArgs != null && !in.extraArgs.trim().isEmpty()) {
            c.addAll(tokenize(in.extraArgs));
        }

        plan.environment.put("LD_LIBRARY_PATH", in.nativeLibraryDir);
        plan.environment.put("HOME", in.nativeLibraryDir);
        plan.environment.put("QEMU_AUDIO_DRV", "none");
        return plan;
    }

    private static void addDrive(List<String> c, String path, String id, int bootIndex, boolean snapshot) {
        String fmt = path.toLowerCase(java.util.Locale.ROOT).endsWith(".qcow2") ? "qcow2" : "raw";
        String opts = "file=" + path + ",if=none,id=" + id + ",format=" + fmt
                + ",discard=unmap,detect-zeroes=unmap,file.locking=off";
        if (snapshot) opts += ",snapshot=on";
        add(c, "-drive", opts);
        String dev = "virtio-blk-pci,drive=" + id + (bootIndex > 0 ? ",bootindex=" + bootIndex : "");
        add(c, "-device", dev);
    }

    static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean hasToken = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (quote != 0) {
                if (ch == quote) quote = 0;
                else cur.append(ch);
            } else if (ch == '\'' || ch == '"') {
                quote = ch;
                hasToken = true;
            } else if (Character.isWhitespace(ch)) {
                if (cur.length() > 0 || hasToken) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    hasToken = false;
                }
            } else {
                cur.append(ch);
            }
        }
        if (cur.length() > 0 || hasToken) out.add(cur.toString());
        return out;
    }

    private static String canonicalOrAbsolute(String p) {
        try { return new File(p).getCanonicalPath(); } catch (Exception e) { return new File(p).getAbsolutePath(); }
    }

    private static boolean isNonEmpty(String s) { return s != null && !s.trim().isEmpty(); }

    private static void add(List<String> c, String a, String b) { c.add(a); c.add(b); }
}

package com.droidvirt.emulator.core;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Diagnoses whether a boot/vendor_boot pair is compatible with QEMU virt display & storage drivers. */
public final class ImageDoctor {
    public static final class Report {
        public final List<String> lines = new ArrayList<>();
        public int riskLevel = 0; // 0 = OK, 1 = WARN, 2 = HIGH RISK
        public String verdict = "";
        public final List<String> hardwareCandidates = new ArrayList<>();

        void add(int level, String text) {
            if (level > riskLevel) riskLevel = level;
            String tag = level == 0 ? "[正常] " : (level == 1 ? "[注意] " : "[高风险] ");
            lines.add(tag + text);
        }
    }

    private ImageDoctor() {}

    public static Report inspect(File boot, File vendorBoot) {
        return inspect(boot, vendorBoot, false);
    }

    public static Report inspect(File boot, File vendorBoot, boolean customBootMode) {
        Report r = new Report();
        inspectBoot(boot, r, customBootMode);
        inspectVendor(vendorBoot, r);

        String verdict;
        if (r.riskLevel == 0) {
            verdict = "✅ 体检结论：未发现明显厂商专有驱动冲突，适合在 QEMU virt 平台尝试 KERNEL 直启。";
        } else if (r.riskLevel == 1) {
            verdict = "⚠ 体检结论：存在轻度兼容风险（见上方「注意」项）。通常自动 fstab 改写与 qemu-gpu 兜底可缓解；若仍黑屏请查看控制台「日志」。";
        } else {
            verdict = "⛔ 体检结论：检测到实体机厂商专用驱动特征。如果厂商内核依赖专有 GPU/SoC 驱动，QEMU virt 不模拟这些硬件，会导致驱动加载失败或无显示输出。\n"
                    + "建议：改用 QEMU virt 专用镜像，或用「GSI 通用系统镜像 + QEMU virt 的 boot/vendor_boot」，而非整套厂商 ROM。";
        }
        r.verdict = verdict;
        r.lines.add("");
        r.lines.add(verdict);
        return r;
    }

    private static void inspectBoot(File boot, Report r, boolean customBootMode) {
        if (boot == null || !boot.isFile()) {
            r.add(1, "未导入通用 boot/init_boot 镜像，无法检查内核与通用 ramdisk。");
            return;
        }
        if (!BootImage.isBootImage(boot)) {
            r.add(2, "boot 文件 " + boot.getName() + " 不是标准 ANDROID! 镜像（可能是 payload.bin 内提取未解包的分区或专有封装）。");
            return;
        }
        try {
            BootImage.Info bi = BootImage.read(boot);
            r.add(0, "boot 头 v" + bi.headerVersion + "，kernel=" + ByteUtils.humanBytes(bi.kernelSize)
                    + "，ramdisk=" + ByteUtils.humanBytes(bi.ramdiskSize));

            byte[] kFull = readSlice(boot, bi.kernelOffset, Math.min(bi.kernelSize, 128L * 1024 * 1024));
            KernelPreparer.Result kr = KernelPreparer.analyze(kFull);
            if (kr.is32BitArm) {
                r.add(1, "内核类型：" + kr.summary + "。老 32 位内核直启时 App 会自动切 cortex-a15 与 gic-version=2；若 CPU 内核本身不支持 QEMU virt 板级地址仍会卡死。");
            } else {
                r.add(0, "内核类型：" + kr.summary + "。");
            }

            if (bi.ramdiskSize > 0) {
                byte[] rh = readSlice(boot, bi.ramdiskOffset, Math.min(16, bi.ramdiskSize));
                int fmt = compressionKind(rh);
                if (fmt != 0) {
                    r.add(0, "通用 ramdisk 压缩格式为「" + formatName(fmt) + "」，支持自动解压合并。");
                } else {
                    r.add(1, "通用 ramdisk 头部不是 LZ4 legacy / LZ4 frame / gzip / cpio 常见格式，自动合并可能失败。");
                }
            }

            if (bi.headerVersion <= 2) {
                r.add(2, "这是 boot header v" + bi.headerVersion + "（早期 Android 4.x–7.x 镜像格式）。这类 ROM 原装内核多为特定手机 SoC（如高通 MSM8x60/MSM8960、Exynos、MTK）专用 Linux 3.x 内核：① 不含 QEMU virt 板级机器支持；② 不含 virtio-gpu DRM 显示驱动，Android 4.x 图形栈无法直接使用 virtio-gpu-pci 出图。原装厂商 boot 内核对 QEMU virt 属于硬不兼容。");
            }

            try {
                byte[] rh = readSlice(boot, bi.ramdiskOffset, Math.min(bi.ramdiskSize, 128L * 1024 * 1024));
                if (bi.ramdiskSize > 0 && compressionKind(rh) != 0) {
                    byte[] rawR = Lz4Legacy.decompressAuto(rh);
                    Map<String, Cpio.Entry> gm = Cpio.parse(rawR);
                    for (String k : gm.keySet()) {
                        if (k.startsWith("init.") && k.endsWith(".rc") && !k.contains("/") && k.length() > 7) {
                            String mid = k.substring(5, k.length() - 3);
                            if (mid.isEmpty() || mid.equals("usb") || mid.equals("usb.configfs") || mid.equals("environ")) continue;
                            if (mid.startsWith("recovery.") || mid.startsWith("first_stage") || mid.equals("rc")) continue;
                            if (!r.hardwareCandidates.contains(mid)) r.hardwareCandidates.add(mid);
                        }
                    }
                    if (!r.hardwareCandidates.isEmpty()) {
                        r.add(0, "ramdisk 内检测到 init.<hardware>.rc 硬件脚本标识: " + join(r.hardwareCandidates) + "（可在体检弹窗点「匹配启动参数」一键应用对应 androidboot.hardware 与原样 ramdisk）");
                    } else {
                        r.add(1, "ramdisk 根目录未找到 init.<hardware>.rc 文件（老 ROM 也可能放在 /etc/init 或子目录）。");
                    }
                    if (!gm.containsKey("init.virtio.rc") && !customBootMode) {
                        r.add(1, "ramdisk 中没有 init.virtio.rc：若默认强制塞入 androidboot.hardware=virtio，init 会找不到硬件初始化脚本，导致挂载/显示服务起不来。非 QEMU virt 专用 ROM 建议在体检弹窗点「匹配启动参数」。");
                    }
                }
            } catch (Exception ignoreEx) {
                r.lines.add("（通用 ramdisk 自动解析跳过: " + ignoreEx.getMessage() + "）");
            }

            String cmd = bi.cmdline != null ? bi.cmdline : "";
            if (cmd.contains("androidboot.hardware=")) {
                int idx = cmd.indexOf("androidboot.hardware=");
                String val = cmd.substring(idx, Math.min(cmd.length(), idx + 48)).split(" ")[0];
                r.add(val.equals("androidboot.hardware=virtio") ? 0 : 1,
                        "boot cmdline 已含 " + val + (val.equals("androidboot.hardware=virtio") ? "" : "（非 virtio 硬件标识，App 仅在未指定时补默认 hardware=virtio）"));
            }
        } catch (Exception e) {
            r.add(2, "解析 boot 失败：" + e.getMessage());
        }
    }

    private static void inspectVendor(File vendorBoot, Report r) {
        if (vendorBoot == null || !vendorBoot.isFile()) {
            r.add(1, "未挂载 vendor_boot。若通用 boot ramdisk 不含完整 fstab（如 GKI 小 ramdisk），必须配合匹配的 vendor_boot 或完整 initrd。");
            return;
        }
        byte[] magic;
        try { magic = readSlice(vendorBoot, 0, 8); } catch (Exception e) { r.add(2, "读取 vendor_boot 失败"); return; }
        String m = new String(magic, StandardCharsets.US_ASCII);
        if (!BootImage.VENDOR_MAGIC.equals(m)) {
            r.add(1, "vendor_boot 槽位挂载的文件 magic 是「" + m + "」而非 VNDRBOOT；若为纯 ramdisk 文件可点「附加 ramdisk」槽位导入。");
            return;
        }
        try {
            BootImage.Info vi = BootImage.read(vendorBoot);
            r.add(0, "vendor_boot 头 v" + vi.headerVersion + "，表项 " + vi.vendorEntries.size() + " 个，ramdisk 区 " + ByteUtils.humanBytes(vi.ramdiskSize));
            String vcmd = vi.cmdline != null ? vi.cmdline : "";
            if (vcmd.contains("androidboot.hardware=")) {
                int idx = vcmd.indexOf("androidboot.hardware=");
                String val = vcmd.substring(idx, Math.min(vcmd.length(), idx + 48)).split(" ")[0];
                r.add(val.equals("androidboot.hardware=virtio") ? 0 : 1,
                        "vendor cmdline 含 " + val + "（App 只在未指定时补默认 hardware=virtio；若这里已是厂商 hardware 标识，virtio gralloc/图形驱动匹配可能受影响）");
            }

            List<byte[]> blobs = new ArrayList<>();
            List<BootImage.Entry> entries = vi.vendorEntries;
            for (BootImage.Entry e : entries) {
                if (e.type == 2 || e.type == 3 || e.size <= 0) continue; // skip recovery and DLKM
                blobs.add(readSlice(vendorBoot, vi.ramdiskOffset + e.offsetInSection, e.size));
            }
            if (blobs.isEmpty() && vi.ramdiskSize > 0) {
                blobs.add(readSlice(vendorBoot, vi.ramdiskOffset, vi.ramdiskSize));
            }

            int totalKo = 0;
            List<String> vendorKoSamples = new ArrayList<>();
            int vendorKoHits = 0;
            int virtioKoCount = 0;
            boolean checkedFstab = false;
            int physicalFstabHits = 0;

            for (byte[] blob : blobs) {
                byte[] dec;
                try {
                    dec = Lz4Legacy.decompressAuto(blob);
                } catch (Exception e) {
                    r.add(2, "vendor ramdisk 解压失败：" + e.getMessage());
                    continue;
                }
                Map<String, Cpio.Entry> map;
                try {
                    map = Cpio.parse(dec);
                } catch (Exception e) {
                    r.add(1, "vendor ramdisk 解压后不是标准 newc cpio 或解析异常：" + e.getMessage());
                    continue;
                }
                for (Cpio.Entry e : map.values()) {
                    String name = e.name;
                    if (name.endsWith(".ko")) {
                        totalKo++;
                        String low = name.toLowerCase(Locale.ROOT);
                        if (low.contains("virtio")) virtioKoCount++;
                        if (containsOemDriverKeyword(low)) {
                            vendorKoHits++;
                            if (vendorKoSamples.size() < 5) vendorKoSamples.add(name.substring(name.lastIndexOf('/') + 1));
                        }
                    } else if (!e.isDir() && name.contains("fstab") && e.data.length > 0 && e.data.length < 1024 * 1024) {
                        checkedFstab = true;
                        String txt = new String(e.data, StandardCharsets.UTF_8);
                        int c = countOccurrences(txt, "/dev/block/platform/")
                                + countOccurrences(txt, "/dev/block/mmcblk")
                                + countOccurrences(txt, "/dev/block/sd");
                        physicalFstabHits += c;
                    }
                }
            }

            if (checkedFstab) {
                if (physicalFstabHits > 0) {
                    r.add(1, "fstab 中有 " + physicalFstabHits + " 处物理存储设备路径（如 /dev/block/platform/...、mmcblk、sdX）。合并时 App 会自动把 by-name 路径改写为 /dev/block/by-name 并把 /data 指向 vdb；若底层缺 UFS 驱动仍会挂载失败。");
                } else {
                    r.add(0, "fstab 使用通用块设备或 by-name 路径（已适配 GPT by-name / virtio 磁盘）。");
                }
            }

            if (totalKo > 0) {
                if (vendorKoHits > 0 && (virtioKoCount == 0 || vendorKoHits > virtioKoCount * 2)) {
                    r.add(2, "vendor ramdisk 含 " + totalKo + " 个 .ko 内核模块，其中 " + vendorKoHits + " 个是厂商专有硬件驱动（示例：" + join(vendorKoSamples) + "）。QEMU virt 不提供对应物理设备，这些驱动加载会失败，若涉及 GPU/显示将导致黑屏。");
                } else if (virtioKoCount > 0) {
                    r.add(0, "vendor 模块以 virtio 虚拟设备模块为主（virtio 模块 " + virtioKoCount + " 个，共 " + totalKo + " 个）。");
                } else {
                    r.add(1, "vendor ramdisk 含 " + totalKo + " 个内核模块（未识别出明显 virtio 模块），请确认模块是否匹配虚拟硬件。");
                }
            }
        } catch (Exception e) {
            r.add(2, "vendor_boot 检查异常：" + e.getMessage());
        }
    }

    private static boolean containsOemDriverKeyword(String s) {
        String[] keys = {"kgsl", "adreno", "msm_drm", "sde_dsi", "dsi_phy", "mali", "exynos", "mediatek", "mtk_", "mt6", "mt8", "qcom", "qcom_", "sprd", "hisilicon", "kirin", "hi3660", "hi6250"};
        for (String k : keys) if (s.contains(k)) return true;
        return false;
    }

    private static int countOccurrences(String hay, String needle) {
        int n = 0, idx = 0;
        while ((idx = hay.indexOf(needle, idx)) >= 0) { n++; idx += needle.length(); }
        return n;
    }

    private static int compressionKind(byte[] h) {
        if (h.length < 4) return 0;
        long le = ByteUtils.le32(h, 0);
        if (le == Lz4Legacy.LEGACY_MAGIC) return 1;
        if (le == Lz4Legacy.FRAME_MAGIC) return 2;
        if ((h[0] & 0xff) == 0x1f && (h[1] & 0xff) == 0x8b) return 3;
        String m = new String(h, 0, 6, StandardCharsets.US_ASCII);
        if ("070701".equals(m) || "070702".equals(m)) return 4;
        return 0;
    }

    private static String formatName(int k) {
        switch (k) {
            case 1: return "LZ4 legacy";
            case 2: return "LZ4 frame";
            case 3: return "gzip";
            case 4: return "未压缩 cpio";
            default: return "未知";
        }
    }

    private static String join(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) { if (i > 0) sb.append(", "); sb.append(items.get(i)); }
        return sb.toString();
    }

    static byte[] readSlice(File f, long off, long size) throws IOException {
        if (off < 0 || size < 0 || off + size > f.length()) throw new IOException("区间越界");
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.seek(off);
            byte[] b = new byte[(int) size];
            int n = 0;
            while (n < b.length) { int k = raf.read(b, n, b.length - n); if (k < 0) break; n += k; }
            return b;
        }
    }
}

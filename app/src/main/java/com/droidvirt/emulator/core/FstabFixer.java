package com.droidvirt.emulator.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Normalizes OEM-specific fstab block device paths into QEMU virtio/GPT paths:
 *  - /dev/block/platform/.../by-name/<part>  ->  /dev/block/by-name/<part>
 *  - /data mount source (/dev/block/...)     ->  /dev/block/vdb (our dedicated second virtio disk)
 * Comments and non-device sources (overlay, tmpfs, logical dm-* with vendor prefix) are preserved.
 */
public final class FstabFixer {
    private FstabFixer() {}

    public static String rewriteText(String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder(text.length() + 32);
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            out.append(rewriteLine(lines[i]));
            if (i < lines.length - 1) out.append('\n');
        }
        String result = out.toString();
        try {
            java.util.Map<String, Object> m = new java.util.HashMap<>();
            m.put("text", result);
            Object r = PatchManager.apply("fstab", m);
            if (r instanceof String && !((String) r).isEmpty()) result = (String) r;
        } catch (Throwable ignored) {}
        return result;
    }

    public static String rewriteLine(String rawLine) {
        if (rawLine == null) return "";
        String trimmed = rawLine.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return rawLine;
        String[] toks = trimmed.split("\\s+");
        if (toks.length < 2 || !toks[0].startsWith("/dev/block/")) return rawLine;
        String dev = toks[0];
        String mnt = toks[1];
        String newDev = dev;

        // Physical SoC UFS/eMMC by-name path -> GPT by-name symlink (/dev/block/by-name created by ueventd on vda)
        int byNameIdx = dev.indexOf("/by-name/");
        if (dev.startsWith("/dev/block/platform/") && byNameIdx > 0) {
            String part = dev.substring(byNameIdx + 9);
            if (!part.isEmpty() && part.indexOf('/') < 0) {
                newDev = "/dev/block/by-name/" + part;
            }
        }

        // /data belongs on our second virtio disk (vdb). Only override physical/by-name paths, leave dm-* alone.
        if ("/data".equals(mnt) && !newDev.startsWith("/dev/block/dm-") && !newDev.equals("/dev/block/vdb")) {
            newDev = "/dev/block/vdb";
        }
        boolean cleanAvb = "/system".equals(mnt) || "/system_root".equals(mnt);
        StringBuilder sb = new StringBuilder();
        int lastNonEmpty = -1;
        String[] cleaned = new String[toks.length];
        for (int i = 0; i < toks.length; i++) {
            String tok = (i == 0) ? newDev : toks[i];
            if (cleanAvb && i >= 3 && tok.contains(",")) {
                String[] flags = tok.split(",");
                StringBuilder fl = new StringBuilder();
                for (String fg : flags) {
                    String flc = fg.trim();
                    if (flc.equals("avb") || flc.startsWith("avb=") || flc.startsWith("avb_") || flc.equals("verify") || flc.startsWith("verify=")) continue;
                    if (fl.length() > 0) fl.append(',');
                    fl.append(flc);
                }
                tok = fl.toString();
            } else if (cleanAvb && i >= 3 && (tok.equals("avb") || tok.equals("verify"))) {
                tok = "";
            }
            cleaned[i] = tok;
            if (!tok.isEmpty()) lastNonEmpty = i;
        }
        if (lastNonEmpty < 2) lastNonEmpty = Math.min(3, toks.length - 1);
        for (int i = 0; i <= lastNonEmpty; i++) {
            if (i > 0) sb.append(' ');
            sb.append(cleaned[i]);
        }
        return sb.toString();
    }

    public static int applyToCpio(Map<String, Cpio.Entry> entries) {
        if (entries == null || entries.isEmpty()) return 0;
        List<String> keys = new ArrayList<>(entries.keySet());
        int changed = 0;
        for (String key : keys) {
            if (!key.contains("fstab")) continue;
            Cpio.Entry e = entries.get(key);
            if (e == null || e.isDir() || e.data == null || e.data.length < 2 || e.data.length > 1024 * 1024) continue;
            boolean hasNul = false;
            for (int i = 0; i < Math.min(e.data.length, 512); i++) if (e.data[i] == 0) { hasNul = true; break; }
            if (hasNul) continue; // binary file that merely contains "fstab" in name
            String txt = new String(e.data, StandardCharsets.UTF_8);
            String fixed = rewriteText(txt);
            if (!fixed.equals(txt)) {
                Cpio.Entry ne = new Cpio.Entry(e.name, e.mode, fixed.getBytes(StandardCharsets.UTF_8));
                ne.uid = e.uid;
                ne.gid = e.gid;
                ne.nlink = e.nlink;
                ne.rdevMajor = e.rdevMajor;
                ne.rdevMinor = e.rdevMinor;
                entries.put(key, ne);
                changed++;
            }
        }
        return changed;
    }
}

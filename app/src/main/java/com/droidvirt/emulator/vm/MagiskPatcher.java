package com.droidvirt.emulator.vm;

import android.content.Context;
import android.system.Os;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs official Magisk 31.1 static ARM64 ELF components (packaged as lib*.so in nativeLibraryDir so Android 10+
 * exec restrictions are satisfied) via boot_patch.sh inside a private job directory. Root applies to the guest VM only.
 */
public final class MagiskPatcher {
    public interface LogCb { void onLog(String text); }

    private MagiskPatcher() {}

    public static File patch(Context context, File sourceBoot, File destPatched, File workDir,
                             LogCb logCb) throws Exception {
        if (sourceBoot == null || !sourceBoot.isFile()) throw new IOException("原版 boot/init_boot 镜像不存在");
        String nativeDir = context.getApplicationInfo().nativeLibraryDir;
        File jobDir = new File(workDir, "magisk_job_" + System.currentTimeMillis());
        File tmpDir = new File(jobDir, "tmp");
        File bbTmp = tmpDir;
        jobDir.mkdirs();
        bbTmp.mkdirs();

        StringBuilder allLog = new StringBuilder();
        try {
            // Symlink names match Magisk multicall argv[0] and ./magiskboot invocation paths
            symlink(new File(nativeDir, "libmagiskboot.so").getAbsolutePath(), new File(jobDir, "magiskboot"));
            symlink(new File(nativeDir, "libmagiskinit.so").getAbsolutePath(), new File(jobDir, "magiskinit"));
            symlink(new File(nativeDir, "libmagisk.so").getAbsolutePath(), new File(jobDir, "magisk"));
            symlink(new File(nativeDir, "libinit-ld.so").getAbsolutePath(), new File(jobDir, "init-ld"));
            File busySo = new File(nativeDir, "libbusybox.so");
            if (busySo.isFile()) symlink(busySo.getAbsolutePath(), new File(jobDir, "busybox"));

            extractAsset(context, "magisk/boot_patch.sh", new File(jobDir, "boot_patch.sh"));
            extractAsset(context, "magisk/util_functions.sh", new File(jobDir, "util_functions.sh"));

            File inputLink = new File(jobDir, "input_boot.img");
            symlink(sourceBoot.getAbsolutePath(), inputLink);

            List<String> cmd = new ArrayList<>();
            cmd.add("/system/bin/sh");
            cmd.add("boot_patch.sh");
            cmd.add(inputLink.getAbsolutePath());

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(jobDir);
            pb.redirectErrorStream(true);
            // Do NOT set LD_LIBRARY_PATH for /system/bin/sh; Magisk ELF binaries are static
            pb.environment().remove("LD_LIBRARY_PATH");
            pb.environment().put("BOOTMODE", "false");
            pb.environment().put("OUTFD", "1");
            pb.environment().put("TMPDIR", tmpDir.getAbsolutePath());
            pb.environment().put("KEEPVERITY", "false");
            pb.environment().put("KEEPFORCEENCRYPT", "false");
            pb.environment().put("PATCHVBMETAFLAG", "true");
            pb.environment().put("RECOVERYMODE", "false");
            pb.environment().put("LEGACYSAR", "false");
            pb.environment().put("SOURCEDMODE", "");
            pb.environment().put("PATH", "/system/bin:/system/xbin");
            pb.environment().put("HOME", jobDir.getAbsolutePath());

            emit(logCb, allLog, "开始 Magisk 在线修补: " + sourceBoot.getName());
            final Process p = pb.start();
            Thread reader = new Thread(new Runnable() {
                @Override public void run() {
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            synchronized (allLog) {
                                if (allLog.length() < 400000) allLog.append(line).append('\n');
                            }
                            emit(logCb, null, line);
                        }
                    } catch (Exception ignored) {}
                }
            });
            reader.setDaemon(true);
            reader.start();

            boolean finished = p.waitFor(300, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                throw new IOException("Magisk 修补超时（300 秒）\n" + tail(allLog.toString()));
            }
            reader.join(5000);
            int rc = p.exitValue();
            File newBoot = new File(jobDir, "new-boot.img");
            emit(logCb, allLog, "脚本退出码: " + rc);
            if (rc != 0 || !newBoot.isFile() || newBoot.length() < 4096) {
                throw new IOException("Magisk 修补失败 (rc=" + rc + ")\n" + tail(allLog.toString()));
            }
            byte[] magic = new byte[8];
            try (InputStream in = new FileInputStream(newBoot)) {
                int n = in.read(magic);
                if (n < 8 || !"ANDROID!".equals(new String(magic, StandardCharsets.US_ASCII))) {
                    throw new IOException("输出 new-boot.img 不是有效的 ANDROID! 镜像");
                }
            }
            VmStore.copyFile(newBoot, destPatched);
            emit(logCb, allLog, "修补成功 -> " + destPatched.getName() + " (" + destPatched.length() + " 字节)");
            try (FileOutputStream logFile = new FileOutputStream(new File(workDir, "magisk_last.log"))) {
                logFile.write(allLog.toString().getBytes(StandardCharsets.UTF_8));
            }
            return destPatched;
        } catch (Exception e) {
            try (FileOutputStream logFile = new FileOutputStream(new File(workDir, "magisk_last.log"))) {
                logFile.write(allLog.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {}
            throw e;
        } finally {
            VmStore.deleteRecursive(jobDir);
        }
    }

    private static void symlink(String target, File linkFile) throws Exception {
        try {
            Os.symlink(target, linkFile.getAbsolutePath());
        } catch (Exception e) {
            throw new IOException("创建符号链接失败: " + linkFile + " -> " + target + ": " + e.getMessage(), e);
        }
    }

    private static void extractAsset(Context ctx, String asset, File out) throws IOException {
        try (InputStream in = ctx.getAssets().open(asset); FileOutputStream fos = new FileOutputStream(out)) {
            byte[] b = new byte[32768];
            int n;
            while ((n = in.read(b)) != -1) fos.write(b, 0, n);
        }
        out.setReadable(true, false);
    }

    private static void emit(LogCb cb, StringBuilder sb, String line) {
        if (sb != null) sb.append(line).append('\n');
        if (cb != null) cb.onLog(line);
    }

    private static String tail(String s) {
        return s.length() > 1800 ? s.substring(s.length() - 1800) : s;
    }
}

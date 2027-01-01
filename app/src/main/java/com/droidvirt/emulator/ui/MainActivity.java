package com.droidvirt.emulator.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.droidvirt.emulator.R;
import com.droidvirt.emulator.core.ByteUtils;
import com.droidvirt.emulator.core.ImageDoctor;
import com.droidvirt.emulator.core.VbmetaTool;
import com.droidvirt.emulator.core.QemuArgs;
import com.droidvirt.emulator.vm.MagiskPatcher;
import com.droidvirt.emulator.vm.VmConfig;
import com.droidvirt.emulator.vm.VmEngine;
import com.droidvirt.emulator.vm.VmStore;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Main launcher: VM list, create/import (SAF file picker or network URL), partition manager and one-tap Root. */
public class MainActivity extends Activity {
    private static final int BG = Color.parseColor("#101318");
    private static final int CARD = Color.parseColor("#1c212b");
    private static final int ACCENT = Color.parseColor("#3b82f6");
    private static final int GREEN = Color.parseColor("#15803d");
    private static final int RED = Color.parseColor("#b91c1c");
    private static final int GRAY = Color.parseColor("#334155");
    private static final int TEXT = Color.parseColor("#e5e7eb");
    private static final int SUB = Color.parseColor("#94a3b8");

    private static final int REQ_PACKAGE = 1001;
    private static final int REQ_GSI_FILE = 1101;
    private static final int REQ_GSI_BASE = 1102;
    private static final int REQ_PATCH_FILE = 1103;
    private static final int REQ_SLOT = 1002;
    private static final int REQ_PATCHED_BOOT = 1003;

    private VmStore store;
    private LinearLayout listContainer;
    private TextView statusLine;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private String pendingSlot;
    private boolean pendingPatchInitBoot;
    private int pendingImportCpu = 4;
    private int pendingImportMem = 4096;
    private String pendingImportMode = QemuArgs.MODE_KERNEL;
    private long pendingImportUserdataMb = 16384;
    private String pendingGsiVmId;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new VmStore(this);
        com.droidvirt.emulator.core.PatchManager.init(this);
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 9);
        }
        buildRootView();
        refreshList();
    }

    @Override protected void onResume() {
        super.onResume();
        refreshList();
    }

    private void buildRootView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, 0);
        setContentView(root);

        TextView title = text("DroidVirt 安卓模拟器", 22, TEXT, true);
        root.addView(title);
        TextView sub = text("独立内核直启 · 免 Root 多开虚拟机 · boot/Virt 分区挂载 · 虚拟机内一键 Root", 12, SUB, false);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.setMargins(0, dp(2), 0, dp(10));
        sub.setLayoutParams(sp);
        root.addView(sub);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.addView(btn("+ 新建", GREEN, v -> showCreateVmDialog()), weightLp());
        row1.addView(btn("导入系统包", ACCENT, v -> pickPackageFile()), weightLp());
        row1.addView(btn("URL 下载导入", ACCENT, v -> showUrlImportDialog()), weightLp());
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.setMargins(0, 0, 0, dp(6));
        root.addView(row1, rlp);

        LinearLayout rowGsi = new LinearLayout(this);
        rowGsi.setOrientation(LinearLayout.HORIZONTAL);
        rowGsi.addView(btn("导入 GSI 镜像（安卓 10–17 · 官方 vdc 挂载模式）", GREEN, v -> showGsiImportDialog()), weightLp());
        root.addView(rowGsi);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.addView(btn("使用教程 / 镜像下载地址", GRAY, v -> showHelpDialog()), weightLp());
        row2.addView(btn("刷新列表", GRAY, v -> refreshList()), weightLp());
        row2.addView(btn("补丁管理", ACCENT, v -> showPatchManagerDialog()), weightLp());
        root.addView(row2, new LinearLayout.LayoutParams(-1, -2));

        statusLine = text("", 12, SUB, false);
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(-1, -2);
        stp.setMargins(0, dp(8), 0, dp(4));
        statusLine.setLayoutParams(stp);
        root.addView(statusLine);

        ScrollView sv = new ScrollView(this);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listContainer);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
    }

    private void refreshList() {
        List<VmConfig> vms = store.listVms();
        int runningCount = 0;
        for (VmConfig c : vms) if (VmEngine.isRunning(c.id)) runningCount++;
        statusLine.setText("共 " + vms.size() + " 台虚拟机 · 运行中 " + runningCount
                + " 台 · 所有 Root 仅作用于虚拟机内部（宿主手机无需也不获取 Root）");
        listContainer.removeAllViews();
        if (vms.isEmpty()) {
            TextView empty = text("还没有虚拟机。\n\n方式一：点右上角「导入系统包」选择 LineageOS virt 压缩包（.zip，含 vda.qcow2、boot.img、vendor_boot.img），或单独选择 .qcow2 / .img。\n\n方式二：点「新建」创建空白虚拟机，再点卡片里的「分区/boot」导入 boot.img 与 vendor_boot 分区。\n\n方式三：点「URL 下载导入」直接从网络地址拉取镜像；网络目录挂载工具（挂仔）挂载出的网盘/共享目录，可用系统文件选择器直接选中导入。", 14, SUB, false);
            empty.setPadding(dp(12), dp(20), dp(12), dp(20));
            listContainer.addView(empty);
            return;
        }
        for (final VmConfig c : vms) {
            listContainer.addView(buildVmCard(c));
        }
    }

    private View buildVmCard(final VmConfig c) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = roundRect(CARD, dp(16));
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, dp(10));
        card.setLayoutParams(lp);

        boolean running = VmEngine.isRunning(c.id);
        TextView name = text((running ? "● 运行中  " : "○ 已停止  ") + c.name, 17, running ? Color.parseColor("#4ade80") : TEXT, true);
        card.addView(name);

        String slotInfo = "boot:" + mark(!c.bootStock.isEmpty())
                + "  修补boot:" + mark(!c.bootPatched.isEmpty())
                + "  init_boot:" + mark(!c.initBootStock.isEmpty() || !c.initBootPatched.isEmpty())
                + "  vendor_boot:" + mark(!c.vendorBoot.isEmpty())
                + "  vbmeta:" + mark(!c.vbmeta.isEmpty())
                + "  主盘:" + (c.mainDisk.isEmpty() ? "无" : c.mainDisk);
        TextView info1 = text(String.format(Locale.US, "CPU %d 核 · 内存 %d MB · %s 启动 · Root: %s",
                c.cpuCores, c.memoryMb, c.bootMode + (c.rawInitrd ? " · 原样ramdisk" : "") + (c.keepHardwareCmdline || !c.hardwareValue.isEmpty() ? " · hw=" + (c.hardwareValue.isEmpty() ? "原始" : c.hardwareValue) : ""), c.rootEnabled ? ("开启 (" + targetLabel(c) + ")") : "关闭"), 13, TEXT, false);
        card.addView(info1);
        TextView info2 = text(slotInfo + "\nVNC 127.0.0.1:" + (5900 + c.vncDisplay) + "  ·  ADB 转发 127.0.0.1:" + c.adbPort, 11, SUB, false);
        LinearLayout.LayoutParams i2p = new LinearLayout.LayoutParams(-1, -2);
        i2p.setMargins(0, dp(4), 0, dp(8));
        info2.setLayoutParams(i2p);
        card.addView(info2);

        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        if (running) {
            r1.addView(btn("进入画面", GREEN, v -> openConsole(c)), weightLp());
            r1.addView(btn("关机", RED, v -> {
                VmEngine.stop(c.id, false);
                toast("已发送关机指令");
                ui.postDelayed(this::refreshList, 3000);
            }), weightLp());
            r1.addView(btn("强制结束", GRAY, v -> {
                VmEngine.stop(c.id, true);
                refreshList();
            }), weightLp());
        } else {
            r1.addView(btn("开机并进入画面", GREEN, v -> {
                toast("正在启动虚拟机，首次 TCG 模拟开机可能需要数分钟…");
                openConsole(c);
            }), weightLp());
            r1.addView(btn("仅后台启动", ACCENT, v -> {
                VmEngine.startAsync(this, c.id, (vmId, msg, ok) -> {
                    toast(msg);
                    if (!ok) showTextDialog("启动日志提示", msg);
                    ui.post(this::refreshList);
                });
            }), weightLp());
        }
        card.addView(r1);

        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.addView(btn("分区/boot", GRAY, v -> showPartitionManager(c)), weightLp());
        r2.addView(btn("一键 Root", c.rootEnabled ? GREEN : ACCENT, v -> showRootDialog(c)), weightLp());
        r2.addView(btn("设置", GRAY, v -> showSettingsDialog(c)), weightLp());
        r2.addView(btn("删除", RED, v -> confirmDelete(c)), weightLp());
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(-1, -2);
        r2lp.setMargins(0, dp(6), 0, 0);
        card.addView(r2, r2lp);
        return card;
    }

    private String targetLabel(VmConfig c) {
        if ("boot".equals(c.rootTarget)) return "boot";
        if ("init_boot".equals(c.rootTarget)) return "init_boot";
        return (c.initBootPatched != null && !c.initBootPatched.isEmpty()) ? "init_boot" : "boot";
    }

    private static String mark(boolean yes) { return yes ? "✓" : "—"; }

    // ---------- VM creation & import ----------

    private void showCreateVmDialog() {
        LinearLayout box = dialogBox();
        EditText name = input("虚拟机名称", "我的安卓 " + (store.listVms().size() + 1), false);
        EditText cpu = input("CPU 核数（1~8，建议 4）", "4", true);
        EditText mem = input("运行内存 MB（建议 3072~6144）", "4096", true);
        EditText ud = input("虚拟数据盘 userdata 大小 MB（建议 16384）", "16384", true);
        final String[] modes = {QemuArgs.MODE_KERNEL, QemuArgs.MODE_UEFI};
        RadioGroup rg = modeGroup(modes, "独立内核直启 KERNEL（推荐，兼容 boot + vendor_boot/Virt 分区）", "UEFI 引导（实验性，走 EFI/GRUB 分区）");
        box.addView(name); box.addView(cpu); box.addView(mem); box.addView(ud); box.addView(rg);
        new AlertDialog.Builder(this).setTitle("新建独立虚拟机").setView(scrollWrap(box))
                .setPositiveButton("创建", (d, w) -> {
                    try {
                        String m = rg.getCheckedRadioButtonId() == 2 ? QemuArgs.MODE_UEFI : QemuArgs.MODE_KERNEL;
                        VmConfig c = store.createVm(name.getText().toString(),
                                parseInt(cpu.getText().toString(), 4),
                                parseInt(mem.getText().toString(), 4096),
                                m,
                                parseInt(ud.getText().toString(), 16384));
                        store.save(c);
                        toast("已创建 " + c.name + "，请点击「分区/boot」导入镜像");
                        refreshList();
                    } catch (Exception e) { showError(e); }
                }).setNegativeButton("取消", null).show();
    }

    private void pickPackageFile() {
        pendingImportCpu = 4; pendingImportMem = 4096;
        pendingImportMode = QemuArgs.MODE_KERNEL; pendingImportUserdataMb = 16384;
        final String[] opts = {"开始选择文件（CPU 4核 / 4GB 内存 / 默认 16GB 数据盘 / KERNEL 模式）",
                "自定义导入参数（CPU/内存/模式/数据盘）后选择文件"};
        new AlertDialog.Builder(this).setTitle("导入系统包（zip / qcow2 / raw GPT 主盘 / boot.img）")
                .setItems(opts, (d, which) -> {
                    if (which == 1) {
                        showCustomImportParamDialog(() -> pickFileInternal(REQ_PACKAGE));
                    } else {
                        pickFileInternal(REQ_PACKAGE);
                    }
                }).show();
    }

    private void showCustomImportParamDialog(final Runnable after) {
        LinearLayout box = dialogBox();
        final EditText cpu = input("CPU 核数", "4", true);
        final EditText mem = input("内存 MB", "4096", true);
        final EditText ud = input("数据盘 userdata MB", "16384", true);
        final RadioGroup rg = modeGroup(new String[]{QemuArgs.MODE_KERNEL, QemuArgs.MODE_UEFI},
                "KERNEL 独立内核直启", "UEFI 引导");
        box.addView(cpu); box.addView(mem); box.addView(ud); box.addView(rg);
        new AlertDialog.Builder(this).setTitle("导入参数").setView(scrollWrap(box))
                .setPositiveButton("下一步", (d, w) -> {
                    pendingImportCpu = parseInt(cpu.getText().toString(), 4);
                    pendingImportMem = parseInt(mem.getText().toString(), 4096);
                    pendingImportUserdataMb = parseInt(ud.getText().toString(), 16384);
                    pendingImportMode = rg.getCheckedRadioButtonId() == 2 ? QemuArgs.MODE_UEFI : QemuArgs.MODE_KERNEL;
                    after.run();
                }).setNegativeButton("取消", null).show();
    }

    private void showUrlImportDialog() {
        LinearLayout box = dialogBox();
        final EditText url = input("镜像 URL（zip 或 boot_arm64only.img 或 .qcow2）",
                "https://github.com/jqssun/android-lineage-qemu/releases/latest/download/lineage_virtio_arm64only-ota.zip", false);
        url.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        EditText cpu = input("CPU 核数", "4", true);
        EditText mem = input("内存 MB", "4096", true);
        TextView presetHint = text("快捷填入：点击可复制官方 LineageOS QEMU arm64 镜像地址到输入框", 12, SUB, false);
        LinearLayout lp = new LinearLayout(this);
        lp.setOrientation(LinearLayout.HORIZONTAL);
        lp.addView(btn("填入整包 zip", GRAY, v -> url.setText("https://github.com/jqssun/android-lineage-qemu/releases/latest/download/lineage_virtio_arm64only-ota.zip")), weightLp());
        lp.addView(btn("填入单独 boot.img", GRAY, v -> url.setText("https://github.com/jqssun/android-lineage-qemu/releases/latest/download/boot_arm64only.img")), weightLp());
        box.addView(url); box.addView(cpu); box.addView(mem); box.addView(lp); box.addView(presetHint);
        new AlertDialog.Builder(this).setTitle("从网络 URL 下载并导入").setView(scrollWrap(box))
                .setPositiveButton("下载并导入", (d, w) -> {
                    String u = url.getText().toString().trim();
                    if (!u.startsWith("http://") && !u.startsWith("https://")) { toast("请输入 http(s) 链接"); return; }
                    int c = parseInt(cpu.getText().toString(), 4);
                    int m = parseInt(mem.getText().toString(), 4096);
                    startUrlDownload(u, c, m);
                }).setNegativeButton("取消", null).show();
    }

    private void startUrlDownload(String u, int cpu, int mem) {
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.setMessage("正在连接…");
        pd.show();
        new Thread(() -> {
            try {
                VmConfig c = store.importFromUrl(u, cpu, mem, QemuArgs.MODE_KERNEL, 16384,
                        (msg, done, total) -> ui.post(() -> {
                            pd.setMessage(msg + (total > 0 ? (" " + humanMb(done) + "/" + humanMb(total) + " MB") : (" " + humanMb(done) + " MB")));
                            if (total > 0) pd.setProgress((int) (done * 100 / total));
                        }));
                ui.post(() -> {
                    pd.dismiss();
                    toast("下载导入完成: " + c.name + "（boot=" + mark(!c.bootStock.isEmpty()) + "）");
                    refreshList();
                });
            } catch (Exception e) {
                ui.post(() -> { pd.dismiss(); showError(e); refreshList(); });
            }
        }, "url-import").start();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try { getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
        String name = displayNameOf(uri);
        if (requestCode == REQ_PATCH_FILE) {
            final ProgressDialog pd = new ProgressDialog(this);
            pd.setMessage("正在导入本地补丁…");
            pd.show();
            new Thread(() -> {
                try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                    com.droidvirt.emulator.core.PatchManager.installLocalPatch(this, in, name, null);
                    ui.post(() -> { pd.dismiss(); toast("本地补丁已导入并立即生效！"); refreshList(); });
                } catch (Exception e) {
                    ui.post(() -> { pd.dismiss(); showError(e); });
                }
            }, "patch-local").start();
            return;
        }
        if (requestCode == REQ_GSI_FILE) {
            final ProgressDialog pd = new ProgressDialog(this);
            pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
            pd.setMax(100);
            pd.setMessage("正在导入 GSI…");
            pd.setCancelable(false);
            pd.show();
            final int gc = pendingImportCpu, gm = pendingImportMem;
            new Thread(() -> {
                try {
                    final VmConfig c = store.importGsiAsThirdDisk(uri, name, gc, gm, 16384,
                            (msg, done, total) -> ui.post(() -> {
                                pd.setMessage(msg + (total > 0 ? (" " + (done * 100 / total) + "%") : ""));
                                if (total > 0) pd.setProgress((int) Math.min(100, done * 100 / total));
                            }));
                    ui.post(() -> {
                        pd.dismiss();
                        toast("GSI 已挂接为 vdc 第三盘");
                        refreshList();
                        showGsiBasePromptDialog(c.id);
                    });
                } catch (Exception e) {
                    ui.post(() -> { pd.dismiss(); showError(e); refreshList(); });
                }
            }, "gsi-import").start();
            return;
        }
        if (requestCode == REQ_GSI_BASE && pendingGsiVmId != null) {
            final String vid = pendingGsiVmId; pendingGsiVmId = null;
            importLocalBaseIntoGsiVm(vid, uri, name);
            return;
        }
        if (requestCode == REQ_PACKAGE) {
            final ProgressDialog pd = new ProgressDialog(this);
            pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
            pd.setMax(100);
            pd.setMessage("正在导入…");
            pd.setCancelable(false);
            pd.show();
            final int ic = pendingImportCpu, im = pendingImportMem;
            final String mode = pendingImportMode;
            final long ud = pendingImportUserdataMb;
            new Thread(() -> {
                try {
                    VmConfig c = store.importPackage(uri, name, ic, im, mode, ud,
                            (msg, done, total) -> ui.post(() -> {
                                pd.setMessage(msg + (total > 0 ? (" (" + humanMb(done) + "/" + humanMb(total) + " MB)") : (" (" + humanMb(done) + " MB)")));
                                if (total > 0) pd.setProgress((int) Math.min(100, done * 100 / total));
                            }));
                    ui.post(() -> {
                        pd.dismiss();
                        toast("导入成功: " + c.name + "\nboot:" + mark(!c.bootStock.isEmpty()) + " vendor_boot:" + mark(!c.vendorBoot.isEmpty()));
                        refreshList();
                        autoCheckCompatibility(c.id);
                    });
                } catch (Exception e) {
                    ui.post(() -> { pd.dismiss(); showError(e); refreshList(); });
                }
            }, "package-import").start();
        } else if (requestCode == REQ_SLOT) {
            final VmConfig c = findVmFreshOrNull();
            if (c == null || pendingSlot == null) return;
            final ProgressDialog pd = new ProgressDialog(this);
            pd.setMessage("正在导入到 " + pendingSlot + "…");
            pd.show();
            new Thread(() -> {
                try {
                    store.importSlot(c, pendingSlot, uri, name, (m, d, t) -> {});
                    ui.post(() -> {
                        pd.dismiss();
                        toast("已导入到「" + slotLabel(pendingSlot) + "」");
                        refreshList();
                        if (!pendingSlot.startsWith("extra") && !pendingSlot.equals("dtbo")) autoCheckCompatibility(c.id);
                        showPartitionManager(store.load(c.id));
                    });
                } catch (Exception e) {
                    ui.post(() -> { pd.dismiss(); showError(e); });
                }
            }, "slot-import").start();
        } else if (requestCode == REQ_PATCHED_BOOT) {
            final VmConfig c = findVmFreshOrNull();
            if (c == null) return;
            final boolean initBoot = pendingPatchInitBoot;
            final ProgressDialog pd = new ProgressDialog(this);
            pd.setMessage("正在导入已修补镜像并开启 Root…");
            pd.show();
            new Thread(() -> {
                try {
                    store.importSlot(c, initBoot ? "initBootPatched" : "bootPatched", uri, name, null);
                    VmConfig fresh = store.load(c.id);
                    fresh.rootEnabled = true;
                    fresh.rootTarget = initBoot ? "init_boot" : "boot";
                    store.save(fresh);
                    ui.post(() -> {
                        pd.dismiss();
                        toast("已导入并开启 Root（仅虚拟机内部生效），下次开机加载修补版");
                        refreshList();
                    });
                } catch (Exception e) {
                    ui.post(() -> { pd.dismiss(); showError(e); });
                }
            }, "patched-import").start();
        }
    }

    private String targetRelFor(VmConfig c, String slot) {
        switch (slot) {
            case "bootStock": return c.bootStock;
            case "bootPatched": return c.bootPatched;
            case "vendorBoot": return c.vendorBoot;
            default: return "";
        }
    }

    private String lastTargetVmId;

    private VmConfig findVmFreshOrNull() {
        if (lastTargetVmId != null) return store.load(lastTargetVmId);
        List<VmConfig> l = store.listVms();
        return l.isEmpty() ? null : l.get(0);
    }

    // ---------- Partition & image manager ----------

    private void showPartitionManager(final VmConfig orig) {
        final VmConfig c = store.load(orig.id);
        if (c == null) return;
        lastTargetVmId = c.id;
        LinearLayout box = dialogBox();
        TextView hint = text("提示：KERNEL 直启模式下 boot/vendor_boot/附加 ramdisk 直接从文件合并启动，无需刷入 GPT 分区；点「刷入 GPT」可把镜像写入主盘对应分区（主盘为 raw 时）。Root 镜像导入后请到「一键 Root」开启。", 12, SUB, false);
        box.addView(hint);
        box.addView(btn("镜像兼容性体检（驱动 / fstab / 内核检测）", ACCENT, v -> runDoctor(c)));
        box.addView(btn("刷入 vbmeta（自动清除 AVB 校验 flags）", GRAY, v -> flashVbmetaDisabled(c)));
        box.addView(btn("格式化 userdata 盘 (vdb) 为 ext4（清空数据，慎用）", GRAY, v -> formatUserdataExt4(c)));

        box.addView(btn("刷入主盘 vda 附加分区：boot", GRAY, v -> flashSlotDialog(c, "boot", c.bootStock)));
        box.addView(btn("刷入主盘 vda 附加分区：vendor_boot", GRAY, v -> flashSlotDialog(c, "vendor_boot", c.vendorBoot)));
        box.addView(btn("刷入主盘 vda 附加分区：vbmeta（开启 Root 时自动禁用 AVB 校验标志）", GRAY, v -> flashSlotDialog(c, "vbmeta", c.vbmeta)));
        box.addView(btn("刷入主盘 vda 附加分区：dtbo", GRAY, v -> flashSlotDialog(c, "dtbo", c.dtbo)));
        if (!c.mainDisk.isEmpty() && c.mainDisk.endsWith(".qcow2")) {
            box.addView(btn("主盘 qcow2 转 raw（便于 GPT 分区刷入，可能需要较大磁盘）", ACCENT, v -> {
                toast("开始转换主盘 qcow2 → raw…");
                new Thread(() -> {
                    try {
                        store.convertMainDiskQcow2ToRaw(store.load(c.id), null);
                        ui.post(() -> { toast("转换完成"); refreshList(); });
                    } catch (Exception e) { ui.post(() -> showError(e)); }
                }, "qcow2-conv").start();
            }));
        }

        addSlotRow(box, c, "bootStock", "boot（原版内核+ramdisk）", c.bootStock);
        addSlotRow(box, c, "bootPatched", "boot_patched（Magisk 修补版）", c.bootPatched);
        addSlotRow(box, c, "initBootStock", "init_boot（原版）", c.initBootStock);
        addSlotRow(box, c, "initBootPatched", "init_boot_patched（修补版）", c.initBootPatched);
        addSlotRow(box, c, "vendorBoot", "vendor_boot（Virt 附加分区）", c.vendorBoot);
        addSlotRow(box, c, "vbmeta", "vbmeta 分区镜像", c.vbmeta);
        addSlotRow(box, c, "dtbo", "dtbo 分区镜像", c.dtbo);
        addSlotRow(box, c, "extraRamdisk", "附加 ramdisk（额外合并进启动 initrd）", c.extraRamdisk);
        addSlotRow(box, c, "kernelImage", "独立内核 Image 文件（覆盖从 boot 提取的内核）", c.kernelImage);
        addSlotRow(box, c, "mainDisk", "主系统盘 vda（.qcow2 或含 GPT 的 .raw/.img）", c.mainDisk);
        addSlotRow(box, c, "userdataDisk", "用户数据盘 vdb（userdata 裸盘，无 GPT）", c.userdataDisk);
        addSlotRow(box, c, "extraDisk", "挂载附加磁盘 → vdc/vdd…（可当附加分区镜像挂载）", String.join(", ", c.extraDisks));

        AlertDialog dlg = new AlertDialog.Builder(this).setTitle("分区 / boot / Virt 附加分区管理 — " + c.name)
                .setView(scrollWrap(box))
                .setPositiveButton("完成", (d, w) -> refreshList())
                .setNeutralButton("查看 GPT 分区表", (d, w) -> showGptInfo(c))
                .create();
        dlg.setOnDismissListener(d -> { pendingSlot = null; refreshList(); });
        dlg.show();
    }

    private void addSlotRow(LinearLayout box, VmConfig c, String slot, String label, String currentRel) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable b = roundRect(Color.parseColor("#232a36"), dp(10));
        row.setBackground(b);
        row.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(6), 0, 0);
        row.setLayoutParams(lp);
        row.addView(text(label, 14, TEXT, true));
        row.addView(text(currentRel == null || currentRel.isEmpty() ? "未挂载" : ("已挂载: " + currentRel + " (" + fileLenStr(c, currentRel) + ")"), 12, currentRel != null && !currentRel.isEmpty() ? Color.parseColor("#4ade80") : SUB, false));
        LinearLayout btns = new LinearLayout(this);
        btns.addView(btn("导入文件", ACCENT, v -> {
            lastTargetVmId = c.id;
            pendingSlot = slot;
            pickFileInternal(REQ_SLOT);
        }), weightLp());
        if (currentRel != null && !currentRel.isEmpty() && !slot.equals("mainDisk") && !slot.equals("userdataDisk")) {
            btns.addView(btn("清除", GRAY, v -> {
                try {
                    clearSlot(c, slot);
                    store.save(c);
                    toast("已清除挂载记录（文件保留在目录内）");
                    refreshList();
                } catch (Exception e) { showError(e); }
            }), weightLp());
        }
        row.addView(btns);
        box.addView(row);
    }

    private String fileLenStr(VmConfig c, String rel) {
        File f = store.fileOf(c, rel);
        return f != null && f.isFile() ? ByteUtils.humanBytes(f.length()) : "文件缺失";
    }

    private static void clearSlot(VmConfig c, String slot) {
        switch (slot) {
            case "bootStock": c.bootStock = ""; break;
            case "bootPatched": c.bootPatched = ""; break;
            case "initBootStock": c.initBootStock = ""; break;
            case "initBootPatched": c.initBootPatched = ""; break;
            case "vendorBoot": c.vendorBoot = ""; break;
            case "vbmeta": c.vbmeta = ""; break;
            case "dtbo": c.dtbo = ""; break;
            case "extraRamdisk": c.extraRamdisk = ""; break;
            case "kernelImage": c.kernelImage = ""; break;
            case "extraDisk": c.extraDisks.clear(); break;
        }
    }

    private void flashSlotDialog(VmConfig c, String gptPart, String rel) {
        if (rel == null || rel.isEmpty()) { toast("请先挂载该分区镜像文件"); return; }
        final File img = store.fileOf(c, rel);
        if (img == null || !img.isFile()) { toast("镜像文件不存在"); return; }
        new AlertDialog.Builder(this).setTitle("刷入 GPT 分区 " + gptPart)
                .setMessage("将把 " + img.getName() + " (" + ByteUtils.humanBytes(img.length()) + ") 写入主盘 vda 的 " + gptPart + " 分区末尾补零。此操作直接修改主盘镜像文件，是否继续？")
                .setPositiveButton("写入", (d, w) -> new Thread(() -> {
                    try {
                        long written = store.flashToGptPartition(store.load(c.id), gptPart, img);
                        ui.post(() -> toast("写入完成: " + written + " 字节"));
                    } catch (Exception e) { ui.post(() -> showError(e)); }
                }, "flash-gpt").start())
                .setNegativeButton("取消", null).show();
    }

    private void showGptInfo(VmConfig c) {
        final File disk = store.fileOf(c, c.mainDisk);
        if (disk == null || !disk.isFile()) { toast("暂无主盘 vda"); return; }
        new Thread(() -> {
            try {
                File raw = disk;
                if (disk.getName().endsWith(".qcow2")) {
                    raw = new File(getCacheDir(), "gpt_inspect.raw");
                    store.convertQcow2ToRaw(disk, raw);
                }
                StringBuilder sb = new StringBuilder("主盘: " + raw.getName() + "\n\n");
                for (com.droidvirt.emulator.core.GptDisk.Partition p : com.droidvirt.emulator.core.GptDisk.read(raw)) {
                    sb.append(p.name).append("  起始LBA ").append(p.firstLba)
                            .append("  大小 ").append(ByteUtils.humanBytes(p.sizeBytes())).append("\n");
                }
                final String out = sb.toString();
                ui.post(() -> showTextDialog("GPT 分区表", out));
            } catch (Exception e) { ui.post(() -> showError(e)); }
        }).start();
    }

    private void runDoctor(final VmConfig c) {
        toast("正在解压并检查 boot / vendor_boot 驱动特征…");
        new Thread(() -> {
            ImageDoctor.Report rep = ImageDoctor.inspect(
                    pickInspectBoot(c), store.fileOf(c, c.vendorBoot), c.rawInitrd || c.keepHardwareCmdline);
            StringBuilder sb = new StringBuilder();
            for (String l : rep.lines) sb.append(l).append('\n');
            // UEFI mode boots from disk EFI/GRUB and does not require an Android boot.img
        if (QemuArgs.MODE_UEFI.equals(c.bootMode)) return;
        if (rep.riskLevel >= 1) {
                sb.append("\n黑屏排查建议：\n")
                  .append("1. 进入画面后点顶部「日志」查看 serial.log 是否有 Kernel panic / Oops / SurfaceFlinger 崩溃。\n")
                  .append("2. 若提示 gralloc 或 virtio-gpu 相关错误，可在「设置」里把显示后端切换为 ramfb 或调整附加启动参数。\n")
                  .append("3. 专有 GPU（Adreno/Mali）驱动绑死物理 GPU 硬件，QEMU virt 无法模拟，此类镜像请换 GSI + QEMU boot/vendor_boot。");
            }
            final List<String> hwList = new ArrayList<>(rep.hardwareCandidates);
            ui.post(() -> {
                AlertDialog dlg = new AlertDialog.Builder(this).setTitle("镜像驱动兼容性体检")
                        .setMessage(sb.toString())
                        .setPositiveButton("关闭", null)
                        .setNeutralButton("匹配启动参数", (d, w) -> showBootMatchDialog(store.load(c.id), hwList))
                        .show();
            });
        }, "image-doctor").start();
    }

    private void showBootMatchDialog(final VmConfig c, List<String> hwList) {
        if (c == null) return;
        final List<String> opts = new ArrayList<>();
        final String[] vals = new String[hwList.size() + 2];
        int idx = 0;
        opts.add("完全保留原 cmdline（不注入硬件/console 参数，注意：可能不输出 ttyAMA0 串口日志）");
        vals[idx++] = "";
        for (String hw : hwList) {
            opts.add("保留原 cmdline 并指定 androidboot.hardware=" + hw);
            vals[idx++] = hw;
        }
        opts.add("默认干净参数（注入 console=ttyAMA0 / hardware=virtio，推荐）");
        vals[idx++] = null; // sentinel for keepHardware=false, hwValue=""

        new AlertDialog.Builder(this).setTitle("选择匹配启动方式（重启后生效）")
                .setItems(opts.toArray(new String[0]), (d, which) -> {
                    try {
                        VmConfig f = store.load(c.id);
                        if (f == null) return;
                        if (which == 0) {
                            f.keepHardwareCmdline = true;
                            f.hardwareValue = "";
                        } else if (vals[which] != null) {
                            f.keepHardwareCmdline = true;
                            f.hardwareValue = vals[which];
                        } else {
                            f.keepHardwareCmdline = false;
                            f.hardwareValue = "";
                        }
                        store.save(f);
                        toast("已应用（未改动原样 ramdisk 开关）：hardware=" + (f.hardwareValue.isEmpty() ? "原始/默认" : f.hardwareValue) + "。请点「关机/强制结束」后重新开机。");
                        refreshList();
                    } catch (Exception e) { showError(e); }
                }).setNegativeButton("取消", null).show();
    }

    private File pickInspectBoot(VmConfig c) {
        File bp = store.fileOf(c, c.bootStock);
        if (bp != null && bp.isFile()) return bp;
        File ib = store.fileOf(c, c.initBootStock);
        if (ib != null && ib.isFile()) return ib;
        File p = store.fileOf(c, c.bootPatched);
        return p != null && p.isFile() ? p : null;
    }

    private void downloadVirtBootIntoVm(final String vmId) {
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setMessage("正在下载 QEMU virt 专用 boot…");
        pd.setCancelable(false);
        pd.show();
        new Thread(() -> {
            try {
                final String url = "https://github.com/jqssun/android-lineage-qemu/releases/latest/download/boot_arm64only.img";
                VmConfig fresh = store.load(vmId);
                store.downloadAndAttachVirtBoot(fresh, url, (msg, done, total) -> ui.post(() -> {
                    pd.setMessage(msg + (total > 0 ? (" " + (done * 100 / total) + "%") : ""));
                    if (total > 0) pd.setProgress((int) Math.min(100, done * 100 / total));
                }));
                ui.post(() -> {
                    pd.dismiss();
                    toast("已挂载 virt boot 内核！可直接点「开机并进入画面」测试");
                    refreshList();
                });
            } catch (Exception e) {
                ui.post(() -> { pd.dismiss(); showError(e); refreshList(); });
            }
        }, "dl-virt-boot").start();
    }

    private void showPatchManagerDialog() {
        final java.util.List<String[]> inst = com.droidvirt.emulator.core.PatchManager.listInstalled();
        StringBuilder sb = new StringBuilder();
        sb.append("补丁作用：无需重装 APK，直接从仓库拉取或本地导入修复补丁并立即生效（作用于启动参数、QEMU 参数、fstab 改写逻辑）。\n\n");
        sb.append("当前已安装补丁数：").append(inst.size()).append('\n');
        for (String[] it : inst) sb.append("• ").append(it[1]).append('\n');
        final EditText urlIn = input("补丁仓库 manifest.json 地址", com.droidvirt.emulator.core.PatchManager.getManifestUrl(this), false);
        LinearLayout box = dialogBox();
        box.addView(text(sb.toString(), 13, SUB, false));
        box.addView(urlIn);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("在线补丁管理")
                .setView(scrollWrap(box))
                .setPositiveButton("检查/更新补丁", null)
                .setNeutralButton("本地导入补丁", (d, w) -> {
                    String u = urlIn.getText().toString().trim();
                    if (!u.isEmpty()) com.droidvirt.emulator.core.PatchManager.setManifestUrl(this, u);
                    pickFileInternal(REQ_PATCH_FILE);
                })
                .setNegativeButton("关闭", null)
                .create();
        dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String u = urlIn.getText().toString().trim();
            com.droidvirt.emulator.core.PatchManager.setManifestUrl(this, u);
            dlg.dismiss();
            checkRemotePatches(u);
        }));
        dlg.show();
    }

    private void checkRemotePatches(final String manifestUrl) {
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setMessage("正在拉取补丁清单…");
        pd.setCancelable(true);
        pd.show();
        new Thread(() -> {
            try {
                final java.util.List<com.droidvirt.emulator.core.PatchManager.PatchInfo> list =
                        com.droidvirt.emulator.core.PatchManager.fetchRemoteManifest(manifestUrl);
                final String baseUrl = manifestUrl.substring(0, manifestUrl.lastIndexOf('/') + 1);
                ui.post(() -> {
                    pd.dismiss();
                    if (list.isEmpty()) { toast("仓库 manifest.json 中暂时没有补丁"); return; }
                    final String[] labels = new String[list.size()];
                    for (int i = 0; i < list.size(); i++) {
                        com.droidvirt.emulator.core.PatchManager.PatchInfo pi = list.get(i);
                        labels[i] = pi.name + " (v" + pi.version + ")" + (com.droidvirt.emulator.core.PatchManager.isInstalled(pi.id, pi.version) ? " [已最新]" : " [未安装/可更新]");
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("仓库补丁列表（点选安装，或选第1项全部安装）")
                            .setItems(labels, (d, which) -> {
                                if (which == 0) installBatchRemotePatches(list, baseUrl);
                                else installSingleRemotePatch(list.get(which), baseUrl);
                            })
                            .setNeutralButton("管理已装补丁", (d, w) -> showInstalledPatchList())
                            .setNegativeButton("关闭", null)
                            .show();
                });
            } catch (Exception e) {
                ui.post(() -> { pd.dismiss(); showError(e); });
            }
        }, "patch-fetch").start();
    }

    private void installBatchRemotePatches(final java.util.List<com.droidvirt.emulator.core.PatchManager.PatchInfo> list, final String baseUrl) {
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(list.size());
        pd.show();
        new Thread(() -> {
            final StringBuilder report = new StringBuilder();
            int ok = 0;
            for (com.droidvirt.emulator.core.PatchManager.PatchInfo pi : list) {
                try {
                    com.droidvirt.emulator.core.PatchManager.installRemotePatch(pi, (m, d, t) -> ui.post(() -> pd.setMessage(m)));
                    ok++; report.append("✔ ").append(pi.name).append('\n');
                } catch (Exception e) {
                    report.append("✘ ").append(pi.name).append(": ").append(e.getMessage()).append('\n');
                }
                final int cur = ok;
                ui.post(() -> pd.setProgress(cur));
            }
            final int fOk = ok;
            ui.post(() -> {
                pd.dismiss();
                toast("已安装/更新 " + fOk + "/" + list.size() + " 个补丁");
                refreshList();
            });
        }, "patch-batch").start();
    }

    private void installSingleRemotePatch(final com.droidvirt.emulator.core.PatchManager.PatchInfo pi, final String baseUrl) {
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setMessage("正在下载安装补丁…");
        pd.show();
        new Thread(() -> {
            try {
                com.droidvirt.emulator.core.PatchManager.installRemotePatch(pi, (m, d, t) -> ui.post(() -> pd.setMessage(m)));
                ui.post(() -> { pd.dismiss(); toast("补丁已应用：" + pi.name + "（立即生效，无需重装）"); });
            } catch (Exception e) {
                ui.post(() -> { pd.dismiss(); showError(e); });
            }
        }, "patch-one").start();
    }

    private void showInstalledPatchList() {
        final java.util.List<String[]> inst = com.droidvirt.emulator.core.PatchManager.listInstalled();
        if (inst.isEmpty()) { toast("当前未安装任何补丁"); return; }
        String[] labels = new String[inst.size()];
        for (int i = 0; i < inst.size(); i++) labels[i] = inst.get(i)[1];
        new AlertDialog.Builder(this).setTitle("已装补丁（点击卸载）")
                .setItems(labels, (d, which) -> {
                    com.droidvirt.emulator.core.PatchManager.uninstall(inst.get(which)[0]);
                    toast("已卸载补丁：" + inst.get(which)[0]);
                    refreshList();
                }).setNegativeButton("关闭", null).show();
    }

    private void showGsiImportDialog() {
        LinearLayout box = dialogBox();
        box.addView(text("官方 vdc 第三盘挂载机制（Lineage QEMU 官方方式）：\n"
                + "• GSI 的裸 system.img 保持原样挂为第三块 VirtIO 盘（vdc），不重排它的分区表；\n"
                + "• 完整 QEMU 底座（含 UEFI/GRUB/内核/驱动模块的 vda.qcow2）挂在 vda 启动，由底座菜单直接引导 GSI；\n"
                + "• 版本铁律：GSI 安卓版本必须 ≥ 底座安卓版本（如安卓 15 底座适合 GSI 15/16，跑安卓 10 GSI 必须换安卓 10 代底座）；\n"
                + "• 架构一致：ARM64 底座请配 arm64 GSI。\n\n"
                + "第一步：先选你的 GSI 镜像（单个 system.img 或含 system.img 的 zip）。", 13, TEXT, false));
        final EditText cpu = input("CPU 核数", "4", true);
        final EditText mem = input("内存 MB", "4096", true);
        box.addView(cpu); box.addView(mem);
        new AlertDialog.Builder(this).setTitle("导入 GSI（官方 vdc 模式）").setView(scrollWrap(box))
                .setPositiveButton("选择 GSI 文件", (d, w) -> {
                    pendingImportCpu = parseInt(cpu.getText().toString(), 4);
                    pendingImportMem = parseInt(mem.getText().toString(), 4096);
                    pickFileInternal(REQ_GSI_FILE);
                })
                .setNegativeButton("取消", null).show();
    }

    private void showGsiBasePromptDialog(final String vmId) {
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("第二步：给这台 GSI 挂载 QEMU 底座 (vda)")
                .setMessage("GSI 已作为第三块盘 vdc 就绪。现在需要一块完整的 QEMU virt 底座硬盘 vda（自带 UEFI 引导、内核和驱动模块）。\n\n"
                        + "注意：请根据你的 GSI 安卓版本选底座——当前 Lineage 24.0 底座（安卓 17）适合跑安卓 17 GSI；如果你的 GSI 是安卓 10～14，请选对应代际的底座或已有底座文件，不要用新底座强行跑老 GSI。")
                .setPositiveButton("下载官方最新底座(约1GB)", (d, w) -> {
                    AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("确认下载底座（约 1.07 GB）")
                            .setMessage("建议在 Wi-Fi 下下载 LineageOS virtio_arm64only 底座（Lineage 24.0 代）。也可以先填其他版本链接：")
                            .setView(input("UTM zip 下载链接", "https://github.com/jqssun/android-lineage-qemu/releases/download/v2026.12.17/UTM-VM-lineage-24.0-20261217-jqssun-virtio_arm64only.zip", false));
                    // use a proper container so input is visible
                    LinearLayout cb2 = dialogBox();
                    final EditText u = input("UTM zip 下载链接", "https://github.com/jqssun/android-lineage-qemu/releases/download/v2026.12.17/UTM-VM-lineage-24.0-20261217-jqssun-virtio_arm64only.zip", false);
                    cb2.addView(text("官方最新 Lineage 24.0 底座（约 1.07GB，适合安卓 17 GSI）：", 12, SUB, false));
                    cb2.addView(u);
                    new AlertDialog.Builder(this).setTitle("下载底座链接确认").setView(cb2)
                            .setPositiveButton("开始下载", (dd, ww) -> downloadBaseIntoGsiVm(vmId, u.getText().toString().trim()))
                            .setNegativeButton("取消", null).show();
                })
                .setNeutralButton("本机选底座 zip/qcow2", (d, w) -> {
                    pendingGsiVmId = vmId;
                    pickFileInternal(REQ_GSI_BASE);
                })
                .setNegativeButton("稍后导入", (d, w) -> { refreshList(); toast("稍后可点这台机器的「分区/boot」给主盘 vda 导入 vda.qcow2"); })
                .create();
        dlg.show();
    }

    private void downloadBaseIntoGsiVm(final String vmId, final String urlStr) {
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setMessage("正在下载并抽取 vda.qcow2 底座…");
        pd.setCancelable(false);
        pd.show();
        new Thread(() -> {
            try {
                VmConfig c = store.load(vmId);
                store.downloadBaseIntoVm(c, urlStr, (msg, done, total) -> ui.post(() -> {
                    pd.setMessage(msg + (total > 0 ? (" (" + humanMb(done) + "/" + humanMb(total) + " MB)") : (" " + humanMb(done) + " MB")));
                    if (total > 0) pd.setProgress((int) Math.min(100, done * 100 / total));
                }));
                ui.post(() -> {
                    pd.dismiss();
                    refreshList();
                    showGsiBootGuideDialog(vmId);
                });
            } catch (Exception e) {
                ui.post(() -> { pd.dismiss(); showError(e); refreshList(); });
            }
        }, "gsi-base-dl").start();
    }

    private void importLocalBaseIntoGsiVm(final String vmId, final Uri uri, final String name) {
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setMessage("正在导入底座…");
        pd.setCancelable(false);
        pd.show();
        new Thread(() -> {
            try {
                VmConfig c = store.load(vmId);
                store.importBaseIntoVmFromUri(c, uri, name, (msg, done, total) -> ui.post(() -> {
                    pd.setMessage(msg + (total > 0 ? (" " + (done * 100 / total) + "%") : ""));
                    if (total > 0) pd.setProgress((int) Math.min(100, done * 100 / total));
                }));
                ui.post(() -> {
                    pd.dismiss();
                    refreshList();
                    showGsiBootGuideDialog(vmId);
                });
            } catch (Exception e) {
                ui.post(() -> { pd.dismiss(); showError(e); refreshList(); });
            }
        }, "gsi-base-import").start();
    }

    private void showGsiBootGuideDialog(String vmId) {
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("GSI 底座已就绪，按以下步骤引导")
                .setMessage("1. 点这台机器的「开机并进入画面」（已自动设为 UEFI 模式）。\n\n"
                        + "2. 在出现的 GRUB 引导菜单中，先进入 Recovery 做一次 Factory Reset（尤其更换过 GSI 时），再回主菜单。\n\n"
                        + "3. 在主菜单选 Advanced options → Boot GSI from /dev/block/vdc with LineageOS ...，即可从 vdc 加载你的 GSI。\n\n"
                        + "4. 若 GSI 启动黑屏或报 SELinux 错误：在 GRUB 菜单 Settings → SELinux → Permissive 切换为宽容模式，再启动 GSI。\n\n"
                        + "若菜单里找不到 vdc 选项，也可先用底座正常启动一次确认底座本身能进桌面。")
                .setPositiveButton("知道了", null)
                .create();
        dlg.show();
    }

    private void autoCheckCompatibility(final String vmId) {
        final VmConfig c = store.load(vmId);
        if (c == null || QemuArgs.MODE_UEFI.equals(c.bootMode)) return;
        new Thread(() -> {
            ImageDoctor.Report rep = ImageDoctor.inspect(pickInspectBoot(c), store.fileOf(c, c.vendorBoot), c.rawInitrd || c.keepHardwareCmdline);
            if (rep.riskLevel >= 1) {
                StringBuilder sb = new StringBuilder(rep.verdict).append("\n\n关键提示：\n");
                for (String l : rep.lines) if (l.startsWith("[注意]") || l.startsWith("[高风险]")) sb.append(l).append('\n');
                ui.post(() -> new AlertDialog.Builder(this)
                        .setTitle("检测到驱动/存储兼容性风险")
                        .setMessage(sb.toString())
                        .setPositiveButton("知道了", null)
                        .setNeutralButton("查看完整体检", (d, w) -> runDoctor(c))
                        .show());
            }
        }, "auto-doctor").start();
    }

    private void formatUserdataExt4(final VmConfig c) {
        new AlertDialog.Builder(this).setTitle("格式化 userdata (vdb) 为 ext4")
                .setMessage("会把该虚拟机的 vdb.raw 格式化为 ext4 文件系统（清空里面原有数据），解决老 ROM 无法挂载全零空白 vdb 的问题。继续？")
                .setPositiveButton("格式化", (d, w) -> new Thread(() -> {
                    try {
                        final File vdb = store.ensureUserdataFile(store.load(c.id));
                        File cfg = new File(getFilesDir(), "mke2fs.conf");
                        if (!cfg.isFile() || cfg.length() == 0) {
                            try (java.io.InputStream in = getAssets().open("mke2fs/mke2fs.conf"); java.io.OutputStream out = new java.io.FileOutputStream(cfg)) {
                                byte[] b = new byte[4096]; int n;
                                while ((n = in.read(b)) != -1) out.write(b, 0, n);
                            }
                        }
                        StringBuilder log = new StringBuilder();
                        java.util.Map<String, String> env = new java.util.HashMap<>();
                        env.put("MKE2FS_CONFIG", cfg.getAbsolutePath());
                        int rc = store.runNativeBinary("libmke2fs.so", java.util.Arrays.asList("-t", "ext4", "-F", "-b", "4096", vdb.getAbsolutePath()), store.vmDir(c.id), log, 300, env);
                        ui.post(() -> {
                            if (rc == 0) toast("vdb 已成功格式化为 ext4，可重新开机测试");
                            else showTextDialog("vdb 格式化失败 (rc=" + rc + ")", log.toString());
                        });
                    } catch (Exception e) { ui.post(() -> showError(e)); }
                }, "format-vdb").start()).setNegativeButton("取消", null).show();
    }

    private void flashVbmetaDisabled(final VmConfig c) {
        final File src = store.fileOf(c, c.vbmeta);
        if (src == null || !src.isFile()) { toast("请先在下方 vbmeta 槽位导入 vbmeta 镜像"); return; }
        new AlertDialog.Builder(this).setTitle("刷入禁用校验的 vbmeta")
                .setMessage("会把 vbmeta flags 置为禁用验证（|= 3，清除 hashtree/verification）后写入主盘 vda 的 vbmeta 分区（需要主盘为 raw 且含 vbmeta 分区）。继续？")
                .setPositiveButton("刷入", (d, w) -> new Thread(() -> {
                    try {
                        File tmp = new File(store.vmDir(c.id), "vbmeta_disabled.img");
                        VbmetaTool.disableFlags(src, tmp);
                        long n = store.flashToGptPartition(store.load(c.id), "vbmeta", tmp);
                        ui.post(() -> toast("禁用校验的 vbmeta 刷入完成: " + n + " 字节"));
                    } catch (Exception e) { ui.post(() -> showError(e)); }
                }, "flash-vbmeta").start())
                .setNegativeButton("取消", null).show();
    }

    // ---------- One-tap Root ----------

    private void showRootDialog(final VmConfig orig) {
        final VmConfig c = store.load(orig.id);
        if (c == null) return;
        lastTargetVmId = c.id;
        LinearLayout box = dialogBox();
        final TextView status = text(rootStatusText(c), 13, TEXT, false);
        box.addView(status);

        TextView chooseLbl = text("Root 注入目标分区（boot 内核 ramdisk 或 init_boot）：", 12, SUB, false);
        box.addView(chooseLbl);
        final RadioGroup targetGroup = new RadioGroup(this);
        final RadioButton rbBoot = new RadioButton(this);
        rbBoot.setText("boot"); rbBoot.setTextColor(TEXT);
        rbBoot.setId(1);
        final RadioButton rbIb = new RadioButton(this);
        rbIb.setText("init_boot"); rbIb.setTextColor(TEXT);
        rbIb.setId(2);
        targetGroup.addView(rbBoot); targetGroup.addView(rbIb);
        targetGroup.check("init_boot".equals(c.rootTarget) ? 2 : 1);
        targetGroup.setOnCheckedChangeListener((g, checkedId) -> {
            c.rootTarget = checkedId == 2 ? "init_boot" : "boot";
            try { store.save(c); } catch (Exception ignored) {}
            status.setText(rootStatusText(store.load(c.id)));
        });
        box.addView(targetGroup);

        box.addView(btn("开启 Root（切到已修补 boot）", GREEN, v -> {
            try {
                VmConfig f = store.load(c.id);
                String tgt = targetGroup.getCheckedRadioButtonId() == 2 ? "init_boot" : "boot";
                File patched = "init_boot".equals(tgt)
                        ? store.fileOf(f, f.initBootPatched) : store.fileOf(f, f.bootPatched);
                if (patched == null || !patched.isFile()) {
                    toast("尚未导入该目标的已修补镜像，请先点下方导入或使用在线修补");
                    return;
                }
                f.rootTarget = tgt;
                f.rootEnabled = true;
                store.save(f);
                status.setText(rootStatusText(store.load(c.id)));
                toast("Root 已开启：下次启动将使用 " + patched.getName() + "（Root 仅在虚拟机内生效）");
                refreshList();
            } catch (Exception e) { showError(e); }
        }));
        box.addView(btn("导入已修补 boot 镜像并开启", ACCENT, v -> {
            pendingPatchInitBoot = targetGroup.getCheckedRadioButtonId() == 2;
            lastTargetVmId = c.id;
            pickFileInternal(REQ_PATCHED_BOOT);
        }));

        final LinearLayout logBox = new LinearLayout(this);
        logBox.setOrientation(LinearLayout.VERTICAL);
        final TextView patchLog = text("", 11, SUB, false);
        final ScrollView logScroll = new ScrollView(this);
        logScroll.addView(patchLog);
        logScroll.setVisibility(View.GONE);

        box.addView(btn("一键在线 Magisk 修补（内置官方 v31.1，免电脑）并开启", ACCENT, v -> {
            final boolean ib = targetGroup.getCheckedRadioButtonId() == 2;
            final File src = VmEngine.stockBootForPatch(store.load(c.id), store);
            if (src == null || !src.isFile()) {
                toast("找不到原版 " + (ib ? "init_boot" : "boot") + " 镜像，请先在「分区/boot」导入原版镜像");
                return;
            }
            logScroll.setVisibility(View.VISIBLE);
            patchLog.setText("准备在线修补…\n");
            VmConfig fresh = store.load(c.id);
            File dest = VmEngine.patchedDestFor(fresh, store, src);
            new Thread(() -> {
                try {
                    File out = MagiskPatcher.patch(MainActivity.this, src, dest, store.vmDir(c.id),
                            line -> ui.post(() -> {
                                patchLog.append(line + "\n");
                                logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
                            }));
                    VmConfig f = store.load(c.id);
                    if (out.getName().startsWith("init_boot")) {
                        f.initBootPatched = out.getName();
                        f.rootTarget = "init_boot";
                    } else {
                        f.bootPatched = out.getName();
                        f.rootTarget = "boot";
                    }
                    f.rootEnabled = true;
                    store.save(f);
                    ui.post(() -> {
                        patchLog.append("\n✔ 修补成功，已自动开启 Root！重启虚拟机生效。\n");
                        status.setText(rootStatusText(store.load(c.id)));
                        refreshList();
                    });
                } catch (Exception e) {
                    ui.post(() -> {
                        patchLog.append("\n✘ 修补失败：" + e.getMessage() + "\n\n备选：用 Magisk App 在真机修补 boot.img 后，点上方「导入已修补 boot 镜像并开启」。\n");
                        showError(e);
                    });
                }
            }, "magisk-patch").start();
        }));
        box.addView(logScroll, new LinearLayout.LayoutParams(-1, dp(160)));

        box.addView(btn("关闭 Root（切回原版镜像启动）", GRAY, v -> {
            try {
                VmConfig f = store.load(c.id);
                f.rootEnabled = false;
                store.save(f);
                status.setText(rootStatusText(store.load(c.id)));
                toast("已关闭 Root，将使用原版 boot 启动");
                refreshList();
            } catch (Exception e) { showError(e); }
        }));

        new AlertDialog.Builder(this).setTitle("一键 Root（虚拟机内部 Root，不影响宿主手机）")
                .setView(scrollWrap(box))
                .setPositiveButton("关闭", (d, w) -> { refreshList(); })
                .setNeutralButton("查看修补日志", (d, w) -> {
                    File lf = new File(store.vmDir(c.id), "magisk_last.log");
                    if (lf.isFile()) showTextDialog("Magisk 修补日志", VmStore.tail(lf, 30000));
                    else toast("还没有修补日志");
                }).show();
    }

    private String rootStatusText(VmConfig c) {
        File bp = store.fileOf(c, c.bootPatched);
        File ibp = store.fileOf(c, c.initBootPatched);
        File bs = store.fileOf(c, c.bootStock);
        File ibs = store.fileOf(c, c.initBootStock);
        return "当前 Root 状态: " + (c.rootEnabled ? "✅ 已开启（重启生效）" : "⭕ 未开启")
                + "\nRoot 目标: " + c.rootTarget
                + "\n原版 boot: " + (bs != null && bs.isFile() ? bs.getName() + " ✓" : "未导入")
                + "   修补 boot: " + (bp != null && bp.isFile() ? bp.getName() + " ✓" : "未导入")
                + "\n原版 init_boot: " + (ibs != null && ibs.isFile() ? ibs.getName() + " ✓" : "未导入")
                + "   修补 init_boot: " + (ibp != null && ibp.isFile() ? ibp.getName() + " ✓" : "未导入");
    }

    // ---------- Settings / help / misc ----------

    private void showSettingsDialog(final VmConfig orig) {
        final VmConfig c = store.load(orig.id);
        if (c == null) return;
        LinearLayout box = dialogBox();
        final EditText name = input("名称", c.name, false);
        final EditText cpu = input("CPU 核数", String.valueOf(c.cpuCores), true);
        final EditText mem = input("内存 MB", String.valueOf(c.memoryMb), true);
        final EditText ud = input("userdata 容量 MB（只能增大，扩展稀疏盘）", String.valueOf(c.userdataMb), true);
        final EditText extraCmd = input("附加内核启动参数 cmdlineExtra", c.cmdlineExtra, false);
        final RadioGroup rg = modeGroup(new String[]{QemuArgs.MODE_KERNEL, QemuArgs.MODE_UEFI},
                "KERNEL 独立内核直启（默认）", "UEFI 引导（实验）");
        box.addView(name); box.addView(cpu); box.addView(mem); box.addView(ud); box.addView(extraCmd); box.addView(rg);
        final RadioGroup dispGroup = new RadioGroup(this);
        RadioButton d0 = new RadioButton(this); d0.setText("virtio-gpu-pci（默认，virtio 图形驱动）"); d0.setTextColor(TEXT); d0.setId(1);
        RadioButton d1 = new RadioButton(this); d1.setText("ramfb（纯线性帧缓冲兜底，兼容 simpledrm/efifb）"); d1.setTextColor(TEXT); d1.setId(2);
        dispGroup.addView(d0); dispGroup.addView(d1);
        dispGroup.check("ramfb".equals(c.displayDevice) ? 2 : 1);
        box.addView(dispGroup);
        final android.widget.CheckBox cbRaw = new android.widget.CheckBox(this);
        cbRaw.setText("原样 ramdisk 直启（不解包合并、直接给内核 boot 原始 ramdisk）");
        cbRaw.setTextColor(TEXT); cbRaw.setChecked(c.rawInitrd);
        final android.widget.CheckBox cbKeepHw = new android.widget.CheckBox(this);
        cbKeepHw.setText("保留原 cmdline（不强制追加 console=ttyAMA0 / hardware=virtio）");
        cbKeepHw.setTextColor(TEXT); cbKeepHw.setChecked(c.keepHardwareCmdline);
        final EditText hwVal = input("指定 androidboot.hardware（可选，如 qcom / mt65xx / exynos4）", c.hardwareValue, false);
        final EditText cpuMod = input("CPU 型号（留空默认；可选 cortex-a15 / cortex-a57 / max,pauth=off）", c.cpuModel, false);
        box.addView(cbRaw); box.addView(cbKeepHw); box.addView(hwVal); box.addView(cpuMod);
        box.addView(btn("一键取消干扰项（恢复 KERNEL + virtio-gpu，点后再点保存）", ACCENT, v -> {
            android.widget.RadioButton k0 = (android.widget.RadioButton) rg.getChildAt(0);
            if (k0 != null) rg.check(k0.getId());
            dispGroup.check(1);
            cbRaw.setChecked(false);
            cbKeepHw.setChecked(false);
            hwVal.setText("");
            cpuMod.setText("");
            extraCmd.setText("");
            toast("干扰项已全部复位，请点右下角「保存」生效");
        }));
        box.addView(text("端口信息：VNC=127.0.0.1:" + (5900 + c.vncDisplay) + "（仅本机回环）  HMP=" + c.monitorPort
                + "  ADB 主机端口=" + c.adbPort + "（转发到客户机 5555，可尝试 adb connect 127.0.0.1:" + c.adbPort + "）", 12, SUB, false));
        new AlertDialog.Builder(this).setTitle("虚拟机设置").setView(scrollWrap(box))
                .setPositiveButton("保存", (d, w) -> {
                    try {
                        c.name = name.getText().toString().trim();
                        c.cpuCores = parseInt(cpu.getText().toString(), c.cpuCores);
                        c.memoryMb = parseInt(mem.getText().toString(), c.memoryMb);
                        long newUd = Long.parseLong(ud.getText().toString().trim());
                        if (newUd > c.userdataMb) {
                            c.userdataMb = newUd;
                            File uf = store.fileOf(c, c.userdataDisk);
                            if (uf != null && uf.getName().endsWith(".raw")) {
                                try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(uf, "rw")) {
                                    raf.setLength(newUd * 1024L * 1024L);
                                }
                            }
                        }
                        c.cmdlineExtra = extraCmd.getText().toString().trim();
                        c.bootMode = rg.getCheckedRadioButtonId() == 2 ? QemuArgs.MODE_UEFI : QemuArgs.MODE_KERNEL;
                        c.displayDevice = dispGroup.getCheckedRadioButtonId() == 2 ? "ramfb" : "virtio-gpu-pci";
                        c.rawInitrd = cbRaw.isChecked();
                        c.keepHardwareCmdline = cbKeepHw.isChecked();
                        c.hardwareValue = hwVal.getText().toString().trim();
                        c.cpuModel = cpuMod.getText().toString().trim();
                        store.save(c);
                        refreshList();
                        toast("设置已保存（重启虚拟机生效）");
                    } catch (Exception e) { showError(e); }
                }).setNegativeButton("取消", null).show();
    }

    private void showHelpDialog() {
        StringBuilder sb = new StringBuilder();
        sb.append("【一、快速获得可运行系统】\n")
                .append("推荐 LineageOS virt ARM64（专为 QEMU virt 平台构建）：\n")
                .append("• 完整镜像包(zip)：\nhttps://github.com/jqssun/android-lineage-qemu/releases/latest/download/lineage_virtio_arm64only-ota.zip\n")
                .append("• 仅 boot 镜像(boot.img)：\nhttps://github.com/jqssun/android-lineage-qemu/releases/latest/download/boot_arm64only.img\n\n")
                .append("把 zip 链接点「URL 下载导入」，或先下载到手机/网盘再用「导入系统包」选中。导入会自动从 vda 主盘提取 boot、vendor_boot，并按 /dev/block/vdb 挂载 userdata。\n\n")
                .append("【二、boot 与 Virt / 附加分区说明】\n")
                .append("1. 「分区/boot」支持挂载：boot、修补 boot、init_boot、vendor_boot（Virt 平台供应商分区）、vbmeta、dtbo、附加 ramdisk、独立 kernel Image、vda/vdb 磁盘，以及挂载任意附加磁盘到 vdc+。\n")
                .append("2. KERNEL 直启模式下，App 会自动提取 boot 内核，把 vendor_boot 与 boot 的多段 LZ4 压缩 ramdisk 用纯 Java 解压合并为一个标准 newc initramfs（vendor 在前、boot 在后覆盖，避免 Android 14+ 找 init 冲突），并正确拼接 vendor_boot 的 bootconfig trailer 和合并 cmdline（含 arm64.nobti 等关键参数）。\n")
                .append("3. 如果主盘是 raw 格式，可以把 boot / vendor_boot / vbmeta / dtbo 刷入 GPT 分区，也可作为磁盘驱动器挂载。\n\n")
                .append("【三、一键 Root 原理与方式】\n")
                .append("Root 只发生在虚拟机内部，绝不修改宿主手机 boot，也不需要宿主手机 root。\n")
                .append("• 方式 A（最稳）：用官方 Magisk App 在手机/其它设备修补 boot.img 得到 magisk_patched-*.img，在本 App「一键 Root」→「导入已修补 boot 镜像并开启」。切换 Root 开关即可在修补版/原版间自由切换。\n")
                .append("• 方式 B：在「一键 Root」里直接点「一键在线 Magisk 修补」，App 内置官方 Magisk v31.1 的 magiskboot / magiskinit（ARM64 原生执行），在本机直接修补原版 boot。首次 Magisk 环境变量设置由内核 cmdline 和修补脚本完成；若个别机型修补失败，请用方式 A。\n")
                .append("• 开启 Root 时 App 还会自动把 verifiedbootstate=orange、vbmeta.flags=3 等参数传给内核。\n\n")
                .append("【四、非 AOSP / 厂商 ROM 驱动兼容性（重要）】\n如果导入的是手机厂商自制 ROM（非 QEMU virt 专用构建、也非 GSI），其专有 GPU（Adreno/Mali）、SoC 外设驱动与物理 fstab 路径绑死硬件，在 QEMU virt 下会出现驱动异常、黑屏甚至内核 panic。点「分区/boot」里的「镜像兼容性体检」可提前检测 fstab 物理路径和厂商 .ko 驱动；App 也会在合并时自动把 by-name 路径改写为 /dev/block/by-name、把 /data 指向 vdb。专有 GPU 硬件本身 QEMU 无法模拟，此类整机厂商镜像建议改用 GSI 通用系统镜像 + QEMU 的 boot/vendor_boot。\n\n【五、网络目录 / 挂仔】\n")
                .append("支持两种导入方式：① 点「导入系统包」弹出系统 SAF 文件选择器，侧栏可直接选挂载了网络共享/网盘的目录工具（DocumentsProvider），无需额外挂载权限；② 点「URL 下载导入」直接给 http(s) 直链下载导入。\n\n")
                .append("【六、性能与 ADB】\n")
                .append("普通手机未授权 /dev/kvm 时 QEMU 使用内置 TCG 纯软件模拟（已开启多线程与 1GB TB 缓存），ARM 真机模拟 ARM 客户机比 PC 跨架构快很多，但首次开机进入桌面可能需要 2~10 分钟，请耐心等待或查看画面。串口日志保存在各虚拟机目录 serial.log，QEMU 日志在 qemu.log。\n")
                .append("开源声明：内置 QEMU（GPL-2.0）与 Magisk（GPL-3.0）组件，项目遵循 GPL-3.0。");
        showTextDialog("使用说明与镜像获取指南", sb.toString());
    }

    private void confirmDelete(final VmConfig c) {
        new AlertDialog.Builder(this).setTitle("删除虚拟机 " + c.name + "？")
                .setMessage("将停止进程并删除独立目录 " + store.vmDir(c.id).getAbsolutePath() + " 下的所有磁盘与镜像，不可恢复。")
                .setPositiveButton("删除", (d, w) -> new Thread(() -> {
                    try { store.deleteVm(c); } catch (Exception ignored) {}
                    ui.post(this::refreshList);
                }).start()).setNegativeButton("取消", null).show();
    }

    private void openConsole(VmConfig c) {
        Intent it = new Intent(this, VmConsoleActivity.class);
        it.putExtra("vmId", c.id);
        startActivity(it);
    }

    // ---------- UI helpers ----------

    private void pickFileInternal(int req) {
        Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        it.addCategory(Intent.CATEGORY_OPENABLE);
        it.setType("*/*");
        startActivityForResult(Intent.createChooser(it, "选择镜像/分区文件（可选网络目录）"), req);
    }

    private String displayNameOf(Uri uri) {
        String name = "image.img";
        try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
            }
        } catch (Exception ignored) {}
        return name != null ? name : "image.img";
    }

    private String slotLabel(String slot) {
        switch (slot) {
            case "bootStock": return "boot";
            case "bootPatched": return "修补 boot";
            case "vendorBoot": return "vendor_boot";
            default: return slot;
        }
    }

    private RadioGroup modeGroup(String[] modes, String label0, String label1) {
        RadioGroup rg = new RadioGroup(this);
        for (int i = 0; i < modes.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(i == 0 ? label0 : label1);
            rb.setTextColor(TEXT);
            rb.setId(i + 1);
            rg.addView(rb);
        }
        rg.check(1);
        return rg;
    }

    private EditText input(String hint, String val, boolean numeric) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(SUB);
        e.setText(val);
        e.setTextColor(TEXT);
        e.setTextSize(14);
        e.setSingleLine(true);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        if (numeric) e.setInputType(InputType.TYPE_CLASS_NUMBER);
        return e;
    }

    private LinearLayout dialogBox() {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        int p = dp(8);
        b.setPadding(p, p, p, p);
        return b;
    }

    private ScrollView scrollWrap(View v) {
        ScrollView s = new ScrollView(this);
        s.addView(v);
        return s;
    }

    private Button btn(String text, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setMinHeight(dp(36));
        b.setMinimumWidth(0);
        b.setPadding(dp(8), dp(4), dp(8), dp(4));
        GradientDrawable bg = roundRect(color, dp(8));
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams weightLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        return lp;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(null, android.graphics.Typeface.BOLD);
        return t;
    }

    private GradientDrawable roundRect(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private static String humanMb(long bytes) { return String.format(Locale.US, "%.1f", bytes / 1048576.0); }

    private void toast(String s) {
        ui.post(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
    }

    private void showError(Exception e) {
        showTextDialog("操作失败", String.valueOf(e.getMessage() != null ? e.getMessage() : e));
    }

    private void showTextDialog(String title, String content) {
        ScrollView sv = new ScrollView(this);
        TextView tv = text(content, 13, TEXT, false);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        sv.addView(tv);
        new AlertDialog.Builder(this).setTitle(title).setView(sv)
                .setPositiveButton("关闭", null)
                .setNeutralButton("复制全部", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("DroidVirt", content));
                    toast("已复制到剪贴板");
                }).show();
    }

}

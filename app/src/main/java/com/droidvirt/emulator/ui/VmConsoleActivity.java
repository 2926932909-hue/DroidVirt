package com.droidvirt.emulator.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.droidvirt.emulator.vm.VmConfig;
import com.droidvirt.emulator.vm.VmEngine;
import com.droidvirt.emulator.vm.VmStore;
import com.droidvirt.emulator.vm.VncClient;

import java.io.File;
import java.net.InetSocketAddress;
import java.net.Socket;

/** Fullscreen guest display over QEMU VNC, with touch-to-tablet input, keyboard injection and power controls. */
public class VmConsoleActivity extends Activity {
    private String vmId;
    private VmStore store;
    private VmConfig cfg;
    private VncClient vnc;
    private VncSurface surface;
    private TextView statusBar;
    private LinearLayout toolbar;
    private FrameLayout rootFrame;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean destroyed = false;
    private volatile boolean connecting = false;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        vmId = getIntent().getStringExtra("vmId");
        store = new VmStore(this);
        cfg = vmId != null ? store.load(vmId) : null;
        if (cfg == null) { finish(); return; }

        rootFrame = new FrameLayout(this);
        rootFrame.setBackgroundColor(Color.BLACK);
        setContentView(rootFrame);

        surface = new VncSurface();
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(-1, -1);
        rootFrame.addView(surface, slp);

        LinearLayout topWrap = new LinearLayout(this);
        topWrap.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        rootFrame.addView(topWrap, tlp);

        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setBackgroundColor(Color.parseColor("#d910151c"));
        toolbar.setPadding(dp(4), dp(4), dp(4), dp(4));
        topWrap.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));

        addToolBtn(toolbar, "返回", v -> finish());
        addToolBtn(toolbar, "全屏", v -> toggleFullscreen());
        addToolBtn(toolbar, "重连画面", v -> reconnect());
        addToolBtn(toolbar, "键盘输入", v -> showTextInputDialog());
        addToolBtn(toolbar, "按键", v -> showSpecialKeysDialog());
        addToolBtn(toolbar, "电源/重启", v -> showPowerDialog());
        addToolBtn(toolbar, "日志", v -> showLogDialog());

        statusBar = new TextView(this);
        statusBar.setTextColor(Color.parseColor("#cbd5e1"));
        statusBar.setBackgroundColor(Color.parseColor("#99000000"));
        statusBar.setTextSize(11);
        statusBar.setPadding(dp(8), dp(3), dp(8), dp(3));
        statusBar.setText("正在准备虚拟机显示输出…");
        topWrap.addView(statusBar, new LinearLayout.LayoutParams(-1, -2));

        ensureStartedAndConnect();
    }

    private void ensureStartedAndConnect() {
        if (!VmEngine.isRunning(vmId)) {
            statusBar.setText("正在启动 QEMU 虚拟机（独立内核 + 合并 ramdisk）…");
            VmEngine.startAsync(this, vmId, (id, msg, ok) -> ui.post(() -> {
                if (!ok) {
                    statusBar.setText("启动失败: " + msg);
                    Toast.makeText(this, "虚拟机启动失败，请查看提示", Toast.LENGTH_LONG).show();
                    new AlertDialog.Builder(this).setTitle("QEMU 启动失败").setMessage(msg)
                            .setPositiveButton("知道了", null).show();
                } else {
                    statusBar.setText(msg + " — 正在等待画面…");
                }
            }));
        }
        connectVncLoop();
    }

    private void reconnect() {
        if (vnc != null) { vnc.close(); vnc = null; }
        connectVncLoop();
    }

    private void connectVncLoop() {
        if (connecting) return;
        connecting = true;
        statusBar.setText("正在连接内部 VNC 画面端口 " + (5900 + cfg.vncDisplay) + "（客户机启动后自动出现画面）…");
        new Thread(() -> {
            int port = 5900 + cfg.vncDisplay;
            for (int i = 0; i < 160 && !destroyed; i++) {
                try (Socket test = new Socket()) {
                    test.connect(new InetSocketAddress("127.0.0.1", port), 1500);
                    // Probe succeeded; start real VNC client
                    ui.post(() -> {
                        connecting = false;
                        startRealVnc(port);
                    });
                    return;
                } catch (Exception ignored) {
                    try { Thread.sleep(1500); } catch (InterruptedException e) { return; }
                }
            }
            ui.post(() -> {
                connecting = false;
                if (!destroyed) statusBar.setText("暂未连上 VNC 画面。若虚拟机正在启动请稍候点「重连画面」；也可查看设置里的 serial.log / qemu.log。");
            });
        }, "vnc-connect-probe").start();
    }

    private void startRealVnc(int port) {
        if (destroyed) return;
        if (vnc != null) vnc.close();
        statusBar.setText("连接 VNC 中…");
        vnc = new VncClient("127.0.0.1", port, new VncClient.Listener() {
            @Override public void onConnected(int width, int height) {
                ui.post(() -> {
                    if (!destroyed) {
                        statusBar.setText("已连接  " + width + "x" + height + "  ·  单击=鼠标左键 / 长按=右键 / 拖动=按住左键移动");
                        surface.invalidate();
                    }
                });
            }

            @Override public void onFrame(Bitmap bitmap) {
                ui.post(() -> { if (!destroyed) surface.invalidate(); });
            }

            @Override public void onDisconnected(String reason) {
                ui.post(() -> {
                    if (!destroyed) {
                        statusBar.setText("画面连接断开: " + reason + "（若虚拟机已退出会显示日志提示；也可点「重连画面」）");
                    }
                });
            }
        });
        vnc.start();
    }

    private void addToolBtn(LinearLayout bar, String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(10);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor("#334155"));
        b.setPadding(dp(3), 0, dp(3), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        lp.setMargins(dp(2), 0, dp(2), 0);
        bar.addView(b, lp);
        b.setOnClickListener(l);
    }

    private void toggleFullscreen() {
        boolean hidden = toolbar.getVisibility() == View.GONE;
        toolbar.setVisibility(hidden ? View.VISIBLE : View.GONE);
        if (hidden) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN);
        }
    }

    private void showLogDialog() {
        File dir = store.vmDir(vmId);
        final String[] names = {"serial.log（内核串口日志末尾）", "qemu.log（QEMU 进程输出）", "serial.prev.log（上次启动串口）"};
        final String[] files = {"serial.log", "qemu.log", "serial.prev.log"};
        new AlertDialog.Builder(this).setTitle("诊断日志（排查驱动异常/黑屏）").setItems(names, (d, w) -> {
            File lf = new File(dir, files[w]);
            String content = VmStore.tail(lf, 24000);
            android.widget.ScrollView sv = new android.widget.ScrollView(this);
            TextView tv = new TextView(this);
            tv.setText(content);
            tv.setTextColor(Color.WHITE);
            tv.setBackgroundColor(Color.parseColor("#111318"));
            tv.setTextSize(11);
            tv.setTypeface(android.graphics.Typeface.MONOSPACE);
            tv.setTextIsSelectable(true);
            tv.setPadding(dp(8), dp(8), dp(8), dp(8));
            sv.addView(tv);
            new AlertDialog.Builder(this).setTitle(names[w]).setView(sv)
                    .setPositiveButton("关闭", null)
                    .setNeutralButton("复制", (dd, ww) -> {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("vm_log", content));
                        toast("已复制日志");
                    }).show();
        }).show();
    }

    private void showPowerDialog() {
        String[] items = {"优雅关机 (ACPI powerdown，保留后台数据写入)", "重启虚拟机 (HMP system_reset)",
                "强制断电并结束 QEMU 进程", "仅断开画面返回列表（虚拟机继续后台运行）"};
        new AlertDialog.Builder(this).setTitle("虚拟机电源控制 — " + cfg.name).setItems(items, (d, which) -> {
            if (which == 0) {
                VmEngine.hmp(vmId, "system_powerdown");
                statusBar.setText("已发送 ACPI 关机请求");
            } else if (which == 1) {
                String r = VmEngine.hmp(vmId, "system_reset");
                toast("已发送重启: " + r.trim());
            } else if (which == 2) {
                VmEngine.stop(vmId, true);
                toast("已强制结束虚拟机进程");
                finish();
            } else {
                finish();
            }
        }).show();
    }

    private void showTextInputDialog() {
        final EditText et = new EditText(this);
        et.setHint("输入文本（英文/数字直接键入；回车键发送 Enter）");
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(Color.GRAY);
        new AlertDialog.Builder(this).setTitle("向虚拟机键盘输入").setView(et)
                .setPositiveButton("发送", (d, w) -> {
                    String s = et.getText().toString();
                    if (vnc != null) {
                        for (int i = 0; i < s.length(); i++) {
                            char c = s.charAt(i);
                            if (c == '\n') vnc.tapKey(0xff0d);
                            else if (c == '\t') vnc.tapKey(0xff09);
                            else if (c >= 32 && c <= 0x10ffff) vnc.tapKey(c);
                        }
                    }
                })
                .setNeutralButton("输入中文剪贴板提示", (d, w) -> toast("客户机内中文输入建议使用输入法；此处支持 ASCII 直接映射"))
                .setNegativeButton("取消", null).show();
    }

    private void showSpecialKeysDialog() {
        final long[] keys = {0xff1b, 0xff08, 0xff0d, 0xff09, 0xffff, 0xff50, 0xff57, 0xff55, 0xff56, 0xff51, 0xff54, 0xff53, 0xff52, 0xffe3};
        final String[] labels = {"Esc", "退格", "回车", "Tab", "Delete", "Home", "End", "PgUp", "PgDn", "← 左", "↓ 下", "→ 右", "↑ 上", "左 Ctrl"};
        new AlertDialog.Builder(this).setTitle("特殊按键").setItems(labels, (d, w) -> {
            if (vnc != null) vnc.tapKey(keys[w]);
        }).show();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    @Override protected void onDestroy() {
        destroyed = true;
        if (vnc != null) vnc.close();
        super.onDestroy();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (vnc != null && event.getKeyCode() != KeyEvent.KEYCODE_BACK) {
            long ks = androidKeysym(event.getKeyCode());
            if (ks != 0) {
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    // tapKey already sends both press+release; skip duplicate down on ACTION_DOWN
                    return true;
                }
                vnc.tapKey(ks);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private static long androidKeysym(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: return 0xff52;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 0xff54;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0xff51;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 0xff53;
            case KeyEvent.KEYCODE_ENTER: return 0xff0d;
            case KeyEvent.KEYCODE_DEL: return 0xff08;
            case KeyEvent.KEYCODE_TAB: return 0xff09;
            case KeyEvent.KEYCODE_ESCAPE: return 0xff1b;
            case KeyEvent.KEYCODE_HOME: return 0xff50;
            case KeyEvent.KEYCODE_PAGE_UP: return 0xff55;
            case KeyEvent.KEYCODE_PAGE_DOWN: return 0xff56;
            default:
                int uni = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD)
                        .get(keyCode, 0);
                return uni > 0 ? uni : 0;
        }
    }

    /** Guest display view that aspect-fits the VNC bitmap and maps finger coords to guest pixels. */
    private final class VncSurface extends View {
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF dst = new RectF();
        private float downX, downY, lastX, lastY;
        private boolean moved, longPressFired, draggingSent;
        private final Runnable longPressTask = new Runnable() {
            @Override public void run() {
                if (!moved && vnc != null) {
                    longPressFired = true;
                    float[] g = toGuest(downX, downY);
                    vnc.tapPointer((int) g[0], (int) g[1], 4); // right button
                }
            }
        };

        VncSurface() { super(VmConsoleActivity.this); }

        @Override protected void onDraw(Canvas canvas) {
            canvas.drawColor(Color.BLACK);
            Bitmap bmp = vnc != null ? vnc.getBitmap() : null;
            if (bmp != null) {
                float scale = Math.min(getWidth() / (float) bmp.getWidth(), getHeight() / (float) bmp.getHeight());
                float w = bmp.getWidth() * scale, h = bmp.getHeight() * scale;
                dst.set((getWidth() - w) / 2f, (getHeight() - h) / 2f, (getWidth() + w) / 2f, (getHeight() + h) / 2f);
                synchronized (bmp) { canvas.drawBitmap(bmp, null, dst, paint); }
            }
        }

        private float[] toGuest(float x, float y) {
            Bitmap bmp = vnc != null ? vnc.getBitmap() : null;
            if (bmp == null || dst.width() <= 0) return new float[]{0, 0};
            int gx = (int) ((x - dst.left) * bmp.getWidth() / dst.width());
            int gy = (int) ((y - dst.top) * bmp.getHeight() / dst.height());
            return new float[]{Math.max(0, Math.min(bmp.getWidth() - 1, gx)), Math.max(0, Math.min(bmp.getHeight() - 1, gy))};
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (vnc == null) return true;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = lastX = e.getX(); downY = lastY = e.getY();
                    moved = false; longPressFired = false; draggingSent = false;
                    removeCallbacks(longPressTask);
                    postDelayed(longPressTask, 550);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (Math.hypot(e.getX() - downX, e.getY() - downY) > dp(12)) {
                        moved = true;
                        removeCallbacks(longPressTask);
                    }
                    if (moved && !longPressFired) {
                        if (!draggingSent) {
                            float[] g0 = toGuest(downX, downY);
                            vnc.pointerEvent((int) g0[0], (int) g0[1], 1);
                            draggingSent = true;
                        }
                        float[] g = toGuest(e.getX(), e.getY());
                        vnc.pointerEvent((int) g[0], (int) g[1], 1);
                        lastX = e.getX(); lastY = e.getY();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    removeCallbacks(longPressTask);
                    if (longPressFired) {
                        float[] g = toGuest(e.getX(), e.getY());
                        vnc.pointerEvent((int) g[0], (int) g[1], 0);
                    } else if (draggingSent || moved) {
                        float[] g = toGuest(e.getX(), e.getY());
                        vnc.pointerEvent((int) g[0], (int) g[1], 0);
                    } else {
                        float[] g = toGuest(e.getX(), e.getY());
                        vnc.tapPointer((int) g[0], (int) g[1], 1);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(longPressTask);
                    if (draggingSent || longPressFired) {
                        float[] g = toGuest(e.getX(), e.getY());
                        vnc.pointerEvent((int) g[0], (int) g[1], 0);
                    }
                    return true;
            }
            return super.onTouchEvent(e);
        }

    }

}

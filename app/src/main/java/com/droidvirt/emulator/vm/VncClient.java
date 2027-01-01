package com.droidvirt.emulator.vm;

import android.graphics.Bitmap;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Minimal RFB 3.8 VNC client (Raw encoding + DesktopSize pseudo-encoding), 32bpp true-color, USB tablet pointer. */
public final class VncClient {
    public interface Listener {
        void onConnected(int width, int height);
        void onFrame(Bitmap bitmap);
        void onDisconnected(String reason);
    }

    private final String host;
    private final int port;
    private final Listener listener;
    private final ExecutorService sendExec = Executors.newSingleThreadExecutor();
    private volatile boolean running = true;
    private Socket socket;
    private DataInputStream in;
    private DataOutputStream out;
    private final Object outLock = new Object();
    private int width = 0;
    private int height = 0;
    private volatile Bitmap bitmap;
    private int[] rectPixels = new int[1024 * 768];
    private byte[] rowBytes = new byte[1024 * 4];

    public VncClient(String host, int port, Listener listener) {
        this.host = host;
        this.port = port;
        this.listener = listener;
    }

    public void start() {
        Thread t = new Thread(new Runnable() {
            @Override public void run() { runLoop(); }
        }, "vnc-client");
        t.start();
    }

    private void runLoop() {
        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), 10000);
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 131072));
            out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 8192));

            byte[] ver = new byte[12];
            in.readFully(ver);
            String sv = new String(ver, StandardCharsets.US_ASCII);
            if (!sv.startsWith("RFB ")) throw new IOException("非 VNC 服务端响应: " + sv.trim());
            synchronized (outLock) {
                out.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }
            int count = in.readUnsignedByte();
            if (count == 0) {
                int len = in.readInt();
                byte[] reason = new byte[Math.min(Math.max(len, 0), 4096)];
                in.readFully(reason);
                throw new IOException("VNC 拒绝连接: " + new String(reason, StandardCharsets.UTF_8));
            }
            byte[] types = new byte[count];
            in.readFully(types);
            boolean foundNone = false;
            for (byte b : types) if ((b & 0xff) == 1) foundNone = true;
            if (!foundNone) throw new IOException("VNC 需要密码认证（本模拟器内部 VNC 默认免密）");
            synchronized (outLock) {
                out.writeByte(1); // security type None
                out.flush();
            }
            int secResult = in.readInt();
            if (secResult != 0) throw new IOException("VNC 安全握手失败 code=" + secResult);

            synchronized (outLock) {
                out.writeByte(1); // ClientInit shared
                out.flush();
            }
            width = in.readUnsignedShort();
            height = in.readUnsignedShort();
            byte[] pixFmt = new byte[16];
            in.readFully(pixFmt);
            int nameLen = in.readInt();
            if (nameLen > 0 && nameLen < 65536) {
                byte[] name = new byte[nameLen];
                in.readFully(name);
            }
            if (width <= 0 || height <= 0 || width > 8192 || height > 8192) {
                throw new IOException("VNC 分辨率异常: " + width + "x" + height);
            }
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);

            // SetPixelFormat: 32bpp, depth 24, LE, trueColor, max 255/255/255, shifts 16/8/0
            byte[] setPf = new byte[20];
            setPf[0] = 0;
            setPf[4] = 32;
            setPf[5] = 24;
            setPf[6] = 0;
            setPf[7] = 1;
            setPf[9] = (byte) 255;
            setPf[11] = (byte) 255;
            setPf[13] = (byte) 255;
            setPf[14] = 16;
            setPf[15] = 8;
            setPf[16] = 0;

            // SetEncodings: count 2 -> Raw (0), DesktopSize (-223)
            byte[] se = new byte[12];
            se[0] = 2;
            se[3] = 2;
            se[8] = (byte) 0xff;
            se[9] = (byte) 0xff;
            se[10] = (byte) 0xff;
            se[11] = 0x21; // -223 = 0xffffff21 -> low byte 0x21, others 0xff
            synchronized (outLock) {
                out.write(setPf);
                out.write(se);
                out.flush();
            }
            sendRequest(false);
            listener.onConnected(width, height);
            readLoop();
        } catch (Exception e) {
            if (running) listener.onDisconnected(e.getMessage() != null ? e.getMessage() : String.valueOf(e));
        } finally {
            close();
        }
    }

    private void readLoop() throws IOException {
        byte[] padAndCount = new byte[3];
        byte[] rectHdr = new byte[12];
        while (running) {
            int type = in.readUnsignedByte();
            if (type == 0) { // FramebufferUpdate
                in.readFully(padAndCount); // 1 pad + u16 nrects
                int nrects = ((padAndCount[1] & 0xff) << 8) | (padAndCount[2] & 0xff);
                for (int r = 0; r < nrects; r++) {
                    in.readFully(rectHdr);
                    int x = ((rectHdr[0] & 0xff) << 8) | (rectHdr[1] & 0xff);
                    int y = ((rectHdr[2] & 0xff) << 8) | (rectHdr[3] & 0xff);
                    int w = ((rectHdr[4] & 0xff) << 8) | (rectHdr[5] & 0xff);
                    int h = ((rectHdr[6] & 0xff) << 8) | (rectHdr[7] & 0xff);
                    int enc = ((rectHdr[8] & 0xff) << 24) | ((rectHdr[9] & 0xff) << 16)
                            | ((rectHdr[10] & 0xff) << 8) | (rectHdr[11] & 0xff);
                    if (enc == -223) { // DesktopSize pseudo-encoding
                        if (w > 0 && h > 0 && w <= 8192 && h <= 8192) {
                            width = w;
                            height = h;
                            bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                            listener.onConnected(w, h);
                        }
                    } else if (enc == 0) { // Raw 32bpp LE (B, G, R, X)
                        if (w <= 0 || h <= 0 || w > width || h > height) {
                            throw new IOException("VNC 矩形尺寸异常 " + w + "x" + h);
                        }
                        int rowLen = w * 4;
                        if (rowBytes.length < rowLen) rowBytes = new byte[rowLen + 1024];
                        if (rectPixels.length < w * h) rectPixels = new int[w * h + 4096];
                        Bitmap target = bitmap;
                        for (int row = 0; row < h; row++) {
                            in.readFully(rowBytes, 0, rowLen);
                            int base = row * w;
                            for (int col = 0; col < w; col++) {
                                int p = col * 4;
                                rectPixels[base + col] = 0xff000000
                                        | ((rowBytes[p + 2] & 0xff) << 16)
                                        | ((rowBytes[p + 1] & 0xff) << 8)
                                        | (rowBytes[p] & 0xff);
                            }
                        }
                        if (target != null && x >= 0 && y >= 0 && x + w <= target.getWidth() && y + h <= target.getHeight()) {
                            synchronized (target) {
                                target.setPixels(rectPixels, 0, w, x, y, w, h);
                            }
                        }
                    } else {
                        throw new IOException("收到未声明的 VNC 编码类型: " + enc);
                    }
                }
                if (bitmap != null) listener.onFrame(bitmap);
                sendRequest(true);
            } else if (type == 1) { // SetColourMapEntries
                byte[] h5 = new byte[5];
                in.readFully(h5);
                long skip = (long) (((h5[3] & 0xff) << 8) | (h5[4] & 0xff)) * 6L;
                skipFully(skip);
            } else if (type == 2) { // Bell
                // 0-byte payload
            } else if (type == 3) { // ServerCutText
                byte[] h7 = new byte[7];
                in.readFully(h7);
                long len = ((long) (h7[3] & 0xff) << 24) | ((h7[4] & 0xff) << 16) | ((h7[5] & 0xff) << 8) | (h7[6] & 0xff);
                skipFully(len);
            } else {
                throw new IOException("未知 VNC 服务端消息类型: " + type);
            }
        }
    }

    private void skipFully(long bytes) throws IOException {
        long left = bytes;
        while (left > 0) {
            long k = in.skip(left);
            if (k <= 0) { in.readByte(); k = 1; }
            left -= k;
        }
    }

    private void sendRequest(boolean incremental) {
        synchronized (outLock) {
            try {
                if (out == null) return;
                out.writeByte(3);
                out.writeByte(incremental ? 1 : 0);
                out.writeShort(0);
                out.writeShort(0);
                out.writeShort(width);
                out.writeShort(height);
                out.flush();
            } catch (Exception ignored) {}
        }
    }

    public void pointerEvent(final int x, final int y, final int mask) {
        sendExec.execute(new Runnable() {
            @Override public void run() {
                synchronized (outLock) {
                    try {
                        if (out == null) return;
                        out.writeByte(5);
                        out.writeByte(mask);
                        out.writeShort(Math.max(0, Math.min(65535, x)));
                        out.writeShort(Math.max(0, Math.min(65535, y)));
                        out.flush();
                    } catch (Exception ignored) {}
                }
            }
        });
    }

    public void tapPointer(final int x, final int y, final int mask) {
        sendExec.execute(new Runnable() {
            @Override public void run() {
                synchronized (outLock) {
                    try {
                        if (out == null) return;
                        out.writeByte(5); out.writeByte(0); out.writeShort(x); out.writeShort(y); out.flush();
                        Thread.sleep(30);
                        out.writeByte(5); out.writeByte(mask); out.writeShort(x); out.writeShort(y); out.flush();
                        Thread.sleep(55);
                        out.writeByte(5); out.writeByte(0); out.writeShort(x); out.writeShort(y); out.flush();
                    } catch (Exception ignored) {}
                }
            }
        });
    }

    public void tapKey(final long keysym) {
        sendExec.execute(new Runnable() {
            @Override public void run() {
                synchronized (outLock) {
                    try {
                        if (out == null) return;
                        out.writeByte(4); out.writeBoolean(true); out.writeShort(0); out.writeInt((int) keysym);
                        out.writeByte(4); out.writeBoolean(false); out.writeShort(0); out.writeInt((int) keysym);
                        out.flush();
                    } catch (Exception ignored) {}
                }
            }
        });
    }

    public Bitmap getBitmap() { return bitmap; }

    public void close() {
        running = false;
        try { if (socket != null) socket.close(); } catch (Exception ignored) {}
        sendExec.shutdownNow();
    }
}

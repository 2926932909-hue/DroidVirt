package com.droidvirt.emulator.core;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import dalvik.system.DexClassLoader;

/**
 * Online hot-patch manager (v1.2.1 network upgrade).
 * Loads small .dex patches (downloaded from GitHub repo / imported locally) via DexClassLoader
 * so logic fixes (cmdline, QemuArgs.Input, raw QEMU argv list, fstab rewrite) apply WITHOUT reinstalling the APK.
 */
public final class PatchManager {
    private PatchManager() {}

    public static final String DEFAULT_MANIFEST_URL =
            "https://raw.githubusercontent.com/2926932909-hue/DroidVirt/main/patches/manifest.json";

    private static final String REPO_OWNER = "2926932909-hue";
    private static final String REPO_NAME = "DroidVirt";
    private static final String REPO_BRANCH = "main";
    private static final String REPO_PATCH_SUBDIR = "patches/";

    private static final String[] REPO_PATCH_BASES = new String[] {
            "https://raw.githubusercontent.com/" + REPO_OWNER + "/" + REPO_NAME + "/" + REPO_BRANCH + "/" + REPO_PATCH_SUBDIR,
            "https://gh-proxy.com/https://raw.githubusercontent.com/" + REPO_OWNER + "/" + REPO_NAME + "/" + REPO_BRANCH + "/" + REPO_PATCH_SUBDIR,
            "https://fastly.jsdelivr.net/gh/" + REPO_OWNER + "/" + REPO_NAME + "@" + REPO_BRANCH + "/" + REPO_PATCH_SUBDIR,
            "https://cdn.jsdelivr.net/gh/" + REPO_OWNER + "/" + REPO_NAME + "@" + REPO_BRANCH + "/" + REPO_PATCH_SUBDIR,
            "https://testingcf.jsdelivr.net/gh/" + REPO_OWNER + "/" + REPO_NAME + "@" + REPO_BRANCH + "/" + REPO_PATCH_SUBDIR,
            "https://gcore.jsdelivr.net/gh/" + REPO_OWNER + "/" + REPO_NAME + "@" + REPO_BRANCH + "/" + REPO_PATCH_SUBDIR,
    };

    private static final String PREFS = "droidvirt_patches";
    private static Context sCtx;
    private static volatile boolean sHasActive = false;
    private static final Map<String, DexClassLoader> sLoaders = new HashMap<>();
    private static final Map<String, String> sLastError = new HashMap<>();
    private static volatile String sLastSourceLabel = "";

    public interface ProgressCb { void onProgress(String msg, long done, long total); }

    public static final class PatchInfo {
        public String id = "";
        public String name = "";
        public long version = 1;
        public String type = "dex";
        public String file = "";
        public String url = "";
        public String description = "";
        public String sha256 = "";
    }

    public static final class ManifestResult {
        public List<PatchInfo> patches;
        public String manifestUrlUsed = "";
        public String baseDir = "";
        public String sourceLabel = "";
    }

    public static synchronized void init(Context ctx) {
        if (ctx != null) sCtx = ctx.getApplicationContext();
        sHasActive = computeHasActive();
    }

    public static String getManifestUrl(Context ctx) {
        init(ctx);
        return prefs().getString("manifest_url", DEFAULT_MANIFEST_URL);
    }

    public static void setManifestUrl(Context ctx, String url) {
        init(ctx);
        prefs().edit().putString("manifest_url", url).apply();
    }

    public static String getLastSourceLabel() { return sLastSourceLabel; }

    private static SharedPreferences prefs() {
        return sCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static File patchesDir() {
        File d = new File(sCtx.getFilesDir(), "patches");
        d.mkdirs();
        return d;
    }

    private static boolean computeHasActive() {
        if (sCtx == null) return false;
        Map<String, ?> all = prefs().getAll();
        for (String k : all.keySet()) {
            if (k.startsWith("patch_file_") && prefs().getString(k, "").length() > 0) return true;
        }
        return false;
    }

    public static List<PatchInfo> parseManifest(String json, String baseUrl) throws Exception {
        List<PatchInfo> out = new ArrayList<>();
        JSONObject root = new JSONObject(json);
        String effBase = root.optString("baseUrl", baseUrl);
        if (effBase == null || effBase.trim().isEmpty()) effBase = baseUrl;
        if (!effBase.endsWith("/")) effBase += "/";
        JSONArray arr = root.optJSONArray("patches");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            PatchInfo pi = new PatchInfo();
            pi.id = o.getString("id");
            if (!pi.id.matches("[A-Za-z0-9_.-]{1,64}")) continue;
            pi.name = o.optString("name", pi.id);
            pi.version = o.optLong("version", 1);
            pi.type = o.optString("type", "dex");
            pi.file = o.optString("file", "");
            pi.url = o.optString("url", "");
            pi.description = o.optString("description", "");
            pi.sha256 = o.optString("sha256", "");
            if (pi.url.isEmpty() && !pi.file.isEmpty()) pi.url = effBase + pi.file;
            if (!pi.url.isEmpty()) out.add(pi);
        }
        return out;
    }

    public static List<String> buildManifestCandidates(String manifestUrl) {
        Set<String> out = new LinkedHashSet<>();
        String u = manifestUrl == null ? "" : manifestUrl.trim();
        if (u.isEmpty() || "auto".equalsIgnoreCase(u)) {
            for (String b : REPO_PATCH_BASES) out.add(b + "manifest.json");
            return new ArrayList<>(out);
        }
        out.add(u);
        if (isKnownRepoManifestUrl(u)) {
            for (String b : REPO_PATCH_BASES) out.add(b + "manifest.json");
        }
        return new ArrayList<>(out);
    }

    private static boolean isKnownRepoManifestUrl(String u) {
        String lower = u.toLowerCase(java.util.Locale.US);
        return lower.contains("/" + REPO_OWNER.toLowerCase(java.util.Locale.US) + "/" + REPO_NAME.toLowerCase(java.util.Locale.US) + "/")
                || lower.contains("/gh/" + REPO_OWNER.toLowerCase(java.util.Locale.US) + "/" + REPO_NAME.toLowerCase(java.util.Locale.US) + "@");
    }

    public static List<String> buildFileCandidates(PatchInfo pi, String manifestBaseDir) {
        Set<String> out = new LinkedHashSet<>();
        if (pi.url != null && !pi.url.trim().isEmpty()) out.add(pi.url.trim());
        if (pi.file != null && !pi.file.isEmpty()) {
            String f = pi.file.trim();
            if (f.startsWith("http://") || f.startsWith("https://")) {
                out.add(f);
            } else {
                for (String b : REPO_PATCH_BASES) out.add(b + f);
            }
        }
        if (manifestBaseDir != null && !manifestBaseDir.isEmpty() && pi.file != null && !pi.file.isEmpty() && !pi.file.startsWith("http")) {
            out.add(manifestBaseDir + pi.file);
        }
        return new ArrayList<>(out);
    }

    public static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] dig = md.digest(data);
        StringBuilder sb = new StringBuilder(dig.length * 2);
        for (byte b : dig) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    public static byte[] decodePayload(byte[] raw, String sourceName) throws IOException {
        boolean b64 = (sourceName != null && sourceName.endsWith(".b64"));
        if (!b64 && raw.length > 4 && !(raw[0] == 'd' && raw[1] == 'e' && raw[2] == 'x' && raw[3] == '\n')) {
            b64 = true;
            int sample = Math.min(raw.length, 128);
            for (int i = 0; i < sample; i++) {
                int c = raw[i] & 0xff;
                if (c > 127 || (c < 32 && c != '\n' && c != '\r' && c != ' ' && c != '\t')) { b64 = false; break; }
            }
        }
        byte[] decoded = raw;
        if (b64) {
            try {
                decoded = Base64.getMimeDecoder().decode(raw);
            } catch (IllegalArgumentException e) {
                throw new IOException("Base64 解码失败: " + e.getMessage());
            }
        }
        if (decoded.length < 8 || decoded[0] != 'd' || decoded[1] != 'e' || decoded[2] != 'x' || decoded[3] != '\n') {
            throw new IOException("补丁内容不是有效的 DEX 文件（缺少 dex\\n 魔数）");
        }
        return decoded;
    }

    private static ManifestResult fetchOneManifest(String candidateUrl) throws IOException {
        byte[] raw = httpGet(candidateUrl, 2 * 1024 * 1024, 8000, 12000);
        String json = new String(raw, StandardCharsets.UTF_8);
        String baseDir = candidateUrl.substring(0, candidateUrl.lastIndexOf('/') + 1);
        try {
            List<PatchInfo> list = parseManifest(json, baseDir);
            ManifestResult mr = new ManifestResult();
            mr.patches = list;
            mr.manifestUrlUsed = candidateUrl;
            mr.baseDir = baseDir;
            mr.sourceLabel = new URL(candidateUrl).getHost();
            return mr;
        } catch (Exception e) {
            throw new IOException("补丁清单解析失败: " + e.getMessage());
        }
    }

    public static List<PatchInfo> fetchRemoteManifest(String manifestUrl) throws IOException {
        return fetchOneManifest(manifestUrl).patches;
    }

    public static ManifestResult fetchRemoteManifestSmart(String manifestUrl) throws IOException {
        final List<String> candidates = buildManifestCandidates(manifestUrl);
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(candidates.size(), 6), daemonFactory("patch-manifest"));
        ExecutorCompletionService<ManifestResult> ecs = new ExecutorCompletionService<>(pool);
        List<Future<ManifestResult>> futures = new ArrayList<>();
        List<String> errs = new ArrayList<>();
        try {
            for (final String u : candidates) {
                futures.add(ecs.submit(new Callable<ManifestResult>() {
                    @Override public ManifestResult call() throws Exception { return fetchOneManifest(u); }
                }));
            }
            int remaining = candidates.size();
            long deadline = System.currentTimeMillis() + 22000;
            while (remaining > 0) {
                long waitMs = Math.max(50, deadline - System.currentTimeMillis());
                Future<ManifestResult> done = ecs.poll(waitMs, TimeUnit.MILLISECONDS);
                if (done == null) break;
                remaining--;
                try {
                    ManifestResult r = done.get();
                    sLastSourceLabel = r.sourceLabel;
                    return r;
                } catch (Exception e) {
                    Throwable c = e.getCause() != null ? e.getCause() : e;
                    errs.add(shortReason(c));
                }
                if (System.currentTimeMillis() >= deadline) break;
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IOException("拉取被中断");
        } finally {
            for (Future<?> f : futures) f.cancel(true);
            pool.shutdownNow();
        }
        throw buildNetworkFailure("补丁清单拉取失败", candidates.size(), errs);
    }

    public static void installRemotePatch(PatchInfo pi, ProgressCb cb) throws Exception {
        installRemotePatch(pi, "", cb);
    }

    public static void installRemotePatch(final PatchInfo pi, String manifestBaseDir, ProgressCb cb) throws Exception {
        init(null);
        cbSafe(cb, "正在并行从多个源下载补丁: " + pi.name, 0, 0);
        final List<String> candidates = buildFileCandidates(pi, manifestBaseDir);
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(candidates.size(), 6), daemonFactory("patch-dex"));
        ExecutorCompletionService<byte[]> ecs = new ExecutorCompletionService<>(pool);
        List<Future<byte[]>> futures = new ArrayList<>();
        List<String> errs = new ArrayList<>();
        byte[] dex = null;
        try {
            for (final String u : candidates) {
                futures.add(ecs.submit(new Callable<byte[]>() {
                    @Override public byte[] call() throws Exception {
                        byte[] raw = httpGet(u, 64 * 1024 * 1024, 8000, 20000);
                        byte[] decoded = decodePayload(raw, pi.file.isEmpty() ? u : pi.file);
                        if (pi.sha256 != null && !pi.sha256.trim().isEmpty()) {
                            String actual = sha256Hex(decoded);
                            if (!actual.equalsIgnoreCase(pi.sha256.trim())) {
                                throw new IOException("SHA-256 不匹配（来源可能被污染或文件已更新）");
                            }
                        }
                        return decoded;
                    }
                }));
            }
            int remaining = candidates.size();
            long deadline = System.currentTimeMillis() + 30000;
            while (remaining > 0 && dex == null) {
                long waitMs = Math.max(50, deadline - System.currentTimeMillis());
                Future<byte[]> done = ecs.poll(waitMs, TimeUnit.MILLISECONDS);
                if (done == null) break;
                remaining--;
                try {
                    dex = done.get();
                } catch (Exception e) {
                    Throwable c = e.getCause() != null ? e.getCause() : e;
                    errs.add(shortReason(c));
                }
                if (System.currentTimeMillis() >= deadline) break;
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IOException("补丁下载被中断");
        } finally {
            for (Future<?> f : futures) f.cancel(true);
            pool.shutdownNow();
        }
        if (dex == null) throw buildNetworkFailure("补丁包下载失败（已尝试 " + candidates.size() + " 个源）", candidates.size(), errs);

        cbSafe(cb, "正在校验并安装…", 1, 2);
        commitDex(pi, dex);
        cbSafe(cb, "补丁已安装: " + pi.name + " v" + pi.version, 2, 2);
    }

    private static ThreadFactory daemonFactory(final String prefix) {
        return new ThreadFactory() {
            private int n = 0;
            @Override public Thread newThread(Runnable r) {
                Thread t = new Thread(r, prefix + "-" + (++n));
                t.setDaemon(true);
                return t;
            }
        };
    }

    private static String shortReason(Throwable c) {
        String m = c.getMessage();
        if (m == null || m.trim().isEmpty()) m = c.getClass().getSimpleName();
        return m.length() > 140 ? m.substring(0, 140) + "…" : m;
    }

    private static IOException buildNetworkFailure(String title, int tried, List<String> errs) {
        StringBuilder sb = new StringBuilder();
        sb.append(title).append("（已并行尝试 ").append(tried).append(" 个镜像源）。\n\n");
        sb.append("说明：公开仓库拉取补丁不需要令牌。此类报错通常是手机网络到 GitHub/CDN 连接被重置或代理拦截所致。\n");
        if (!errs.isEmpty()) {
            sb.append("\n各源返回的错误摘要（前几条）：\n");
            int lim = Math.min(4, errs.size());
            for (int i = 0; i < lim; i++) sb.append("• ").append(errs.get(i)).append('\n');
        }
        sb.append("\n建议：直接点下方「本地导入补丁」，用浏览器下载作者给的 .b64 补丁文件后离线安装（零网络依赖）。");
        return new IOException(sb.toString());
    }

    public static void installLocalPatch(Context ctx, InputStream in, String displayName, String customId) throws Exception {
        init(ctx);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
            if (bos.size() > 64 * 1024 * 1024) throw new IOException("补丁文件过大（>64MB）");
        }
        byte[] dex = decodePayload(bos.toByteArray(), displayName);
        String id = (customId != null && !customId.trim().isEmpty())
                ? customId.trim().replaceAll("[^A-Za-z0-9_.-]", "_")
                : displayName.replaceAll("\\.b64$", "").replaceAll("\\.dex$", "").replaceAll("[^A-Za-z0-9_.-]", "_");
        if (id.isEmpty()) id = "local_" + System.currentTimeMillis();
        PatchInfo pi = new PatchInfo();
        pi.id = id;
        pi.name = displayName;
        pi.version = System.currentTimeMillis() / 1000L;
        pi.description = "本地导入补丁";
        commitDex(pi, dex);
    }

    private static void commitDex(PatchInfo pi, byte[] dex) throws IOException {
        File dir = patchesDir();
        String fname = pi.id + "_v" + pi.version + ".dex";
        File tmp = new File(dir, fname + ".tmp");
        File dst = new File(dir, fname);
        if (dst.exists()) dst.setWritable(true);
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(dex);
            fos.getFD().sync();
        }
        if (dst.exists()) dst.delete();
        if (!tmp.renameTo(dst)) throw new IOException("无法写入补丁文件到内部存储");
        if (!dst.setReadOnly()) dst.setReadOnly();
        File[] all = dir.listFiles();
        if (all != null) {
            for (File f : all) {
                if (f.getName().startsWith(pi.id + "_v") && f.getName().endsWith(".dex") && !f.getName().equals(fname)) {
                    f.setWritable(true);
                    f.delete();
                }
            }
        }
        sLoaders.remove(pi.id);
        prefs().edit()
                .putString("patch_file_" + pi.id, fname)
                .putString("patch_name_" + pi.id, pi.name)
                .putString("patch_desc_" + pi.id, pi.description)
                .putLong("patch_ver_" + pi.id, pi.version)
                .apply();
        sHasActive = true;
    }

    public static List<String[]> listInstalled() {
        List<String[]> out = new ArrayList<>();
        if (sCtx == null) return out;
        Map<String, ?> all = prefs().getAll();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            if (e.getKey().startsWith("patch_file_")) {
                String id = e.getKey().substring("patch_file_".length());
                String ver = String.valueOf(prefs().getLong("patch_ver_" + id, 1));
                String name = prefs().getString("patch_name_" + id, id);
                String err = sLastError.containsKey(id) ? (" [上次运行报错: " + sLastError.get(id) + "]") : "";
                out.add(new String[]{id, name + " (v" + ver + ")" + err, String.valueOf(prefs().getString("patch_file_" + id, ""))});
            }
        }
        return out;
    }

    public static boolean isInstalled(String id, long minVersion) {
        if (sCtx == null) return false;
        long ver = prefs().getLong("patch_ver_" + id, -1);
        String f = prefs().getString("patch_file_" + id, "");
        return !f.isEmpty() && ver >= minVersion && new File(patchesDir(), f).isFile();
    }

    public static void uninstall(String id) {
        if (sCtx == null) return;
        String f = prefs().getString("patch_file_" + id, "");
        if (!f.isEmpty()) {
            File file = new File(patchesDir(), f);
            file.setWritable(true);
            file.delete();
        }
        sLoaders.remove(id);
        prefs().edit().remove("patch_file_" + id).remove("patch_name_" + id)
                .remove("patch_desc_" + id).remove("patch_ver_" + id).apply();
        sHasActive = computeHasActive();
    }

    public static Object apply(String hook, Map<String, Object> ctx) {
        if (!sHasActive || sCtx == null) return null;
        Object lastRet = null;
        synchronized (PatchManager.class) {
            Map<String, ?> all = prefs().getAll();
            for (String k : all.keySet()) {
                if (!k.startsWith("patch_file_")) continue;
                String id = k.substring("patch_file_".length());
                String fname = prefs().getString(k, "");
                if (fname.isEmpty()) continue;
                try {
                    String cacheKey = id + "@" + fname;
                    DexClassLoader loader;
                    synchronized (sLoaders) {
                        loader = sLoaders.get(cacheKey);
                        if (loader == null) {
                            File dex = new File(patchesDir(), fname);
                            if (!dex.isFile()) continue;
                            File opt = new File(patchesDir(), "opt");
                            opt.mkdirs();
                            loader = new DexClassLoader(dex.getAbsolutePath(), opt.getAbsolutePath(), null, sCtx.getClassLoader());
                            sLoaders.put(cacheKey, loader);
                        }
                    }
                    Class<?> cls = Class.forName("com.droidvirt.patch.PatchEntry", true, loader);
                    Method m = cls.getMethod("invoke", String.class, Map.class);
                    Object ret = m.invoke(null, hook, ctx);
                    if (ret != null) lastRet = ret;
                    sLastError.remove(id);
                } catch (Throwable t) {
                    String msg = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
                    sLastError.put(id, msg);
                }
            }
        }
        return lastRet;
    }

    private static void cbSafe(ProgressCb cb, String msg, long done, long total) {
        if (cb != null) cb.onProgress(msg, done, total);
    }

    private static byte[] httpGet(String urlStr, int maxBytes) throws IOException {
        return httpGet(urlStr, maxBytes, 15000, 30000);
    }

    private static byte[] httpGet(String urlStr, int maxBytes, int connectMs, int readMs) throws IOException {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "DroidVirt-PatchManager");
        conn.setRequestProperty("Cache-Control", "no-cache");
        try {
            int code = conn.getResponseCode();
            if (code != 200) {
                String extra = (code == 401 || code == 403 || code == 407 || code == 429)
                        ? "（公开仓库拉取补丁无需令牌，此状态码通常是代理认证拦截或镜像限流）"
                        : "（请确认仓库为公开且路径正确）";
                throw new IOException("HTTP " + code + " " + url.getHost() + extra);
            }
            try (InputStream in = conn.getInputStream(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > maxBytes) throw new IOException("下载内容超过大小上限");
                }
                return bos.toByteArray();
            }
        } finally {
            conn.disconnect();
        }
    }
}

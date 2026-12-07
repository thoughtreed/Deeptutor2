package com.deeptutor.mobile.embedded;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;

/**
 * 内置运行时（方案 B）：把 Debian 根文件系统与 proot 一起塞进 APK，在手机本机跑 DeepTutor。
 *
 * 分工：
 *   assets/rootfs.tar.gz       Debian arm64 + python3 + node22 + deeptutor（由 CI 生成）
 *   assets/rootfs.sha256       校验和（可选，存在就校验）
 *   jniLibs/arm64-v8a/libproot.so         proot 可执行体（借 nativeLibraryDir 拿到 exec 权限）
 *   jniLibs/arm64-v8a/libtermuxexec.so    exec 拦截器（让 app 私有目录里的 ELF 能通过 linker 执行）
 *
 * ⚠️ 本类属于「方案 B 骨架」，**尚未在真机上验证**。所有入口都有异常兜底，
 *    失败时只返回错误文本，不会影响「连接远程服务」的正常使用。
 */
public final class EmbeddedRuntime {

    private static final String TAG = "DeepTutorEmbedded";

    public static final String ASSET_ROOTFS = "rootfs.tar.gz";
    public static final String ASSET_SHA256 = "rootfs.sha256";
    private static final String READY_URL = "http://127.0.0.1:3782/";
    private static final long READY_TIMEOUT_MS = 240_000L;

    public interface Callback {
        void onLog(String line, float progress);
        void onReady();
        void onError(String message);
    }

    private static Context appContext;
    private static Process process;
    private static final AtomicBoolean starting = new AtomicBoolean(false);

    private EmbeddedRuntime() {
    }

    public static void attach(Context context) {
        appContext = context.getApplicationContext();
    }

    // ------------------------------------------------------------- 状态查询

    /** APK 里是否带运行时（CI 构建的包才有）。 */
    public static boolean hasBundledRuntime() {
        try (InputStream in = assets().open(ASSET_ROOTFS)) {
            return in != null;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isExtracted() {
        return new File(rootfsDir(), "opt/deeptutor/start.sh").isFile()
                && installMarker().isFile();
    }

    public static boolean isRunning() {
        Process p = process;
        return p != null && p.isAlive();
    }

    public static File rootfsDir() {
        return new File(appContext.getFilesDir(), "rootfs");
    }

    public static File logFile() {
        File dir = new File(appContext.getFilesDir(), "logs");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, "embedded.log");
    }

    private static File installMarker() {
        return new File(appContext.getFilesDir(), ".rootfs-ok");
    }

    private static AssetManager assets() {
        return appContext.getAssets();
    }

    // --------------------------------------------------------------- 解压安装

    /**
     * 解压内置 rootfs（阻塞，请在后台线程调用）。已解压则直接返回。
     */
    public static void install(Callback cb) {
        try {
            if (isExtracted()) {
                cb.onLog("运行时已解压，跳过", 1f);
                // 关键：必须回调 onReady()，否则 ensureInstalledAndStart 不会进入 start()
                cb.onReady();
                return;
            }
            if (!hasBundledRuntime()) {
                cb.onError("当前安装包未内置运行时（需要用 CI 构建的单 APK 版本）");
                return;
            }
            File dest = rootfsDir();
            if (!dest.exists() && !dest.mkdirs()) {
                cb.onError("无法创建目录：" + dest);
                return;
            }
            File tmp = new File(appContext.getFilesDir(), "tmp");
            //noinspection ResultOfMethodCallIgnored
            tmp.mkdirs();

            long assetSize = assetLength(ASSET_ROOTFS);
            cb.onLog("开始解压运行时（约 " + (assetSize / 1024 / 1024) + " MB 压缩，解压后数 GB）", 0f);

            String expectedSha = readAssetText(ASSET_SHA256);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream raw = new java.security.DigestInputStream(assets().open(ASSET_ROOTFS), digest);
                 InputStream gz = new GZIPInputStream(raw, 1 << 16)) {
                TarGz.extract(gz, dest, assetSize * 3L, (done, total, name) -> {
                    if (total > 0) {
                        cb.onLog(name, Math.min(0.98f, (float) done / (float) total));
                    }
                });
            }
            if (expectedSha != null && !expectedSha.trim().isEmpty()) {
                String actual = toHex(digest.digest());
                if (!actual.equalsIgnoreCase(expectedSha.trim())) {
                    // 校验不过就不留半成品，避免带着损坏的 rootfs 去启动
                    deleteTree(dest);
                    cb.onError("运行时校验和不匹配（安装包可能损坏）。期望 "
                            + expectedSha.trim() + "，实际 " + actual);
                    return;
                }
                cb.onLog("校验和 OK", 0.99f);
            }
            try (FileOutputStream fos = new FileOutputStream(installMarker())) {
                fos.write(("ok " + System.currentTimeMillis()).getBytes(StandardCharsets.UTF_8));
            }
            cb.onLog("解压完成", 1f);
            cb.onReady();
        } catch (Throwable t) {
            Log.w(TAG, "install failed", t);
            cb.onError("解压失败：" + t);
        }
    }

    // ------------------------------------------------------------------ 启动

    /** 启动 proot + DeepTutor（阻塞，请在后台线程调用）。 */
    public static void start(Callback cb) {
        if (!starting.compareAndSet(false, true)) {
            cb.onError("已在启动中");
            return;
        }
        try {
            if (isRunning()) {
                cb.onLog("已在运行", 1f);
                cb.onReady();
                return;
            }
            if (!isExtracted()) {
                cb.onError("运行时尚未解压，请先点「初始化运行时」");
                return;
            }
            String nativeDir = appContext.getApplicationInfo().nativeLibraryDir;
            File proot = new File(nativeDir, "libproot.so");
            if (!proot.isFile()) {
                cb.onError("APK 内缺少 proot 可执行体（libproot.so）");
                return;
            }
            File shim = new File(nativeDir, "libtermuxexec.so");
            File tmp = new File(appContext.getFilesDir(), "tmp");
            File rootfs = rootfsDir();
            // loader 优先用 nativeLibraryDir 里的 libprootloader.so：
            // nativeLibraryDir 里的文件系统是允许 exec 的，rootfs 里不是（Android 10+ W^X）。
            File loader = new File(nativeDir, "libprootloader.so");
            if (!loader.isFile()) {
                loader = new File(appContext.getFilesDir(), "proot/loader");
            }

            List<String> cmd = new ArrayList<>();
            cmd.add(proot.getAbsolutePath());
            cmd.add("--kill-on-exit");
            cmd.add("--link2symlink");
            cmd.add("-0");                                  // 伪装成 root
            cmd.add("-r");
            cmd.add(rootfs.getAbsolutePath());
            cmd.add("-w");
            cmd.add("/root");
            for (String bind : new String[]{"/dev", "/proc", "/sys"}) {
                cmd.add("-b");
                cmd.add(bind);
            }
            cmd.add("-b");
            cmd.add(tmp.getAbsolutePath() + ":/tmp");
            cmd.add("/usr/bin/env");
            cmd.add("HOME=/root");
            cmd.add("PATH=/opt/node/bin:/opt/deeptutor/bin:/usr/local/bin:/usr/bin:/bin");
            cmd.add("LANG=C.UTF-8");
            cmd.add("TERM=xterm-256color");
            cmd.add("/bin/bash");
            cmd.add("/opt/deeptutor/start.sh");

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.directory(appContext.getFilesDir());
            pb.environment().put("TMPDIR", tmp.getAbsolutePath());
            pb.environment().put("PROOT_TMP_DIR", tmp.getAbsolutePath());
            pb.environment().put("PROOT_NO_SECCOMP", "1");     // 部分机型 seccomp 会挡 ptrace
            if (loader.isFile()) {
                pb.environment().put("PROOT_LOADER", loader.getAbsolutePath());
            }
            if (shim.isFile()) {
                pb.environment().put("LD_PRELOAD", shim.getAbsolutePath());
            }
            pb.environment().put("LD_LIBRARY_PATH", ldLibraryPath());

            cb.onLog("启动：" + String.join(" ", cmd), 0f);
            appendLog("准备启动 proot: " + cmd.get(0));
            appendLog("rootfs=" + rootfs.getAbsolutePath() + " 存在=" + rootfs.isDirectory());
            appendLog("prepareLibs: " + prepareLibs().replace("\n", " | "));
            process = pb.start();
            appendLog("进程已创建，等待就绪…");
            pumpLog(process, cb);
            cb.onLog("进程已启动，等待 127.0.0.1:3782 就绪…", 0.6f);

            long deadline = System.currentTimeMillis() + READY_TIMEOUT_MS;
            while (System.currentTimeMillis() < deadline) {
                if (!process.isAlive()) {
                    cb.onError("进程提前退出（退出码 " + process.exitValue() + "），详见日志：" + logFile().getAbsolutePath());
                    return;
                }
                if (probeOnce()) {
                    cb.onLog("服务已就绪", 1f);
                    cb.onReady();
                    return;
                }
                Thread.sleep(1500L);
            }
            cb.onError("等待就绪超时。进程仍在运行，但 3782 没起来，请查看日志");
        } catch (Throwable t) {
            Log.w(TAG, "start failed", t);
            appendLog("启动异常: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            cb.onError("启动失败：" + t);
        } finally {
            starting.set(false);
        }
    }

    /** 停止内置服务。 */
    public static void stop() {
        Process p = process;
        process = null;
        if (p != null) {
            try {
                p.destroy();
                if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
            } catch (Throwable t) {
                Log.w(TAG, "stop failed", t);
            }
        }
    }

    /** 放软链的目录：让 DT_NEEDED 里的 soname（如 libtalloc.so.2）能找到真实文件。 */
    private static File libsDir() {
        File dir = new File(appContext.getFilesDir(), "libs");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    /**
     * 准备动态库搜索路径。
     *
     * libproot.so 依赖 libtalloc.so.2 与 libandroid-shmem.so。Android 只保证把
     * lib*.so 解到 nativeLibraryDir，而 libtalloc 的真实文件名是 libtalloc.so.2.5.0、
     * soname 是 libtalloc.so.2。所以：jniLibs 里以 libtalloc.so 打包，这里再建软链
     * libtalloc.so.2 -> nativeLibraryDir/libtalloc.so。
     */
    static String prepareLibs() {
        StringBuilder sb = new StringBuilder();
        String nativeDir = appContext.getApplicationInfo().nativeLibraryDir;
        File dir = libsDir();
        String[][] links = {
                {"libtalloc.so.2", "libtalloc.so"},
                {"libandroid-shmem.so", "libandroid-shmem.so"},
        };
        for (String[] pair : links) {
            File target = new File(nativeDir, pair[1]);
            if (!target.isFile()) {
                sb.append("缺少 ").append(pair[1]).append("\n");
                continue;
            }
            File link = new File(dir, pair[0]);
            try {
                if (link.exists() || java.nio.file.Files.isSymbolicLink(link.toPath())) {
                    //noinspection ResultOfMethodCallIgnored
                    link.delete();
                }
                java.nio.file.Files.createSymbolicLink(link.toPath(), target.toPath());
            } catch (Throwable t) {
                try {
                    java.nio.file.Files.copy(target.toPath(), link.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    sb.append("软链失败，已复制 ").append(pair[0]).append("\n");
                } catch (Throwable t2) {
                    sb.append("准备 ").append(pair[0]).append(" 失败: ").append(t2).append("\n");
                }
            }
        }
        return sb.toString();
    }

    private static String ldLibraryPath() {
        String nativeDir = appContext.getApplicationInfo().nativeLibraryDir;
        return nativeDir + ":" + libsDir().getAbsolutePath();
    }

    /** 读取日志末尾若干行（App 读自己的私有文件，不需要 root）。 */
    public static String tailLog(int maxLines) {
        File file = logFile();
        if (!file.isFile()) return "";
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            java.util.ArrayDeque<String> lines = new java.util.ArrayDeque<>();
            String line;
            while ((line = reader.readLine()) != null) {
                lines.addLast(line);
                while (lines.size() > maxLines) lines.removeFirst();
            }
            return String.join("\n", lines);
        } catch (Throwable t) {
            return "读取日志失败：" + t;
        }
    }

    /** 把关键节点与错误追加进日志文件（否则启动失败时日志是空的，无法诊断）。 */
    public static void appendLog(String message) {
        try (OutputStreamWriter writer = new OutputStreamWriter(
                new FileOutputStream(logFile(), true), StandardCharsets.UTF_8)) {
            writer.write("[" + new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date()) + "] " + message + "\n");
            writer.flush();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 自检：不依赖前台服务，直接在本进程里核对运行时与环境，并试着执行 proot。
     * 这是唯一能在没有 adb 的手机上确认「到底是 exec 被拦、loader 缺失，还是路径不对」的手段。
     */
    public static String diagnostics() {
        StringBuilder sb = new StringBuilder();
        try {
            File nat = new File(appContext.getApplicationInfo().nativeLibraryDir);
            File files = appContext.getFilesDir();
            sb.append("包内置运行时: ").append(hasBundledRuntime() ? "是" : "否").append('\n');
            sb.append("已解压: ").append(isExtracted() ? "是" : "否").append('\n');
            sb.append("nativeLibraryDir: ").append(nat.getAbsolutePath()).append('\n');

            File proot = new File(nat, "libproot.so");
            sb.append("libproot.so: 存在=").append(proot.isFile())
              .append(" 大小=").append(proot.length())
              .append(" 可执行=").append(proot.canExecute()).append('\n');
            File loader = new File(nat, "libprootloader.so");
            sb.append("libprootloader.so: 存在=").append(loader.isFile())
              .append(" 大小=").append(loader.length()).append('\n');
            File shim = new File(nat, "libtermuxexec.so");
            sb.append("libtermuxexec.so: 存在=").append(shim.isFile())
              .append(" 大小=").append(shim.length()).append('\n');
            sb.append("start.sh: ").append(new File(rootfsDir(), "opt/deeptutor/start.sh").isFile())
              .append('\n');
            sb.append("filesDir 可用空间: ")
              .append(files.getUsableSpace() / 1024 / 1024).append(" MB\n");

            sb.append("\n--- 动态库准备 ---\n");
            String prep = prepareLibs();
            sb.append(prep.isEmpty() ? "软链就绪\n" : prep);
            File libs = libsDir();
            for (File f : libs.listFiles() == null ? new File[0] : libs.listFiles()) {
                sb.append("  libs/").append(f.getName());
                try {
                    sb.append(" -> ").append(java.nio.file.Files.readSymbolicLink(f.toPath()));
                } catch (Throwable ignored) {
                }
                sb.append('\n');
            }
            sb.append("LD_LIBRARY_PATH=").append(ldLibraryPath()).append('\n');

            sb.append("\n--- nativeLibraryDir 内容 ---\n");
            File[] natFiles = nat.listFiles();
            if (natFiles != null) {
                for (File f : natFiles) {
                    sb.append("  ").append(f.getName()).append(" (").append(f.length()).append(" B)\n");
                }
            }

            sb.append("\n--- 试执行 proot --version ---\n");
            if (!proot.isFile()) {
                sb.append("跳过：proot 文件不存在\n");
            } else {
                ProcessBuilder pb = new ProcessBuilder(proot.getAbsolutePath(), "--version");
                pb.redirectErrorStream(true);
                pb.environment().put("LD_LIBRARY_PATH", ldLibraryPath());
                pb.environment().put("PROOT_LOADER", loader.isFile() ? loader.getAbsolutePath() : "");
                pb.environment().put("PROOT_TMP_DIR", new File(files, "tmp").getAbsolutePath());
                pb.environment().put("PROOT_NO_SECCOMP", "1");
                try {
                    Process p = pb.start();
                    StringBuilder out = new StringBuilder();
                    try (BufferedReader r = new BufferedReader(
                            new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                        String l;
                        int n = 0;
                        long deadline = System.currentTimeMillis() + 6000;
                        while ((l = r.readLine()) != null && n++ < 20
                                && System.currentTimeMillis() < deadline) {
                            out.append(l).append('\n');
                        }
                    }
                    boolean finished = p.waitFor(6, java.util.concurrent.TimeUnit.SECONDS);
                    sb.append("退出码: ").append(finished ? String.valueOf(p.exitValue()) : "未结束(超时)")
                      .append('\n');
                    sb.append("输出:\n").append(out.length() == 0 ? "(空)\n" : out.toString());
                } catch (Throwable t) {
                    sb.append("启动失败: ").append(t.getClass().getSimpleName())
                      .append(": ").append(t.getMessage()).append('\n');
                }
            }
            appendLog("=== 自检 ===\n" + sb);
        } catch (Throwable t) {
            sb.append("\n自检本身出错: ").append(t);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ 内部

    private static void pumpLog(Process p, Callback cb) {
        Thread t = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
                 OutputStreamWriter log = new OutputStreamWriter(
                         new FileOutputStream(logFile(), true), StandardCharsets.UTF_8)) {
                String line;
                int n = 0;
                while ((line = reader.readLine()) != null) {
                    log.write(line);
                    log.write('\n');
                    if (++n % 20 == 0) log.flush();
                    if (n <= 400) cb.onLog(line, -1f);
                }
                log.flush();
            } catch (Throwable ignored) {
            }
        }, "embedded-log");
        t.setDaemon(true);
        t.start();
    }

    private static boolean probeOnce() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(READY_URL).openConnection();
            conn.setConnectTimeout(2000);
            conn.setReadTimeout(3000);
            conn.setRequestMethod("GET");
            int code = conn.getResponseCode();
            return code >= 200 && code < 400;
        } catch (Throwable t) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static long assetLength(String name) {
        try (InputStream in = assets().open(name)) {
            return in.available();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String readAssetText(String name) {
        try (InputStream in = assets().open(name)) {
            byte[] buf = new byte[256];
            int n = in.read(buf);
            return n > 0 ? new String(buf, 0, n, StandardCharsets.UTF_8) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 供 Service/Activity 共享的启动入口：解压 + 启动。 */
    public static void ensureInstalledAndStart(Callback cb) {
        install(new Callback() {
            @Override public void onLog(String line, float progress) { cb.onLog(line, progress); }
            @Override public void onError(String message) { cb.onError(message); }
            @Override public void onReady() { start(cb); }
        });
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteTree(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}

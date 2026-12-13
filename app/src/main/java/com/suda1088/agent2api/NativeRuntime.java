package com.suda1088.agent2api;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 原生二进制的安装与运行。
 *
 * 二进制以 lib*.so 形态放在 APK 的 jniLibs/arm64-v8a/ 里
 * （见 scripts/stage-assets.sh），安装时由系统解压到 nativeLibraryDir
 * 并带 0755，运行时直接从那里拉起。
 *
 * 为什么不用 assets + filesDir：Android 10+ 禁止从 filesDir 这类可写
 * 目录 exec（W^X，error=13 Permission denied），chmod +x 也救不了；
 * 只有安装器解压到 nativeLibraryDir 的文件才能 exec。
 * 上游界面仍走 assets：首次启动解压到 filesDir/ui，网关自己托管。
 */
public final class NativeRuntime {

    public static final String SERVER_BIN = "agent2api-server";
    public static final String CLOUDFLARED_BIN = "cloudflared";

    private NativeRuntime() {
    }

    /** 安装器从 jniLibs 解压出来的网关二进制（nativeLibraryDir，0755，可执行）。 */
    public static File serverBin(Context context) {
        return new File(context.getApplicationInfo().nativeLibraryDir, "lib" + SERVER_BIN + ".so");
    }

    /** 安装器从 jniLibs 解压出来的 cloudflared（可选，未内置时文件不存在）。 */
    public static File cloudflaredBin(Context context) {
        return new File(context.getApplicationInfo().nativeLibraryDir, "lib" + CLOUDFLARED_BIN + ".so");
    }

    public static File uiDir(Context context) {
        return new File(context.getFilesDir(), "ui");
    }

    public static File homeDir(Context context) {
        return new File(context.getFilesDir(), "agent2api");
    }

    public static File logFile(Context context) {
        File logs = new File(homeDir(context), "logs");
        if (!logs.exists()) {
            logs.mkdirs();
        }
        return new File(logs, "server.log");
    }

    /**
     * 首次运行（或 APK 升级后界面变化）时解压上游界面到 filesDir/ui。
     *
     * 版本戳放在 filesDir/.assets-version：与 versionName 不同才重解压，
     * 避免每次启动都复制整份 ui/。二进制不走这里——它在安装时已由
     * 系统解压到 nativeLibraryDir，见 serverBin()/cloudflaredBin()。
     */
    public static synchronized void ensureAssets(Context context) throws IOException {
        String version = BuildConfig.VERSION_NAME;
        File stamp = new File(context.getFilesDir(), ".assets-version");
        String current = "";
        if (stamp.exists()) {
            current = readText(stamp).trim();
        }
        if (version.equals(current) && new File(uiDir(context), "index.html").exists()) {
            return;
        }

        copyAssetTree(context, "ui", uiDir(context));
        if (!new File(uiDir(context), "index.html").isFile()) {
            throw new IOException("安装包缺少管理面板资源 ui/index.html");
        }
        writeText(stamp, version);
    }

    /** 拉起网关进程；返回的 Process 由调用方持有以便停止。 */
    public static Process startServer(Context context) throws IOException {
        File bin = serverBin(context);
        if (!bin.exists()) {
            throw new IOException("未找到网关二进制（仅支持 arm64-v8a 设备），请重装 APK");
        }
        if (!bin.canExecute()) {
            throw new IOException("网关二进制不可执行：" + bin.getAbsolutePath());
        }
        File home = homeDir(context);
        File ui = uiDir(context);
        home.mkdirs();

        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(home);
        pb.redirectErrorStream(true);

        Map<String, String> env = pb.environment();
        env.clear();
        env.put("PATH", "/system/bin:/system/xbin");
        env.put("HOME", home.getAbsolutePath());
        env.put("TMPDIR", context.getCacheDir().getAbsolutePath());
        // Android 上 bionic 的时区数据库在 /system/usr/share/zoneinfo
        env.put("TZ", java.util.TimeZone.getDefault().getID());

        env.put("AGENT2API_PROXY_HOME", home.getAbsolutePath());
        env.put("AGENT2API_UI_DIR", ui.getAbsolutePath());
        env.put("AGENT2API_HOST", Config.bindHost(context));
        env.put("AGENT2API_PROXY_PORT", String.valueOf(Config.PORT));
        env.put("AGENT2API_LOG_FILE", logFile(context).getAbsolutePath());
        // 面板更新走 APK 自身，关掉进程内自更新（它只会去拉官方的 glibc 包）
        env.put("AGENT2API_SELF_UPDATE", "0");
        // 手机上没有 ali 验证码组件的可靠加载路径，关掉以免登录页卡住
        env.put("AGENT2API_CAPTCHA_ENABLED", "0");

        Process process = pb.start();
        pumpLogs(context, process);
        return process;
    }

    /** 把子进程 stdout/stderr 追加进 server.log，供诊断页查看。 */
    private static void pumpLogs(Context context, Process process) {
        final File log = logFile(context);
        Thread t = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                try (OutputStream out = new FileOutputStream(log, true)) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        out.write((DiagnosticText.redact(line) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                }
            } catch (IOException ignored) {
            }
        }, "a2a-log-pump");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 往 server.log 追加一行 App 侧事件（网关进程退出等网关自己写不出来的事）。
     * 原生崩溃（SIGSEGV/SIGABRT）时子进程来不及写任何日志，这一行业是唯一证据。
     */
    public static void appendLogLine(Context context, String line) {
        File log = logFile(context);
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            new Thread(() -> appendLogLine(context.getApplicationContext(), line), "a2a-event-log").start();
            return;
        }
        try (OutputStream out = new FileOutputStream(log, true)) {
            String time = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date());
            out.write((time + " " + DiagnosticText.redact(line) + "\n").getBytes("UTF-8"));
        } catch (IOException ignored) {
        }
    }

    /** Probe only while this generation and this exact child are still alive. Worker only. */
    public static boolean waitHealthy(Process child, long timeoutMs,
                                      java.util.concurrent.Callable<Boolean> current) {
        long deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            try {
                if (!current.call() || !isAlive(child)) return false;
                if (probeHealth(1200)) return current.call() && isAlive(child);
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            } catch (Exception e) { return false; }
        }
        return false;
    }

    /** Compatibility overload for non-service callers. Worker only. */
    public static boolean waitHealthy(long timeoutMs) {
        long end = android.os.SystemClock.elapsedRealtime() + timeoutMs;
        while (android.os.SystemClock.elapsedRealtime() < end) {
            if (probeHealth(1200)) return true;
            try { Thread.sleep(300); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        }
        return false;
    }
    public static boolean isAlive(Process child) {
        if (child == null) return false;
        try { child.exitValue(); return false; }
        catch (IllegalThreadStateException alive) { return true; }
    }
    /** Cancellable worker-side wait; cancellation is observed within one polling interval. */
    public static int waitForExit(Process child, java.util.concurrent.Callable<Boolean> current)
            throws InterruptedException {
        while (isAlive(child)) {
            try { if (!current.call()) return -1; }
            catch (Exception e) { return -1; }
            Thread.sleep(100);
        }
        return exitCode(child);
    }

    public static int exitCode(Process child) {
        try { return child.exitValue(); }
        catch (IllegalThreadStateException alive) { return -1; }
    }
    public static void killAsync(Process child) {
        if (child == null) return;
        Thread thread = new Thread(() -> killQuietly(child), "a2a-reap");
        thread.setDaemon(true);
        thread.start();
    }

    public static boolean probeHealth(int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("http://127.0.0.1:" + Config.PORT + "/health").openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestMethod("GET");
            return conn.getResponseCode() == 200;
        } catch (IOException e) {
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    public static void killQuietly(Process process) {
        if (process == null) {
            return;
        }
        // Defensively keep all future call sites off the Android main looper too.
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            killAsync(process);
            return;
        }
        try {
            process.destroy();
            long deadline = android.os.SystemClock.elapsedRealtime() + 8000;
            while (isAlive(process) && android.os.SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(100);
            if (isAlive(process) && android.os.Build.VERSION.SDK_INT >= 26) {
                process.destroyForcibly();
                long reapDeadline = android.os.SystemClock.elapsedRealtime() + 2000;
                while (isAlive(process) && android.os.SystemClock.elapsedRealtime() < reapDeadline)
                    Thread.sleep(50);
            }
        } catch (InterruptedException e) {
            if (android.os.Build.VERSION.SDK_INT >= 26) process.destroyForcibly();
            else process.destroy();
            Thread.currentThread().interrupt();
        } catch (RuntimeException ignored) { /* Already gone or OS denied signal. */ }
    }

    private static void copyAsset(Context context, String assetPath, File target, boolean executable) throws IOException {
        target.getParentFile().mkdirs();
        File tmp = new File(target.getAbsolutePath() + ".tmp");
        try (InputStream in = context.getAssets().open(assetPath);
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
        if (target.exists() && !target.delete()) {
            throw new IOException("无法覆盖 " + target.getName());
        }
        if (!tmp.renameTo(target)) {
            throw new IOException("无法落盘 " + target.getName());
        }
        if (executable) {
            target.setExecutable(true, false);
            target.setReadable(true, false);
        }
    }

    private static void copyAssetTree(Context context, String assetDir, File targetDir) throws IOException {
        String[] items = context.getAssets().list(assetDir);
        if (items == null) {
            return;
        }
        targetDir.mkdirs();
        for (String item : items) {
            String childAsset = assetDir + "/" + item;
            File childTarget = new File(targetDir, item);
            String[] grand = context.getAssets().list(childAsset);
            if (grand != null && grand.length > 0) {
                copyAssetTree(context, childAsset, childTarget);
            } else {
                copyAsset(context, childAsset, childTarget, false);
            }
        }
    }

    private static String readText(File file) throws IOException {
        try (InputStream in = new java.io.FileInputStream(file)) {
            byte[] buf = new byte[(int) file.length()];
            int off = 0;
            int n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) {
                off += n;
            }
            return new String(buf, 0, off, "UTF-8");
        }
    }

    private static void writeText(File file, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes("UTF-8"));
        }
    }
}

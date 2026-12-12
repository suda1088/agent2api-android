package com.suda1088.agent2api;

import android.content.Context;
import android.os.Build;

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
import java.util.concurrent.TimeUnit;

/**
 * 原生二进制的安装与运行。
 *
 * APK 里把 bionic 交叉编译好的 agent2api-server 以未压缩形式放在
 * assets/native/arm64-v8a/agent2api-server（见 scripts/stage-assets.sh）。
 * 首次启动解压到 filesDir/bin，chmod 0755，之后直接 ProcessBuilder 拉起。
 *
 * 为什么不用 jniLibs：lib*.so 会被 PackageManager 当作可执行文件解压到
 * nativeLibraryDir 并带 0755，但文件名必须是 lib 前缀且系统会尝试 dlopen 校验；
 * 放 assets 走纯 exec 路径更可控，也方便放 cloudflared 这类独立二进制。
 */
public final class NativeRuntime {

    public static final String SERVER_BIN = "agent2api-server";
    public static final String CLOUDFLARED_BIN = "cloudflared";

    /** 与 assets 里二进制目录一致。目前只发 arm64-v8a。 */
    private static String abi() {
        for (String candidate : Build.SUPPORTED_ABIS) {
            if ("arm64-v8a".equals(candidate) || "x86_64".equals(candidate)) {
                return candidate;
            }
        }
        return "arm64-v8a";
    }

    private NativeRuntime() {
    }

    public static File binDir(Context context) {
        return new File(context.getFilesDir(), "bin");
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
     * 首次运行（或 APK 升级后二进制变化）时解压二进制与界面。
     *
     * 版本戳放在 filesDir/.assets-version：与 versionName 不同才重解压，
     * 避免每次启动都复制 30MB 的二进制与整份 ui/。
     */
    public static synchronized void ensureAssets(Context context) throws IOException {
        String version = BuildConfig.VERSION_NAME;
        File stamp = new File(context.getFilesDir(), ".assets-version");
        String current = "";
        if (stamp.exists()) {
            current = readText(stamp).trim();
        }
        if (version.equals(current) && new File(binDir(context), SERVER_BIN).exists()) {
            return;
        }

        binDir(context).mkdirs();
        homeDir(context).mkdirs();

        copyAsset(context, "native/" + abi() + "/" + SERVER_BIN, new File(binDir(context), SERVER_BIN), true);
        copyAssetTree(context, "ui", uiDir(context));

        // cloudflared 可选：没有就不算失败，公网隧道入口会提示不支持
        try {
            copyAsset(context, "native/" + abi() + "/" + CLOUDFLARED_BIN,
                    new File(binDir(context), CLOUDFLARED_BIN), true);
        } catch (IOException ignored) {
        }

        writeText(stamp, version);
    }

    /** 拉起网关进程；返回的 Process 由调用方持有以便停止。 */
    public static Process startServer(Context context) throws IOException {
        File bin = new File(binDir(context), SERVER_BIN);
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
                        out.write((line + "\n").getBytes());
                    }
                }
            } catch (IOException ignored) {
            }
        }, "a2a-log-pump");
        t.setDaemon(true);
        t.start();
    }

    /** 等 /health 就绪；超时返回 false。 */
    public static boolean waitHealthy(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (probeHealth(1200)) {
                return true;
            }
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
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
        process.destroy();
        try {
            if (!process.waitFor(8, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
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

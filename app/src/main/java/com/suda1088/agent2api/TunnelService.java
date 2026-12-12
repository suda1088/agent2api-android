package com.suda1088.agent2api;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 公网暴露服务：把本机 3065 通过 Cloudflare Tunnel 映射到公网。
 *
 * 两种模式：
 *   quick —— `cloudflared tunnel --url http://127.0.0.1:3065`，免账号，随机
 *            *.trycloudflare.com 地址，进程重启即换地址。适合临时演示。
 *   token —— 用户在 Cloudflare Zero Trust 里自建命名隧道，把 token 填进 App，
 *            地址固定。适合长期使用。
 *
 * 为什么选 cloudflared 而不是 ngrok / frp：
 *   · 静态链接的 Go 二进制，直接 exec，无需 root；
 *   · quick 隧道免注册，开箱可用；
 *   · 命名隧道走出站连接，手机不需要公网 IP、不需要开路由器端口。
 *
 * ⚠️ 安全：公网暴露的是完整面板，必须先在面板里设好管理员账号与强密码，
 * 并建议在 Cloudflare Access 上给命名隧道加一道身份验证。
 */
public class TunnelService extends Service {

    public static final String ACTION_STOP = "com.suda1088.agent2api.STOP_TUNNEL";
    static final String CHANNEL_TUNNEL = "tunnel";
    static final int NOTIF_TUNNEL = 1002;

    private static final Pattern QUICK_URL =
            Pattern.compile("https://[a-z0-9-]+\\.trycloudflare\\.com");

    private static volatile boolean running = false;
    private static volatile String publicUrl = "";
    private static volatile String lastError = "";

    private Process process;
    private final Object processLock = new Object();
    private volatile boolean explicitlyStopped = false;
    private volatile int generation = 0;

    private static final long[] RETRY_DELAYS_MS = {2000L, 5000L, 15000L, 30000L};
    private int retryCount = 0;
    private final android.os.Handler handler = new android.os.Handler();
    private final Runnable retryRunnable = () -> {
        if (!explicitlyStopped && Config.tunnelWanted(this) && process == null) {
            spawn();
        }
    };

    public static boolean isRunning() {
        return running;
    }

    public static String publicUrl() {
        return publicUrl;
    }

    public static String lastError() {
        return lastError;
    }

    public static void start(Context context) {
        Config.setTunnelWanted(context, true);
        Intent intent = new Intent(context, TunnelService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void stop(Context context) {
        Config.setTunnelWanted(context, false);
        context.startService(new Intent(context, TunnelService.class).setAction(ACTION_STOP));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            explicitlyStopped = true;
            Config.setTunnelWanted(this, false);
            retryCount = 0;
            handler.removeCallbacks(retryRunnable);
            Process child;
            synchronized (processLock) {
                generation++;
                child = process;
                process = null;
            }
            if (child != null) {
                child.destroy();
                new Thread(() -> NativeRuntime.killQuietly(child), "a2a-tunnel-stop").start();
            }
            running = false;
            publicUrl = "";
            lastError = "";
            notifyDone();
            stopForeground(true);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (intent == null) {
            if (!Config.shouldRun(this) || "off".equals(Config.tunnelMode(this))
                    || !Config.tunnelWanted(this)) {
                stopSelf(startId);
                return START_NOT_STICKY;
            }
            running = false;
            process = null;
        } else {
            Config.setTunnelWanted(this, true);
        }
        startForeground(NOTIF_TUNNEL, buildNotification("正在建立公网隧道…"));
        if (process == null) {
            spawn();
        }
        return START_STICKY;
    }

    private void spawn() {
        File bin = new File(NativeRuntime.binDir(this), NativeRuntime.CLOUDFLARED_BIN);
        if (!bin.exists()) {
            lastError = "未找到 cloudflared，本构建未内置公网组件";
            Config.setTunnelWanted(this, false);
            notifyDone();
            stopSelf();
            return;
        }

        String mode = Config.tunnelMode(this);
        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());
        cmd.add("tunnel");
        cmd.add("--no-autoupdate");
        if ("token".equals(mode)) {
            String token = Config.tunnelToken(this);
            if (token == null || token.trim().isEmpty()) {
                lastError = "命名隧道需要先填 token";
                Config.setTunnelWanted(this, false);
                notifyDone();
                stopSelf();
                return;
            }
            // 命名隧道使用 Zero Trust 中配置的 Public Hostname 和服务目标；
            // `--url` 只属于 quick tunnel，不能与 `run --token` 混用。
            cmd.add("run");
            cmd.add("--token");
            cmd.add(token.trim());
        } else {
            cmd.add("--url");
            cmd.add("http://127.0.0.1:" + Config.PORT);
        }

        final Process child;
        final int runGeneration;
        try {
            synchronized (processLock) {
                if (process != null || explicitlyStopped) return;
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.directory(NativeRuntime.homeDir(this));
                pb.environment().put("HOME", getFilesDir().getAbsolutePath());
                pb.environment().put("TMPDIR", getCacheDir().getAbsolutePath());
                pb.environment().put("PATH", "/system/bin:/system/xbin");
                pb.redirectErrorStream(true);
                process = pb.start();
                child = process;
                runGeneration = ++generation;
            }
        } catch (IOException e) {
            lastError = "拉起 cloudflared 失败：" + e.getMessage();
            running = false;
            Config.setTunnelWanted(this, false);
            notifyDone();
            stopForeground(true);
            stopSelf();
            return;
        }
        running = true;
        lastError = "";
        if ("quick".equals(mode)) publicUrl = "";
        new Thread(() -> {
            File log = new File(NativeRuntime.homeDir(this), "logs/tunnel.log");
            File parent = log.getParentFile();
            if (parent != null) parent.mkdirs();
            rotateTunnelLog(log);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(child.getInputStream()));
                 java.io.BufferedWriter writer = new java.io.BufferedWriter(new java.io.FileWriter(log, true))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    writer.write(line);
                    writer.newLine();
                    writer.flush();
                    Matcher m = QUICK_URL.matcher(line);
                    if (m.find()) {
                        publicUrl = m.group();
                        Config.setLastTunnelUrl(this, publicUrl);
                        notifyDone();
                    }
                }
            } catch (IOException e) {
                lastError = "读取隧道日志失败：" + e.getMessage();
            }
            finishChild(child, runGeneration);
        }, "a2a-tunnel").start();
    }

    private static void rotateTunnelLog(File log) {
        final long maxBytes = 1024L * 1024L;
        if (!log.exists() || log.length() < maxBytes) return;
        File old = new File(log.getParentFile(), "tunnel.log.1");
        if (old.exists()) old.delete();
        if (!log.renameTo(old)) {
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(log, false)) {
                out.write("[log rotated]\n".getBytes());
            } catch (IOException ignored) { }
        }
    }

    private void finishChild(Process child, int runGeneration) {
        synchronized (processLock) {
            if (generation != runGeneration || process != child) return;
            process = null;
        }
        running = false;
        if (explicitlyStopped) return;
        if (lastError.isEmpty()) lastError = "隧道已断开（退出码 " + safeExitCode(child) + "）";
        if (Config.tunnelWanted(this) && retryCount < RETRY_DELAYS_MS.length) {
            long delay = RETRY_DELAYS_MS[retryCount++];
            notifyDone();
            handler.postDelayed(retryRunnable, delay);
            return;
        }
        Config.setTunnelWanted(this, false);
        notifyDone();
        stopForeground(true);
        stopSelf();
    }

    private static int safeExitCode(Process child) {
        try {
            return child.exitValue();
        } catch (IllegalThreadStateException stillRunning) {
            return -1;
        }
    }

    private void notifyDone() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_TUNNEL, buildNotification(publicUrl.isEmpty() ? (lastError.isEmpty() ? "隧道已停止" : lastError) : "公网地址：" + publicUrl));
        }
        Intent intent = new Intent(MainActivity.ACTION_STATE);
        intent.setPackage(getPackageName());
        sendBroadcast(intent);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_TUNNEL,
                        getString(R.string.app_name) + " 公网隧道",
                        NotificationManager.IMPORTANCE_LOW);
                channel.setShowBadge(false);
                nm.createNotificationChannel(channel);
            }
        }
    }

    @Override
    public void onDestroy() {
        explicitlyStopped = true;
        handler.removeCallbacks(retryRunnable);
        Process child;
        synchronized (processLock) {
            generation++;
            child = process;
            process = null;
        }
        running = false;
        if (child != null) {
            child.destroy();
            new Thread(() -> NativeRuntime.killQuietly(child), "a2a-tunnel-destroy").start();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification buildNotification(String text) {
        int piFlag = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlag |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent content = PendingIntent.getActivity(
                this, 2, new Intent(this, MainActivity.class), piFlag);

        PendingIntent stop = PendingIntent.getService(this, 3,
                new Intent(this, TunnelService.class).setAction(ACTION_STOP), piFlag);
        return new NotificationCompat.Builder(this, CHANNEL_TUNNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Agent2API 公网隧道")
                .setContentText(text)
                .setContentIntent(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(0, "停止隧道", stop)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }
}

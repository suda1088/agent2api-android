package com.suda1088.agent2api;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.IBinder;
import androidx.core.app.NotificationCompat;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Tunnel is ready only after a registered connector, not merely after exec(). */
public class TunnelService extends Service {
    public static final String ACTION_RESTART = "com.suda1088.agent2api.RESTART_TUNNEL";
    public static final String ACTION_STOP = "com.suda1088.agent2api.STOP_TUNNEL";
    static final String CHANNEL_TUNNEL = "tunnel";
    static final int NOTIF_TUNNEL = 1002;
    private static final String BREAKER = "tunnel_circuit_open";
    private static final String REQUEST = "tunnel_request";
    private static final AtomicLong requests = new AtomicLong();
    private static final Pattern QUICK_URL = Pattern.compile("https://[a-z0-9-]+\\.trycloudflare\\.com");
    private static volatile boolean running;
    private static volatile String publicUrl = "";
    private static volatile String lastError = "";
    private static volatile String state = "stopped";
    private final Handler main = new Handler(Looper.getMainLooper());
    // One process-wide serial lane also orders teardown across Service instances.
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static volatile Process previousChild;
    private final RunGeneration lifetime = new RunGeneration();
    private final RetryBudget retry = new RetryBudget();
    private volatile Process process;
    private boolean busy;
    private static volatile TunnelService instance;
    private boolean destroyed;
    private TunnelConnectionState connections;

    public static boolean isRunning() { return running; }
    public static String publicUrl() { return publicUrl; }
    public static String lastError() { return lastError; }
    /** stopped / starting / running / retrying / error */
    public static String state() { return state; }

    public static void start(Context context) {
        Config.setTunnelWanted(context, true);
        Config.prefs(context).edit().putBoolean(BREAKER, false).apply();
        launch(context, false);
    }
    /** Apply changed mode/token to a new child without a timed stop/start race. */
    public static void restart(Context context) {
        if (instance != null) instance.requestCancel();
        Config.setTunnelWanted(context, true);
        Config.prefs(context).edit().putBoolean(BREAKER, false).apply();
        launch(context, true);
    }
    static void resumeIfWanted(Context context) { launch(context, false); }
    private static void launch(Context context, boolean restart) {
        if (!Config.tunnelWanted(context) || "off".equals(Config.tunnelMode(context))) return;
        if (!GatewayService.isRunning()) {
            state = "starting";
            lastError = "等待网关就绪后建立隧道";
            signal(context);
            return;
        }
        if (Config.prefs(context).getBoolean(BREAKER, false)) return;
        if (restart || !running) { state = "starting"; lastError = ""; }
        Intent intent = new Intent(context, TunnelService.class)
                .setAction(restart ? ACTION_RESTART : "com.suda1088.agent2api.START_TUNNEL")
                .putExtra(REQUEST, requests.incrementAndGet());
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent);
            else context.startService(intent);
        } catch (RuntimeException e) {
            lastError = "系统拒绝启动隧道：" + e.getClass().getSimpleName() + "；请在应用前台重试";
            state = "error";
            signal(context);
        }
    }
    public static void stop(Context context) {
        Config.setTunnelWanted(context, false);
        state = "stopped";
        lastError = "";
        pause(context);
    }
    /** Lifecycle cleanup must not start a stopped service or erase the user's intent. */
    static void pause(Context context) {
        requests.incrementAndGet();
        TunnelService service = instance;
        if (service != null) service.requestCancel();
        try { context.stopService(new Intent(context, TunnelService.class)); }
        catch (RuntimeException e) {
            lastError = "系统拒绝停止隧道：" + e.getClass().getSimpleName();
            signal(context);
        }
    }
    @Override public void onCreate() { super.onCreate(); instance = this; createChannel(); }
    private boolean wanted() {
        return Config.shouldRun(this) && Config.tunnelWanted(this)
                && !"off".equals(Config.tunnelMode(this)) && GatewayService.isRunning();
    }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // A stale startForegroundService request still carries a promotion deadline.
        try { startForeground(NOTIF_TUNNEL, buildNotification("正在建立公网连接…")); }
        catch (RuntimeException e) {
            lastError = "无法进入隧道前台服务：" + e.getClass().getSimpleName();
            state = "error";
            Config.prefs(this).edit().putBoolean(BREAKER, true).apply();
            notifyDone();
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Config.setTunnelWanted(this, false);
            state = "stopped";
            requests.incrementAndGet();
            cancelRuntime();
            lastError = "";
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (intent != null && intent.hasExtra(REQUEST)
                && intent.getLongExtra(REQUEST, -1) != requests.get()) {
            if (!wanted()) stopSelf(startId);
            return wanted() ? START_STICKY : START_NOT_STICKY;
        }
        if (!wanted() || Config.prefs(this).getBoolean(BREAKER, false)) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_RESTART.equals(intent.getAction())) {
            cancelRuntime();
            state = "starting";
            lastError = "";
        }
        if (!busy) { retry.reset(); spawn(); }
        return START_STICKY;
    }
    private boolean current(long generation) { return lifetime.isCurrent(generation) && wanted(); }
    private void spawn() {
        if (destroyed || !wanted()) return;
        busy = true;
        running = false;
        publicUrl = "";
        state = "starting";
        long generation = lifetime.begin();
        connections = new TunnelConnectionState();
        notifyDone();
        worker.execute(() -> runChild(generation));
    }
    private void runChild(long generation) {
        Process child = null;
        String failure = null;
        try {
            if (!current(generation)) return;
            File bin = NativeRuntime.cloudflaredBin(this);
            if (!bin.exists() || !bin.canExecute()) throw new IOException("未找到可执行 cloudflared，本构建可能未内置公网组件");
            List<String> cmd = new ArrayList<>();
            cmd.add(bin.getAbsolutePath());
            cmd.add("tunnel"); cmd.add("--no-autoupdate");
            // Explicit HTTP2 avoids mobile networks that block outbound QUIC.
            cmd.add("--protocol"); cmd.add("http2");
            if ("token".equals(Config.tunnelMode(this))) {
                String token = Config.tunnelToken(this).trim();
                if (token.isEmpty()) throw new IOException("命名隧道需要先填写 token");
                cmd.add("run"); cmd.add("--token"); cmd.add(token);
            } else {
                cmd.add("--url"); cmd.add("http://127.0.0.1:" + Config.PORT);
            }
            File home = NativeRuntime.homeDir(this); home.mkdirs();
            ProcessBuilder pb = new ProcessBuilder(cmd).directory(home).redirectErrorStream(true);
            pb.environment().clear();
            pb.environment().put("HOME", getFilesDir().getAbsolutePath());
            pb.environment().put("TMPDIR", getCacheDir().getAbsolutePath());
            pb.environment().put("PATH", "/system/bin:/system/xbin");
            if (previousChild != null) {
                NativeRuntime.killQuietly(previousChild);
                if (NativeRuntime.isAlive(previousChild)) throw new IOException("旧隧道尚未退出，禁止重叠启动");
            }
            if (!current(generation)) return;
            final Process ownedChild = pb.start();
            previousChild = ownedChild;
            child = ownedChild;
            process = ownedChild;
            if (!current(generation)) return;
            // A live-but-unconnected process must not sit in 'connecting' indefinitely.
            scheduleConnectionDeadline(generation, ownedChild);
            File log = new File(home, "logs/tunnel.log");
            File parent = log.getParentFile(); if (parent != null) parent.mkdirs();
            rotateTunnelLog(log);
            // Log IO failure is diagnosed as a failed attempt, not mistaken for successful exec.
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(ownedChild.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(new FileWriter(log, true))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String safeLine = DiagnosticText.redact(line);
                    String token = Config.tunnelToken(this);
                    if (token != null && !token.isEmpty()) safeLine = safeLine.replace(token, "[REDACTED]");
                    writer.write(safeLine); writer.newLine(); writer.flush();
                    if (!current(generation)) break;
                    String event = line;
                    main.post(() -> onLog(generation, ownedChild, event));
                }
            }
            if (current(generation)) failure = RetryBudget.exitDescription(NativeRuntime.waitForExit(ownedChild, () -> current(generation)));
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (Exception e) {
            // Do not log ProcessBuilder arguments: named tunnel token is sensitive.
            failure = "隧道启动/日志失败：" + e.getClass().getSimpleName();
        } finally {
            NativeRuntime.killQuietly(child);
            if (previousChild == child && !NativeRuntime.isAlive(child)) previousChild = null;
            if (failure != null && current(generation)) {
                String message = failure;
                NativeRuntime.appendLogLine(this, "[Tunnel] " + message);
                main.post(() -> failed(generation, message));
            }
        }
    }
    private void onLog(long generation, Process child, String line) {
        if (!current(generation) || process != child || !NativeRuntime.isAlive(child)) return;
        Matcher matcher = QUICK_URL.matcher(line);
        if (matcher.find()) {
            publicUrl = matcher.group();
            Config.setLastTunnelUrl(this, publicUrl);
        }
        boolean wasReady = running;
        running = connections.accept(line);
        if (running) { state = "running"; lastError = ""; }
        else if (wasReady) {
            state = "starting";
            lastError = "隧道连接断开，正在重连";
            scheduleConnectionDeadline(generation, child);
        }
        notifyDone();
    }
    private void scheduleConnectionDeadline(long generation, Process child) {
        main.postDelayed(() -> {
            if (current(generation) && process == child && !running) {
                lastError = "隧道 45 秒内未建立/恢复连接";
                state = "retrying";
                running = false;
                notifyDone();
                NativeRuntime.killAsync(child);
            }
        }, 45000);
    }
    private void failed(long generation, String message) {
        if (!current(generation)) return;
        process = null;
        running = false;
        publicUrl = "";
        long delay = retry.nextDelay();
        if (delay < 0) {
            busy = false;
            state = "error";
            lastError = message + "；自动恢复已达 4 次上限，请检查网络/凭据后手动重试";
            Config.prefs(this).edit().putBoolean(BREAKER, true).apply();
            notifyDone();
            stopForeground(true);
            stopSelf();
        } else {
            state = "retrying";
            lastError = message + "；" + delay / 1000 + " 秒后重试（" + retry.used() + "/4）";
            notifyDone();
            main.postDelayed(() -> { if (current(generation)) spawn(); }, delay);
        }
    }
    private static void rotateTunnelLog(File log) {
        if (!log.exists() || log.length() < 1024L * 1024L) return;
        File old = new File(log.getParentFile(), "tunnel.log.1");
        if ((!old.exists() || old.delete()) && log.renameTo(old)) return;
        // Never truncate an active unrelated process log as a rotation fallback.
    }
    private static void signal(Context context) {
        context.sendBroadcast(new Intent(MainActivity.ACTION_STATE).setPackage(context.getPackageName()));
    }
    private void notifyDone() {
        signal(this);
        String text = running ? (publicUrl.isEmpty() ? "固定隧道已连接；域名以 Cloudflare 配置为准" : "已连接：" + publicUrl)
                : (lastError.isEmpty() ? "正在建立公网连接…" : lastError);
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_TUNNEL, buildNotification(text));
        } catch (RuntimeException ignored) { }
    }
    private void requestCancel() {
        lifetime.cancel();
        if (Looper.myLooper() == Looper.getMainLooper()) cancelRuntime();
        else main.post(this::cancelRuntime);
    }
    private void cancelRuntime() {
        lifetime.cancel();
        main.removeCallbacksAndMessages(null);
        Process child = process;
        process = null;
        NativeRuntime.killAsync(child);
        busy = false;
        running = false;
        publicUrl = "";
        if (!"error".equals(state)) { state = "stopped"; lastError = ""; }
        signal(this);
    }
    @Override public void onDestroy() {
        destroyed = true;
        if (instance == this) instance = null;
        cancelRuntime();
        // Do not interrupt/replace the serial lane: the next Service must await old-child reaping.
        stopForeground(true);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }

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

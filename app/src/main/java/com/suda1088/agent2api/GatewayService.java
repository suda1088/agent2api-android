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
import android.os.PowerManager;
import androidx.core.app.NotificationCompat;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** Main-looper state machine; extraction, probes and waitFor run off the UI thread. */
public class GatewayService extends Service {
    public static final String ACTION_START = "com.suda1088.agent2api.START";
    public static final String ACTION_RESTART = "com.suda1088.agent2api.RESTART";
    public static final String ACTION_STOP = "com.suda1088.agent2api.STOP";
    static final String CHANNEL_GATEWAY = "gateway";
    static final int NOTIF_GATEWAY = 1001;
    private static final String EXPLICIT_STOP = "gateway_explicitly_stopped";
    private static final String LAST_FAILURE = "gateway_last_failure";
    private static final String REQUEST = "runtime_request";
    private static final String BREAKER = "gateway_circuit_open";
    private static final AtomicLong requests = new AtomicLong();
    private static volatile boolean running;
    private static volatile String lastError = "";
    private static volatile String state = "stopped";
    private final Handler main = new Handler(Looper.getMainLooper());
    // One process-wide serial lane also orders teardown across Service instances.
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static volatile Process previousChild;
    private final RunGeneration lifetime = new RunGeneration();
    private final RetryBudget retry = new RetryBudget();
    private volatile Process serverProcess;
    private PowerManager.WakeLock wakeLock;
    private static volatile GatewayService instance;
    private boolean destroyed;
    private boolean busy;

    public static boolean isRunning() { return running; }
    public static String lastError() { return lastError; }
    /** stopped / starting / running / retrying / error */
    public static String state() { return state; }
    public static boolean hasExplicitStop(Context context) { return Config.prefs(context).getBoolean(EXPLICIT_STOP, false); }
    public static boolean shouldRetryLastFailure(Context context) { return Config.prefs(context).getBoolean(LAST_FAILURE, false); }

    public static void start(Context context) { launch(context, false); }

    /** In-place restart: invalidates callbacks, reaps old child before the worker starts a new one. */
    public static void restart(Context context) { launch(context, true); }

    private static void launch(Context context, boolean restart) {
        if (restart && instance != null) instance.requestCancel();
        Config.prefs(context).edit().putBoolean(EXPLICIT_STOP, false).apply();
        if (restart || !running) { state = "starting"; lastError = ""; }
        long request = requests.incrementAndGet();
        Config.setShouldRun(context, true);
        Config.prefs(context).edit().putBoolean(BREAKER, false).apply();
        // Older installs may not have a separate tunnel intent yet. Never overwrite an explicit stop.
        if (!Config.prefs(context).contains(Config.KEY_TUNNEL_WANTED)
                && !"off".equals(Config.tunnelMode(context))) Config.setTunnelWanted(context, true);
        Intent intent = new Intent(context, GatewayService.class).setAction(restart ? ACTION_RESTART : ACTION_START)
                .putExtra(REQUEST, request);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent);
            else context.startService(intent);
            Config.prefs(context).edit().putBoolean(LAST_FAILURE, false).apply();
        } catch (RuntimeException e) {
            Config.setShouldRun(context, false);
            Config.prefs(context).edit().putBoolean(LAST_FAILURE, true).apply();
            state = "error";
            lastError = "系统拒绝启动网关服务：" + e.getClass().getSimpleName() + "；请在应用前台重试";
            signal(context);
        }
    }

    public static void stop(Context context) {
        requests.incrementAndGet();
        Config.setShouldRun(context, false);
        Config.prefs(context).edit().putBoolean(EXPLICIT_STOP, true).apply();
        state = "stopped";
        lastError = "";
        // Gateway shutdown pauses transport without erasing the user's selected tunnel intent.
        TunnelService.pause(context);
        GatewayService service = instance;
        if (service != null) service.requestCancel();
        try { context.stopService(new Intent(context, GatewayService.class)); }
        catch (RuntimeException e) {
            lastError = "系统拒绝停止网关服务：" + e.getClass().getSimpleName();
            signal(context);
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        createChannel();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // Satisfy the FGS deadline even for stale/stop intents before rejecting them.
        try { startForeground(NOTIF_GATEWAY, buildNotification()); }
        catch (RuntimeException e) {
            lastError = "无法进入前台服务：" + e.getClass().getSimpleName();
            Config.prefs(this).edit().putBoolean(LAST_FAILURE, true).apply();
            state = "error";
            Config.prefs(this).edit().putBoolean(BREAKER, true).apply();
            broadcastState();
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            requests.incrementAndGet();
            Config.setShouldRun(this, false);
            Config.prefs(this).edit().putBoolean(EXPLICIT_STOP, true).apply();
            state = "stopped";
            lastError = "";
            cancelRuntime();
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        boolean stale = intent != null && intent.hasExtra(REQUEST)
                && intent.getLongExtra(REQUEST, -1) != requests.get();
        if (stale) {
            if (!Config.shouldRun(this)) stopSelf(startId);
            return Config.shouldRun(this) ? START_STICKY : START_NOT_STICKY;
        }
        if (!Config.shouldRun(this) || Config.prefs(this).getBoolean(BREAKER, false)) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_RESTART.equals(intent.getAction())) {
            cancelRuntime();
            state = "starting";
            lastError = "";
        }
        if (!busy) { retry.reset(); boot(); }
        return START_STICKY;
    }

    private boolean current(long generation) {
        return lifetime.isCurrent(generation) && Config.shouldRun(this);
    }

    private void boot() {
        if (destroyed || !Config.shouldRun(this)) return;
        busy = true;
        running = false;
        state = retry.used() == 0 ? "starting" : "retrying";
        long generation = lifetime.begin();
        acquireWakeLock();
        broadcastState();
        worker.execute(() -> runChild(generation));
    }

    private void runChild(long generation) {
        Process child = null;
        String failure = null;
        try {
            if (!current(generation)) return;
            NativeRuntime.ensureAssets(this);
            if (!current(generation)) return;
            if (previousChild != null) {
                NativeRuntime.killQuietly(previousChild);
                if (NativeRuntime.isAlive(previousChild)) throw new IOException("旧网关尚未退出，禁止重叠启动");
            }
            if (!current(generation)) return;
            // Fail safely rather than attaching to an unrelated or orphaned listener.
            if (NativeRuntime.probeHealth(500)) throw new IOException("端口 3065 已被占用，请先停止旧网关");
            child = NativeRuntime.startServer(this);
            previousChild = child;
            final Process ownedChild = child;
            serverProcess = ownedChild;
            if (!current(generation)) return;
            boolean healthy = NativeRuntime.waitHealthy(ownedChild, 25000, () -> current(generation));
            if (!healthy) {
                failure = NativeRuntime.isAlive(ownedChild)
                        ? "网关 25 秒内未就绪；请查看服务日志"
                        : RetryBudget.exitDescription(NativeRuntime.exitCode(ownedChild));
            } else {
                main.post(() -> {
                    if (!current(generation) || serverProcess != ownedChild || !NativeRuntime.isAlive(ownedChild)) return;
                    running = true;
                    state = "running";
                    lastError = "";
                    broadcastState();
                    if (Config.tunnelWanted(this) && !"off".equals(Config.tunnelMode(this)))
                        TunnelService.resumeIfWanted(this);
                });
                int code = NativeRuntime.waitForExit(ownedChild, () -> current(generation));
                failure = RetryBudget.exitDescription(code);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            failure = "启动/监测网关失败：" + e.getClass().getSimpleName() + "：" + e.getMessage();
        } finally {
            // Always reap this exact child, never a mutable field belonging to a newer attempt.
            NativeRuntime.killQuietly(child);
            if (previousChild == child && !NativeRuntime.isAlive(child)) previousChild = null;
            if (failure != null && current(generation)) {
                String diagnostic = DiagnosticText.redact(failure);
                NativeRuntime.appendLogLine(this, "[App] " + diagnostic);
                main.post(() -> failed(generation, diagnostic));
            }
        }
    }

    private void failed(long generation, String diagnostic) {
        if (!current(generation)) return;
        serverProcess = null;
        running = false;
        TunnelService.pause(this);
        releaseWakeLock();
        long delay = retry.nextDelay();
        if (delay < 0) {
            busy = false;
            state = "error";
            lastError = diagnostic + "；自动恢复已达 4 次上限，请查看日志后手动重试";
            Config.prefs(this).edit().putBoolean(LAST_FAILURE, true).apply();
            Config.prefs(this).edit().putBoolean(BREAKER, true).apply();
            broadcastState();
            stopForeground(true);
            stopSelf();
        } else {
            state = "retrying";
            lastError = diagnostic + "；" + (delay / 1000) + " 秒后重试（" + retry.used() + "/4）";
            broadcastState();
            main.postDelayed(() -> { if (current(generation)) boot(); }, delay);
        }
    }

    private void acquireWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) return;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "agent2api:gateway");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
            }
        } catch (RuntimeException e) { lastError = "无法获取唤醒锁；息屏运行可能受限"; }
    }
    private void releaseWakeLock() {
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); }
        catch (RuntimeException ignored) { }
        wakeLock = null;
    }
    private void requestCancel() {
        // Invalidate worker callbacks immediately, even before onDestroy is dispatched.
        lifetime.cancel();
        if (Looper.myLooper() == Looper.getMainLooper()) cancelRuntime();
        else main.post(this::cancelRuntime);
    }
    private void cancelRuntime() {
        lifetime.cancel();
        main.removeCallbacksAndMessages(null);
        Process child = serverProcess;
        serverProcess = null;
        NativeRuntime.killAsync(child);
        busy = false;
        running = false;
        if (!"error".equals(state)) {
            state = "stopped"; lastError = "";
        } else {
            Config.prefs(this).edit().putBoolean(LAST_FAILURE, true).apply();
        }
        releaseWakeLock();
        TunnelService.pause(this);
        broadcastState();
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
    private static void signal(Context context) {
        Intent intent = new Intent(MainActivity.ACTION_STATE).setPackage(context.getPackageName());
        context.sendBroadcast(intent);
    }
    private void broadcastState() {
        signal(this);
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_GATEWAY, buildNotification());
        } catch (RuntimeException ignored) { }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_GATEWAY,
                getString(R.string.app_name) + " 网关",
                NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
    }

    private Notification buildNotification() {
        String mode = Config.exposeLan(this) ? "局域网" : "仅本机";
        String text = running ? "运行中 · " + mode + " · 端口 " + Config.PORT
                : (lastError.isEmpty() ? "正在启动…" : lastError);

        Intent open = new Intent(this, MainActivity.class);
        int piFlag = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlag |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent content = PendingIntent.getActivity(this, 0, open, piFlag);

        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, GatewayService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0));
        return new NotificationCompat.Builder(this, CHANNEL_GATEWAY)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Agent2API 网关")
                .setContentText(text)
                .setContentIntent(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(0, "停止网关", stop)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }
}

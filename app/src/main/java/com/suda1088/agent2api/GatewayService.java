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
import android.os.PowerManager;

import androidx.core.app.NotificationCompat;

/**
 * 网关前台服务。
 *
 * 保活策略（按「用户不用时别乱占后台」的要求分三层）：
 *   1. 前台通知 + dataSync 类型：系统不会在内存紧张时优先杀它；
 *   2. PARTIAL_WAKE_LOCK：只在网关运行期间持有，息屏时 CPU 仍能跑 SSE 转发；
 *      停止即释放，不做「永久锁屏」；
 *   3. 不做 JobScheduler 定时拉起、不做 WorkManager 轮询 —— 用户主动停止后
 *      除开机自启（可关）外不会有任何后台动作。
 *
 * START_STICKY 让系统在内存回收后拉起（onStartCommand 收到 null intent 时
 * 按「恢复上次状态」处理），但用户主动 stopService 不会被拉回。
 */
public class GatewayService extends Service {

    public static final String ACTION_START = "com.suda1088.agent2api.START";
    public static final String ACTION_STOP = "com.suda1088.agent2api.STOP";

    static final String CHANNEL_GATEWAY = "gateway";
    static final int NOTIF_GATEWAY = 1001;

    private static volatile boolean running = false;
    private static volatile String lastError = "";

    private Process serverProcess;
    private PowerManager.WakeLock wakeLock;

    public static boolean isRunning() {
        return running;
    }

    public static String lastError() {
        return lastError;
    }

    public static void start(Context context) {
        Config.setShouldRun(context, true);
        Intent intent = new Intent(context, GatewayService.class).setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void stop(Context context) {
        Config.setShouldRun(context, false);
        TunnelService.stop(context);
        context.stopService(new Intent(context, GatewayService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        updateNotification();
        broadcastState();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            // 系统重建进程：仅恢复用户之前确实选择运行的服务；用户主动停止后
            // onDestroy 会将 shouldRun 清零，START_STICKY 返回的空 Intent 不会复活。
            if (!Config.shouldRun(this)) {
                stopSelf(startId);
                return START_NOT_STICKY;
            }
            // Preference 在崩溃重启后保留，但旧 Linux 子进程已经随 app 进程退出。
            running = false;
            serverProcess = null;
        } else if (ACTION_STOP.equals(intent.getAction())) {
            Config.setShouldRun(this, false);
            stopSelf(startId);
            return START_NOT_STICKY;
        } else {
            Config.setShouldRun(this, true);
        }
        startForeground(NOTIF_GATEWAY, buildNotification());
        if (serverProcess == null) {
            boot();
        }
        return START_STICKY;
    }

    private void boot() {
        try {
            NativeRuntime.ensureAssets(this);
        } catch (Exception e) {
            lastError = "解压原生组件失败：" + e.getMessage();
            broadcastState();
            stopSelf();
            return;
        }

        try {
            serverProcess = NativeRuntime.startServer(this);
        } catch (Exception e) {
            lastError = "启动网关进程失败：" + e.getMessage();
            broadcastState();
            stopSelf();
            return;
        }

        acquireWakeLock();

        new Thread(() -> {
            boolean ok = NativeRuntime.waitHealthy(25000);
            running = ok;
            if (!ok) {
                lastError = "网关 25 秒内未就绪，请查看日志";
            } else {
                lastError = "";
            }
            if (!ok) {
                releaseWakeLock();
                broadcastState();
                stopSelf();
                return;
            }
            updateNotification();
            broadcastState();
            // 就绪后按用户配置拉起公网隧道（可选）
            if (ok && !"off".equals(Config.tunnelMode(this))) {
                TunnelService.start(this);
            }
            // 进程意外退出时上报，不再自动重启（避免崩溃循环）
            try {
                int code = serverProcess.waitFor();
                running = false;
                // 退出码也写进 server.log：原生崩溃时子进程来不及写日志，
                // 这一行是诊断页里唯一能看到的证据（139=段错误，134=主动中止，137=被系统杀掉）。
                String hint = "";
                if (code == 139) {
                    hint = "，疑似原生崩溃（段错误）";
                } else if (code == 134) {
                    hint = "，疑似原生崩溃（主动中止）";
                } else if (code == 137) {
                    hint = "，可能被系统杀掉（内存不足）";
                }
                String msg = "网关进程已退出（code=" + code + hint + "）";
                NativeRuntime.appendLogLine(GatewayService.this, "[App] " + msg);
                lastError = msg;
                releaseWakeLock();
                updateNotification();
                broadcastState();
                stopSelf();
            } catch (InterruptedException ignored) {
            }
        }, "a2a-watch").start();
    }

    private void acquireWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            return;
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm == null) {
            return;
        }
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "agent2api:gateway");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire();
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        wakeLock = null;
    }

    @Override
    public void onDestroy() {
        NativeRuntime.killQuietly(serverProcess);
        serverProcess = null;
        running = false;
        releaseWakeLock();
        TunnelService.stop(this);
        broadcastState();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void broadcastState() {
        Intent intent = new Intent(MainActivity.ACTION_STATE);
        intent.setPackage(getPackageName());
        sendBroadcast(intent);
        // 通知栏也跟着刷新
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && running) {
            nm.notify(NOTIF_GATEWAY, buildNotification());
        }
    }

    private void updateNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && running) {
            nm.notify(NOTIF_GATEWAY, buildNotification());
        }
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
        String text = running
                ? "运行中 · " + mode + " · 端口 " + Config.PORT
                : "启动中…";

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

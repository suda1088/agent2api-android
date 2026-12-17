package com.suda1088.agent2api;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 网关运行配置的唯一事实来源。
 *
 * 全部落在 SharedPreferences（MODE_PRIVATE），不依赖任何外部文件：
 * 卸载即清、备份可跟随 allowBackup。进程间不共享 —— Service 与 Activity
 * 同进程，直接读同一份即可。
 */
public final class Config {

    public static final String PREFS = "agent2api_config";

    /** 网关端口，与官方默认一致。 */
    public static final int PORT = 3065;

    /** 监听范围。 */
    public static final String KEY_EXPOSE = "expose";              // local | lan
    public static final String KEY_AUTOSTART = "autostart";        // 开机自启
    public static final String KEY_SHOULD_RUN = "shouldRun";       // 用户希望网关运行（系统回收后恢复）

    private Config() {
    }

    public static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Remove legacy tunnel credentials/configuration left by earlier APK builds. */
    public static void clearRetiredTunnelConfig(Context context) {
        SharedPreferences preferences = prefs(context);
        if (preferences.contains("tunnel") || preferences.contains("tunnelToken")
                || preferences.contains("tunnelWanted") || preferences.contains("lastTunnelUrl")
                || preferences.contains("lastTunnelUrlAt")) {
            preferences.edit().remove("tunnel").remove("tunnelToken").remove("tunnelWanted")
                    .remove("lastTunnelUrl").remove("lastTunnelUrlAt").apply();
        }
    }

    public static boolean exposeLan(Context context) {
        return "lan".equals(prefs(context).getString(KEY_EXPOSE, "local"));
    }

    public static void setExposeLan(Context context, boolean lan) {
        prefs(context).edit().putString(KEY_EXPOSE, lan ? "lan" : "local").apply();
    }

    public static boolean shouldRun(Context context) {
        return prefs(context).getBoolean(KEY_SHOULD_RUN, false);
    }

    public static void setShouldRun(Context context, boolean shouldRun) {
        prefs(context).edit().putBoolean(KEY_SHOULD_RUN, shouldRun).apply();
    }

    public static boolean autostart(Context context) {
        return prefs(context).getBoolean(KEY_AUTOSTART, false);
    }

    public static void setAutostart(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_AUTOSTART, on).apply();
    }

    /** 网关监听地址：仅本机回环，或全部网卡。 */
    public static String bindHost(Context context) {
        return exposeLan(context) ? "0.0.0.0" : "127.0.0.1";
    }
}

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
    public static final String KEY_TUNNEL = "tunnel";              // off | quick | token
    public static final String KEY_TUNNEL_TOKEN = "tunnelToken";   // 命名隧道 token
    public static final String KEY_TUNNEL_WANTED = "tunnelWanted"; // 用户是否要求隧道运行
    public static final String KEY_AUTOSTART = "autostart";        // 开机自启
    public static final String KEY_SHOULD_RUN = "shouldRun";       // 用户希望网关运行（系统回收后恢复）
    public static final String KEY_LAST_URL = "lastTunnelUrl";     // 上次的公网地址
    public static final String KEY_LAST_URL_AT = "lastTunnelUrlAt";

    private Config() {
    }

    public static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean exposeLan(Context context) {
        return "lan".equals(prefs(context).getString(KEY_EXPOSE, "local"));
    }

    public static void setExposeLan(Context context, boolean lan) {
        prefs(context).edit().putString(KEY_EXPOSE, lan ? "lan" : "local").apply();
    }

    public static String tunnelMode(Context context) {
        return prefs(context).getString(KEY_TUNNEL, "off");
    }

    public static void setTunnelMode(Context context, String mode) {
        prefs(context).edit().putString(KEY_TUNNEL, mode).apply();
    }

    public static boolean tunnelWanted(Context context) {
        return prefs(context).getBoolean(KEY_TUNNEL_WANTED, false);
    }

    public static void setTunnelWanted(Context context, boolean wanted) {
        prefs(context).edit().putBoolean(KEY_TUNNEL_WANTED, wanted).apply();
    }

    public static String tunnelToken(Context context) {
        return prefs(context).getString(KEY_TUNNEL_TOKEN, "");
    }

    public static void setTunnelToken(Context context, String token) {
        prefs(context).edit().putString(KEY_TUNNEL_TOKEN, token).apply();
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

    public static String lastTunnelUrl(Context context) {
        return prefs(context).getString(KEY_LAST_URL, "");
    }

    public static void setLastTunnelUrl(Context context, String url) {
        prefs(context).edit()
                .putString(KEY_LAST_URL, url == null ? "" : url)
                .putLong(KEY_LAST_URL_AT, System.currentTimeMillis())
                .apply();
    }

    /** Save a confirmed mode/credential change atomically; null keeps an existing credential. */
    public static void saveTunnel(Context context, String mode, String token) {
        if (!"off".equals(mode) && !"quick".equals(mode) && !"token".equals(mode)) {
            throw new IllegalArgumentException("Unknown tunnel mode");
        }
        SharedPreferences.Editor edit = prefs(context).edit()
                .putString(KEY_TUNNEL, mode)
                .putBoolean(KEY_TUNNEL_WANTED, !"off".equals(mode))
                .remove(KEY_LAST_URL).remove(KEY_LAST_URL_AT);
        if (token != null) edit.putString(KEY_TUNNEL_TOKEN, token);
        edit.apply();
    }

    /** 网关监听地址：仅本机回环，或全部网卡。 */
    public static String bindHost(Context context) {
        return exposeLan(context) ? "0.0.0.0" : "127.0.0.1";
    }
}

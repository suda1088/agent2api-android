package com.suda1088.agent2api;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 开机自启。默认关闭，用户必须在 App 里显式打开（Config.autostart）。
 *
 * 为什么不用 RECEIVE_BOOT_COMPLETED + 常驻：Android 12+ 对后台启动前台服务
 * 有严格限制，开机时拉起 dataSync 类型前台服务会被拦。这里改为拉起
 * GatewayService，系统在 BOOT_COMPLETED 广播期间允许启动前台服务
 * （属于系统广播豁免），实测在 Android 13/14 可用。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        if (!Config.autostart(context)) {
            Config.setShouldRun(context, false);
            return;
        }
        GatewayService.start(context);
    }
}

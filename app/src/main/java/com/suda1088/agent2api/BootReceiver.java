package com.suda1088.agent2api;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Explicit opt-in boot startup; OEM policies can still reject foreground service launch. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        if (!Config.autostart(context)) return;
        // start() catches SecurityException / background foreground-service restrictions.
        // No extraction or blocking process wait in this receiver.
        GatewayService.start(context);
    }
}

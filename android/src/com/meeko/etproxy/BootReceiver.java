package com.meeko.etproxy;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机 / 应用更新后按开关恢复转发。 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        if (action == null) return;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }
        if (!Profiles.autoStart(context) || !Profiles.lastRunning(context)) return;
        if (Profiles.enabled(context).isEmpty()) return;
        ServiceStarter.start(context);
        KeepAliveJob.schedule(context);
        KeepAliveReceiver.schedule(context, 60_000);
    }
}

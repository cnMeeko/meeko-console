package com.meeko.etproxy;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 闹钟兜底：被系统/清理软件杀掉后按保活开关把服务拉回来。 */
public class KeepAliveReceiver extends BroadcastReceiver {

    public static final String ACTION = "com.meeko.etproxy.KEEPALIVE";
    private static final int REQ = 3001;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Profiles.keepAlive(context) || !Profiles.lastRunning(context)) return;
        ServiceStarter.start(context);
    }

    public static void schedule(Context context) {
        schedule(context, 60_000);
    }

    public static void schedule(Context context, long delayMs) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(context, KeepAliveReceiver.class).setAction(ACTION);
            PendingIntent pi = PendingIntent.getBroadcast(context, REQ, i,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            long at = System.currentTimeMillis() + Math.max(1000, delayMs);
            if (Build.VERSION.SDK_INT >= 23) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (Exception ignored) {
        }
    }

    public static void cancel(Context context) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(context, KeepAliveReceiver.class).setAction(ACTION);
            PendingIntent pi = PendingIntent.getBroadcast(context, REQ, i,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            am.cancel(pi);
        } catch (Exception ignored) {
        }
    }
}

package com.meeko.etproxy;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 统一启动入口：兼容 8.0+ 的前台服务限制，失败时给一条可点的提示通知。 */
public class ServiceStarter {

    public static void start(Context context) {
        start(context, false);
    }

    public static void start(Context context, boolean force) {
        try {
            Intent i = new Intent(context, ProxyService.class).setAction(ProxyService.ACTION_START);
            if (force) i.putExtra("force", true);
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(i);
            } else {
                context.startService(i);
            }
        } catch (Exception e) {
            remindUser(context, e.getMessage());
        }
    }

    public static void startForward(Context context) {
        try {
            Intent i = new Intent(context, ProxyService.class).setAction(ProxyService.ACTION_START_FORWARD);
            context.startService(i);
        } catch (Exception ignored) {
        }
    }

    public static void stopForward(Context context) {
        try {
            Intent i = new Intent(context, ProxyService.class).setAction(ProxyService.ACTION_STOP_FORWARD);
            context.startService(i);
        } catch (Exception ignored) {
        }
    }

    /** 手动转发规则改动后，让运行中的转发立即生效 */
    public static void reloadFixed(Context context) {
        try {
            Intent i = new Intent(context, ProxyService.class).setAction(ProxyService.ACTION_RELOAD_FIXED);
            context.startService(i);
        } catch (Exception ignored) {
        }
    }

    public static void stop(Context context) {
        try {
            Intent i = new Intent(context, ProxyService.class).setAction(ProxyService.ACTION_STOP);
            context.startService(i);
        } catch (Exception ignored) {
        }
    }

    public static void restart(Context context) {
        try {
            Intent i = new Intent(context, ProxyService.class).setAction(ProxyService.ACTION_RESTART);
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(i);
            } else {
                context.startService(i);
            }
        } catch (Exception ignored) {
        }
    }

    /** 后台起前台服务被系统拦下时，提示用户点一下 App */
    public static void remindUser(Context context, String err) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String ch = "meeko_remind";
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(ch, "保活提醒",
                        NotificationManager.IMPORTANCE_DEFAULT));
            }
            Intent open = new Intent(context, MainActivity.class)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(context, 9, open,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(context, ch) : new Notification.Builder(context);
            b.setContentTitle("EasyTier面板转发已中断")
                    .setContentText("点一下重新启动转发（系统限制了后台启动）")
                    .setSmallIcon(android.R.drawable.stat_notify_sync)
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(2002, b.build());
        } catch (Exception ignored) {
        }
    }
}

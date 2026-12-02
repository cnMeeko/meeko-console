package com.meeko.etproxy;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.PersistableBundle;

/** 15 分钟一次的兜底巡检：服务没了就拉回来（比闹钟更抗清理，且不需要精确闹钟权限）。 */
public class KeepAliveJob extends JobService {

    private static final int JOB_ID = 4001;

    @Override
    public boolean onStartJob(JobParameters params) {
        if (Profiles.keepAlive(this) && Profiles.lastRunning(this) && !ProxyService.isRunning()) {
            ServiceStarter.start(this);
        }
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }

    public static void schedule(Context context) {
        if (Build.VERSION.SDK_INT < 21) return;
        try {
            JobScheduler js = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            JobInfo.Builder b = new JobInfo.Builder(JOB_ID,
                    new ComponentName(context, KeepAliveJob.class))
                    .setPeriodic(15 * 60 * 1000L)
                    .setPersisted(true)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
            js.schedule(b.build());
        } catch (Exception ignored) {
        }
    }

    public static void cancel(Context context) {
        try {
            JobScheduler js = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) js.cancel(JOB_ID);
        } catch (Exception ignored) {
        }
    }
}

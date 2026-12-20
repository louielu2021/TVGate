package com.tvgate.guard;

import android.app.ActivityManager;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import java.util.List;

/**
 * 门禁服务保活：用系统 AlarmManager 定时巡检，服务被 TCL 系统杀掉后自动拉起。
 * AlarmManager 由系统进程托管，即使本 App 进程被杀，闹钟照样触发。
 */
public final class KeepAlive {
    private static final String TAG = "TVGate";
    private static final int REQ = 20261129;
    private static final long INTERVAL_MS = 60 * 1000L; // 每 60 秒巡检一次

    private KeepAlive() {}

    /** 安排（或重置）周期性巡检闹钟 */
    public static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(c, KeepAliveReceiver.class);
        i.setAction("com.tvgate.guard.KEEP_ALIVE");
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getBroadcast(c, REQ, i, flags);
        try {
            am.setRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + 10 * 1000L, INTERVAL_MS, pi);
            Log.i(TAG, "保活闹钟已设置（每60秒巡检）");
        } catch (Exception e) {
            Log.w(TAG, "设置保活闹钟失败: " + e.getMessage());
        }
    }

    /** 门禁服务是否正在运行 */
    public static boolean isServiceRunning(Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) return false;
        try {
            List<ActivityManager.RunningServiceInfo> list = am.getRunningServices(100);
            for (ActivityManager.RunningServiceInfo s : list) {
                if (s.service != null && GateService.class.getName().equals(s.service.getClassName())) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    /** 拉起门禁服务（若未运行）
     * 【2026-11-29 修复】禁用 startForegroundService：TCL 的 TclAppBootManager
     * 会 block startForeground，而 startForegroundService 有"5秒内必须前台化"的
     * 硬契约，被 block 后触发 ANR 把门禁进程杀掉（日志：ANR ... did not then
     * call startForeground / Killing ... bg anr）。改用普通 startService——
     * 无 5 秒契约，服务能持续运行；前台通知尽力而为（onCreate 里 try-catch）。
     * 从无障碍服务/闹钟接收器调用时进程非纯后台，startService 可用。
     */
    public static void ensureService(Context c) {
        if (isServiceRunning(c)) return;
        Log.w(TAG, "巡检发现门禁服务不在，拉起中...");
        try {
            Intent i = new Intent(c, GateService.class);
            i.setAction("keepalive");
            c.startService(i);
        } catch (Exception e) {
            Log.w(TAG, "startService 被拒，尝试前台启动: " + e.getMessage());
            try {
                Intent i = new Intent(c, GateService.class);
                i.setAction("keepalive");
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    c.startForegroundService(i);
                } else {
                    c.startService(i);
                }
            } catch (Exception e2) {
                Log.w(TAG, "拉起服务失败: " + e2.getMessage());
            }
        }
    }
}

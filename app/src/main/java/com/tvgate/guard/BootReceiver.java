package com.tvgate.guard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** 开机自启：电视一开就拉起门禁服务，全程不需要电脑。 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        Log.i("TVGate", "收到开机广播: " + action);
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            // 先排保活巡检闹钟，再拉起服务（双保险）
            // 【2026-11-29 修复】改 startService：TCL 会 block startForeground，
            // startForegroundService 的 5 秒契约会触发 ANR 杀进程。
            KeepAlive.schedule(context);
            Intent i = new Intent(context, GateService.class);
            i.setAction("boot");
            try {
                context.startService(i);
            } catch (Exception e) {
                try { context.startForegroundService(i); } catch (Exception ignored) {}
            }
        }
    }
}

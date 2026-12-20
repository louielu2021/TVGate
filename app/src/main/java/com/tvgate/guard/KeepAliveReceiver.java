package com.tvgate.guard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** 定时巡检：确保门禁服务常驻。 */
public class KeepAliveReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        // 闹钟被系统清掉时，这里顺手重排，保证下一轮还在
        KeepAlive.schedule(context);
        KeepAlive.ensureService(context);
    }
}

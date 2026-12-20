package com.tvgate.guard;

import android.app.admin.DeviceAdminReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** 设备管理器：已激活，仅作历史兼容；护眼已改为 RestActivity 休息页，不再用 lockNow() 关屏。 */
public class GateDeviceAdmin extends DeviceAdminReceiver {
    @Override
    public void onEnabled(Context context, Intent intent) {
        super.onEnabled(context, intent);
        Log.i("TVGate", "设备管理器已启用");
    }

    @Override
    public void onDisabled(Context context, Intent intent) {
        super.onDisabled(context, intent);
        Log.w("TVGate", "设备管理器被禁用");
    }
}

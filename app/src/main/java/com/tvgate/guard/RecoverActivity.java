package com.tvgate.guard;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;

/**
 * 【2026-12-09 质检修复】门禁恢复入口（电视应用列表里的 TVGate 图标）。
 *
 * 背景：原清单没有任何 LAUNCHER 入口。孩子在 TCL 设置里把门禁"强行停止"后，
 * AlarmManager 保活闹钟会被一并清掉、BOOT_COMPLETED 也收不到（Android 对
 * stopped 应用的限制），家长不开电脑就无法恢复——直接违背"电脑不能常开"。
 *
 * 本页只做三件事：拉起 GateService（内部会自检并写回无障碍）、显示一句状态、
 * 2.5 秒后自动退出。孩子误点也无害，门禁本来就是在岗状态。
 */
public class RecoverActivity extends Activity {
    private static final String TAG = "TVGate";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF1b2733);
        root.setPadding(120, 140, 120, 140);
        root.setGravity(Gravity.CENTER);

        TextView t1 = new TextView(this);
        t1.setText("门禁已恢复");
        t1.setTextSize(52);
        t1.setTextColor(0xFFffd166);
        t1.setGravity(Gravity.CENTER);
        root.addView(t1, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView t2 = new TextView(this);
        t2.setText("\n正在后台守护：计时 · 弹题 · 护眼\n");
        t2.setTextSize(24);
        t2.setTextColor(0xFFe8eef5);
        t2.setGravity(Gravity.CENTER);
        root.addView(t2, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 家长控制台入口：首次装好或忘记口令时，点电视上的 TVGate 图标即可看到。
        // 口令随机生成、只存在本机，电视 UI 是唯一可靠出口（不依赖电脑/ADB）。
        GateState gs = new GateState(this);
        TextView t3 = new TextView(this);
        t3.setText("\n家长控制台（手机连同一 WiFi 打开）：\n"
                + "http://" + localIp() + ":" + GateState.PORT + "/parent\n"
                + "口令：" + gs.getToken() + "\n"
                + "（口令仅本机随机生成，请抄好；孩子看不到本页）");
        t3.setTextSize(22);
        t3.setTextColor(0xFF9fd3ff);
        t3.setGravity(Gravity.CENTER);
        root.addView(t3, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);

        // 拉起服务：优先普通 startService（TCL 会 block startForeground 的 5 秒契约）
        try {
            startService(new Intent(this, GateService.class));
            Log.i(TAG, "恢复入口：已请求拉起门禁服务");
        } catch (Throwable e) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(new Intent(this, GateService.class));
                }
                Log.w(TAG, "恢复入口：普通启动被拒，已尝试前台启动: " + e.getMessage());
            } catch (Throwable e2) {
                Log.e(TAG, "恢复入口：拉起服务失败", e2);
            }
        }

        // 停留 20 秒，够家长抄下地址和口令；期间电源键仍可正常休眠。
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() { finish(); }
        }, 20000);
    }

    /** 取本机局域网 IP（非 127.0.0.1、非链路本地），供家长页地址显示。 */
    private String localIp() {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                Enumeration<InetAddress> adds = ni.getInetAddresses();
                while (adds.hasMoreElements()) {
                    InetAddress a = adds.nextElement();
                    String ip = a.getHostAddress();
                    if (!a.isLoopbackAddress() && !a.isLinkLocalAddress()
                            && ip != null && ip.indexOf(':') < 0) return ip;
                }
            }
        } catch (Exception ignored) {}
        return "电视IP";
    }
}

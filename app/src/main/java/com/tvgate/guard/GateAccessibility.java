package com.tvgate.guard;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import android.util.Log;

/**
 * 无障碍服务：记录当前前台App包名。
 * 门禁靠它判断"孩子在看视频"还是"题目页挡着"。
 */
public class GateAccessibility extends AccessibilityService {
    private static volatile String frontPkg = "";
    private static volatile long frontTs = 0;
    private static volatile GateAccessibility sInstance;

    public static String getFrontPkg() { return frontPkg; }

    /**
     * 【2026-11-30 终极修复】门禁每轮 tick 主动轮询当前前台窗口包名，
     * 不再只靠被动事件推送。2026-11-30 事故：无障碍系统层虽绑定、dumpsys 能看到
     * "云视听小电视"窗口，但 onAccessibilityEvent 没把包名推进来，frontPkg 停在
     * 昨晚旧值且 frontTs 过期 → watching=false → watch_seconds 永远0 → 不弹题。
     * 主动读取能绕过事件推送失效，孩子看电视必被识别。
     */
    public static String refreshFront() {
        GateAccessibility inst = sInstance;
        if (inst == null) return frontPkg;
        try {
            android.view.accessibility.AccessibilityNodeInfo root = inst.getRootInActiveWindow();
            if (root != null && root.getPackageName() != null) {
                String pkg = root.getPackageName().toString();
                if (pkg != null && !pkg.isEmpty()) {
                    frontPkg = pkg;
                    frontTs = System.currentTimeMillis();
                }
            }
        } catch (Throwable ignored) {}
        return frontPkg;
    }

    /** 前台读取多久内算有效。
     * 【2026-11-29 修复】原来 6 秒太短：孩子看视频时窗口长期不切换，
     * 6 秒后 isFresh()=false → watching=false → 计时停止、到点不弹题。
     * 服务仍活着时视频播放会持续发 CONTENT_CHANGED 刷新时间戳，这里放宽到
     * 120 秒作为"服务是否还活着"的兜底；服务真被杀时由 KeepAlive 拉起重连。 */
    public static boolean isFresh() {
        return System.currentTimeMillis() - frontTs < 120000;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence pkg = event.getPackageName();
            if (pkg != null) {
                frontPkg = pkg.toString();
                frontTs = System.currentTimeMillis();
            }
        } else if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                || type == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            // 【2026-11-29 修复】静态观看也要刷新"服务活着"的时间戳，
            // 但不改 frontPkg（避免内容事件误改前台包名）。
            frontTs = System.currentTimeMillis();
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this; // 供 tick 主动轮询前台
        // 【2026-11-29 修复】进程重启后 frontPkg 静态变量清零，若孩子盯着同一
        // 视频不切窗口，系统不会再发 WINDOW_STATE_CHANGED，frontPkg 永远空 →
        // 门禁认为"没在看视频"，不计时不弹题（下午没弹题的根因之一）。
        // 连接时主动读一次当前活跃窗口包名补上。
        try {
            android.view.accessibility.AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null && root.getPackageName() != null) {
                frontPkg = root.getPackageName().toString();
                frontTs = System.currentTimeMillis();
                Log.i("TVGate", "无障碍连接，主动识别前台: " + frontPkg);
            }
        } catch (Throwable t) {
            Log.w("TVGate", "主动识别前台失败: " + t.getMessage());
        }
        // 无障碍服务由系统绑定、较难被杀；它一连上就顺手确认门禁服务在岗
        KeepAlive.schedule(this);
        KeepAlive.ensureService(this);
    }

    @Override
    public void onDestroy() {
        sInstance = null;
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
        Log.w("TVGate", "无障碍服务被中断");
    }

    @Override
    public int onStartCommand(android.content.Intent intent, int flags, int startId) {
        frontTs = System.currentTimeMillis();
        return super.onStartCommand(intent, flags, startId);
    }
}

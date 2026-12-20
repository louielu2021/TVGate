package com.tvgate.guard;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 护眼休息页：连续答错5次 / 当日看满40分钟时显示，替代 device admin 的 lockNow() 硬锁屏。
 * 【2026-12-18】做题超时已改为"换一组新题不护眼"，本页不再由超时触发。
 *
 * 【2026-12-09 修复】旧版 lockNow() 在 Android TV 上造成"假关机黑屏"：
 * 屏幕被系统锁死，遥控器电源键唤不醒，家长只能拔电源插头（用户实测）。
 * 本页不拦截电源键，电视可正常休眠/唤醒；孩子若打开视频，GateService
 * 会弹回本休息页（不再拉回桌面，避免家长进设置被弹回）。休息满 REST_MINUTES 分钟后
 * 自动恢复待答题（页面自动关闭、重新答题才能看）；家长也可在手机家长页提前 reset/approve 解除。
 */
public class RestActivity extends Activity {
    private GateState st;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable checkRest = new Runnable() {
        @Override public void run() {
            // 护眼休息到期后 GateService 会 clearForce；这里自动关页回桌面，
            // 免得孩子盯着一个已经失效的休息页（2026-12-12 修复）
            if (st != null && st.getForcedOffAt() <= 0) { finish(); return; }
            h.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        st = new GateState(this);   // 【2026-12-18】提前初始化：下方文案要读 force_reason
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF1b2733);
        root.setPadding(120, 140, 120, 140);
        root.setGravity(Gravity.CENTER);

        String reason = st != null ? st.getForceReason() : "";
        boolean dailyCap = reason != null && reason.contains("今日已看满");

        TextView t1 = new TextView(this);
        // 【2026-12-20】当日到额：大字写明"今天已看满40分钟"；连错护眼写明真实原因，
        // 不再笼统写"护眼时间到"让用户以为看久了（用户实测反馈：连错5题却看到"看了8分钟"，误导）。
        t1.setText(dailyCap ? "今天已看满 " + GateState.DAILY_LIMIT_MIN + " 分钟"
                            : "做错太多，休息一下");
        t1.setTextSize(60);
        t1.setTextColor(0xFFffd166);
        t1.setGravity(Gravity.CENTER);
        root.addView(t1, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 【2026-12-20 修正】"已看时长"大字只在【当日到额】时显示——那是用户要看的"今天看了多久"。
        // 连错护眼时绝不显示：否则孩子连错5题（才看8分钟）也弹"你今天已经看了8分钟"，
        // 被误读成"看8分钟就护眼"，这正是用户投诉的文案误导。
        if (dailyCap) {
            TextView tWatch = new TextView(this);
            long watchedMin = (st != null) ? st.getTodayWatchSeconds() / 60 : 0;
            tWatch.setText("你今天已经看了 " + watchedMin + " 分钟");
            tWatch.setTextSize(44);
            tWatch.setTextColor(0xFF8fd3ff);
            tWatch.setGravity(Gravity.CENTER);
            tWatch.setPadding(0, 24, 0, 12);
            root.addView(tWatch, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        TextView t2 = new TextView(this);
        String why;
        if (dailyCap) {
            why = "今天的观看时间用完了，明天再看\n着急就找爸爸妈妈放行";
        } else if (reason != null && reason.contains("答错")) {
            why = "连续答错 " + GateState.WRONG_STREAK_LIMIT + " 次了，先歇一歇眼睛和脑子\n"
                + "休息约 " + GateState.REST_MINUTES + " 分钟自动恢复\n"
                + "恢复后重新答题就能看 · 着急可找爸爸妈妈放行";
        } else {
            why = "先休息一下眼睛\n休息约 " + GateState.REST_MINUTES + " 分钟自动恢复";
        }
        t2.setText("\n" + why);
        t2.setTextSize(30);
        t2.setTextColor(0xFFe8eef5);
        t2.setGravity(Gravity.CENTER);
        root.addView(t2, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        h.post(checkRest);
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacks(checkRest);
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_DPAD_CENTER) {
            // 允许离开休息页回桌面；但 GateService 仍处护眼休息态，
            // 孩子再打开视频会弹回本休息页，无法继续看。
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivity(home); } catch (Exception ignored) {}
            finish();
            return true;
        }
        // 电源键（KEYCODE_POWER）等一律交给系统处理，绝不拦截，避免"假关机"。
        return super.onKeyDown(code, e);
    }
}

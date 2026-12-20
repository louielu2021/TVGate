package com.tvgate.guard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 门禁常驻服务：完全在电视端自管。
 *  - 内嵌 HTTP 服务：手机（局域网/Tailscale）访问家长确认页与 API
 *  - 门禁循环：观影计时、到点弹题、做题超时护眼休息页
 */
public class GateService extends Service {
    private static final String TAG = "TVGate";
    private GateState st;
    private ScheduledExecutorService ticker;
    private TinyHttpServer http;
    private volatile boolean quizPageOn = false;

    // 【2026-11-30 逻辑重构】删除"视频白名单正向枚举"（VIDEO_HINTS）。
    // 旧逻辑：命中白名单才算看电视 → 新装视频App漏判（用户质疑成立）。
    // 新逻辑：默认所有前台App都算看电视，只有 GateState.EXEMPT_HINTS 里极少数
    // 明确非娱乐的才豁免。见 GateState.isManaged()。新装任何App自动纳管。

    @Override
    public void onCreate() {
        super.onCreate();
        st = new GateState(this);
        st.rolloverIfNeeded();
        st.clearStaleForcedOff();   // 【2026-12-09】开机清过期护眼态，防跨开机残留
        // 【2026-12-09 质检修复】答题中关机，quiz_started_at 会跨开机保留：
        // 关机 1 小时后开机，孩子一打开电视就被判"做题超时"弹护眼页（家长被骚扰）。
        // 语义：关机期间不算做题时间。开机若本组已超时 → 作废重出题（不放行）；
        // 未超时 → 计时从本次开机重新算，题目和进度保留。
        if (st.isQuizActive()) {
            long started = st.getQuizStartedAt();
            // 【2026-12-12 修复】做题计时用 uptimeMillis（不含待机睡眠），不用挂钟。
            // 旧版挂钟：电视待机几小时后唤醒，now-started 已>15分钟 → 一答题就误判超时弹护眼。
            long active = android.os.SystemClock.uptimeMillis() - started;
            if (started <= 0 || active < 0 || active > st.getQuizTimeoutMin() * 60000L) {
                Log.i(TAG, "开机自检：上轮答题跨越关机且活跃做题已超时，本组作废（不放行）");
                st.finishQuiz();
            } else {
                st.setQuizStartedAt(android.os.SystemClock.uptimeMillis());
                Log.i(TAG, "开机自检：答题进度保留，活跃做题计时重新开始");
            }
        }
        startForegroundNotification();
        startHttpServer();
        startTicker();
        KeepAlive.schedule(this); // 每次启动都重排保活闹钟，防止被系统清掉
        ensureAccessibility();    // 【电视自愈】启动时先自检无障碍是否在岗
        Log.i(TAG, "门禁服务启动（电视自管模式）");
    }

    /**
     * 【2026-11-29 电视自愈核心】把无障碍自愈搬进电视 App，不再依赖电脑守护。
     * 下午没弹题的终极根因：无障碍被从启用列表抹掉 → 识别不到前台视频 → 永不弹题。
     * 此前靠电脑上的 gate_watch.py 每30秒重写，电脑一关就失效。
     * 现在 App 自己持有 WRITE_SECURE_SETTINGS（adb 一次性授予，覆盖安装保留），
     * 每次启动 + 巡检时自检：列表里没自己就写回去，enabled=0 就打开。
     */
    private void ensureAccessibility() {
        try {
            String self = getPackageName() + "/.GateAccessibility";
            String cur = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            int enabled = Settings.Secure.getInt(getContentResolver(),
                    Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            boolean hasSelf = cur != null && cur.contains(".GateAccessibility");
            if (!hasSelf || enabled == 0) {
                // 保留其它服务，只补上门禁自己
                String next;
                if (cur == null || cur.trim().isEmpty()) {
                    next = self;
                } else if (hasSelf) {
                    next = cur; // 已有自己，只是总开关关了
                } else {
                    next = cur + ":" + self;
                }
                Settings.Secure.putString(getContentResolver(),
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next);
                Settings.Secure.putInt(getContentResolver(),
                        Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                Log.w(TAG, "电视自愈：无障碍被抹掉，已自动写回 enabled=" + enabled + " cur=" + cur);
            } else {
                Log.d(TAG, "无障碍自检正常（电视自管）");
            }
        } catch (Throwable t) {
            Log.w(TAG, "电视自愈无障碍失败（可能缺WRITE_SECURE_SETTINGS）: " + t.getMessage());
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY; // 被杀后系统自动拉起
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (ticker != null) ticker.shutdownNow();
        if (http != null) http.stop();
        Log.w(TAG, "门禁服务销毁");
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private void startForegroundNotification() {
        NotificationChannel ch = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ch = new NotificationChannel("gate", "门禁守护", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, "gate");
        } else {
            b = new Notification.Builder(this);
        }
        Notification n = b.setSmallIcon(android.R.drawable.ic_dialog_info)
                          .setContentTitle("TVGate 门禁在岗")
                          .setContentText("电视自管中：计时 · 弹题 · 护眼")
                          .setOngoing(true)
                          .build();
        // 【2026-11-29 修复】TCL 会 block startForeground，若抛异常会让 onCreate
        // 中断、服务起不来。前台通知只是保活手段，门禁核心（HTTP+ticker+无障碍）
        // 不依赖它，包 try-catch 保证即使前台化失败服务也照常运行。
        try {
            startForeground(1001, n);
        } catch (Throwable t) {
            Log.w(TAG, "startForeground 被系统拒绝，服务继续以普通模式运行: " + t.getMessage());
        }
    }

    // ---------------- 门禁循环 ----------------
    private void startTicker() {
        ticker = Executors.newSingleThreadScheduledExecutor();
        ticker.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() {
                try { tick(); }
                catch (Throwable t) { Log.e(TAG, "tick异常", t); }
            }
        }, 5, 5, TimeUnit.SECONDS);
    }

    private long lastAccCheck = 0;
    private long lastBeat = 0;
    private long lastRestLaunch = 0;   // 休息页节流：防止每5秒反复拉页面
    private final long serviceStartAt = System.currentTimeMillis(); // 启动冷静期用

    private void tick() {
        st.rolloverIfNeeded();
        // 【2026-12-12 修复】护眼休息到期自动恢复：每轮都检查，不再只在启动时那一次
        st.clearStaleForcedOff();
        long now = System.currentTimeMillis();

        // 【电视自愈】每60秒自检一次无障碍是否被系统/升级抹掉，抹掉就自己写回。
        // 这是"所有东西在电视上完成"的关键：不依赖电脑守护。
        if (now - lastAccCheck > 60000L) {
            lastAccCheck = now;
            ensureAccessibility();
        }

        // 【2026-11-30 终极修复】每轮主动轮询前台窗口包名，不再只靠被动事件推送。
        // 事故根因：无障碍系统层绑定正常、dumpsys 能看到视频窗口，但事件没推进来，
        // frontPkg 停在旧值、frontTs 过期 → watching=false → 永不弹题。
        GateAccessibility.refreshFront();

        // 心跳日志：每60秒打印一次识别状态，便于远程诊断（正常看视频时会刷"在看视频"）
        if (now - lastBeat > 60000L) {
            lastBeat = now;
            String fp = GateAccessibility.getFrontPkg();
            boolean fresh = GateAccessibility.isFresh();
            Log.i(TAG, "心跳: 前台=" + fp + " 新鲜=" + fresh + " 纳管=" + GateState.isManaged(fp, fresh)
                    + " 计时=" + st.getWatchSeconds() + " 放行=" + (now < st.getAllowUntil())
                    + " 答题=" + st.isQuizActive());
        }

        // 护眼休息态（2026-12-09）：不用 lockNow()（TV 上=假关机黑屏），
        // 也不再 startActivity(HOME) 每5秒把页面拉回桌面——22:24 实测家长进
        // com.tcl.settings 被反复弹回主页（"还没到设置又回第一页面"）。
        // 现在只弹 RestActivity 休息页挡住；设置/安装器等系统页已在
        // GateState.EXEMPT_HINTS 豁免，家长维护电视不受影响。10秒节流防页面抖动。
        if (st.getForcedOffAt() > 0) {
            long age = now - st.getForcedOffAt();
            String front = GateAccessibility.getFrontPkg();
            boolean frontFresh = GateAccessibility.isFresh();
            if ((age < 8000 || isWatching(front, frontFresh, now))
                    && now - lastRestLaunch > 10000L) {
                lastRestLaunch = now;
                Log.d(TAG, "护眼休息中：弹休息页挡住（满" + GateState.REST_MINUTES
                        + "分钟自动恢复待答题，不锁屏不回桌面）");
                launchRest();
            }
            return;
        }

        String front = GateAccessibility.getFrontPkg();
        boolean frontFresh = GateAccessibility.isFresh();
        boolean watching = isWatching(front, frontFresh, now);
        boolean onQuiz = frontFresh && (front != null && front.contains("com.tvgate.guard"));

        // 1. 未授权：在看电视 → 弹题拦截
        // 【2026-11-29 修复】必须排除已在答题中：无障碍识别题目页有延迟，
        // 若仅靠 onQuiz 判断，服务没及时刷新时会每5秒重调 pushQuiz()，
        // 把 quiz_index 清零、quiz_started_at 重置——孩子答对进度丢失、
        // 超时计时永远重来（护眼失效）。用 quiz_active 状态兜底。
        boolean allowed = now < st.getAllowUntil();
        // 【2026-12-20】当日到额锁定：不弹题、不给答题续命，只弹休息页（上面 forced_off 分支已处理）。
        // 若 daily_locked 但 forced_off_at 因跨天被清，这里兜底重新弹休息页，绝不进 pushQuiz。
        if (st.isDailyLocked()) {
            if (now - lastRestLaunch > 10000L) {
                lastRestLaunch = now;
                launchRest();
            }
            return;
        }
        if (!allowed && watching && !onQuiz && !st.isQuizActive()) {
            Log.i(TAG, "未授权且在看视频 → 弹题");
            pushQuiz();
            return;
        }

        // 2. 授权中：在看电视 → 计时（答题中不计时，避免题目页残留前台值累加）
        if (allowed && watching && !onQuiz && !st.isQuizActive()) {
            st.addWatchSeconds(5);
            // 【2026-12-20 当日累计40分钟硬上限】真实观看秒数累加，答题放行不清零。
            // 先查到额：一旦满40分钟立即锁当天，不再弹题（否则孩子答题续命无限看）。
            st.addTodayWatchSeconds(5);
            long todayWatch = st.getTodayWatchSeconds();
            if (todayWatch >= GateState.DAILY_LIMIT_SEC) {
                String reason = "今日已看满" + GateState.DAILY_LIMIT_MIN + "分钟，明天再看，或找爸爸妈妈";
                st.capDay(now, reason);
                Log.w(TAG, "当日累计观看满" + todayWatch + "秒 → 锁当天（不弹题、不放行）");
                launchRest();
                return;
            }
            long w = st.getWatchSeconds();
            if (w >= GateState.WATCH_TRIGGER_SEC && !st.isQuizActive()) {
                Log.i(TAG, "观影满" + w + "秒 → 弹题");
                pushQuiz();
                return;
            }
        }

        // 3. 答题中：超时 → 换一组新题重来（【2026-12-18 重构】不再进护眼）
        // 计时用 uptimeMillis（活跃时间），待机睡眠不计入——12-12 已修复，别改回挂钟。
        //
        // 【为什么不再护眼】孩子对着题目页发呆、根本没在看视频，眼睛没累，罚"护眼"
        // 逻辑上就不成立；更糟的是护眼15分钟后恢复又弹同一组题 → 不答 → 又护眼，
        // 形成永不停止的死循环，且页面只写"看屏幕太久"没有任何出路提示（用户
        // 12-18 投诉"这么傻的操作、没任何提示、除非关机"）。
        // 【新逻辑】超时=孩子放弃了这组题 → 作废 + 换一组新题重来（给第二次机会，
        // 新题也许会做），并在题目页明确提示规则与出路。护眼只保留"连错5次"这一条
        // 真实受挫场景。放行关卡不变：仍须连对3题，家长手机页随时可放行。
        if (st.isQuizActive() && st.getQuizStartedAt() > 0) {
            long activeMs = android.os.SystemClock.uptimeMillis() - st.getQuizStartedAt();
            if (activeMs < 0) { // 真 reboot 后 uptime 归零而存量是旧值：视为新计时
                st.setQuizStartedAt(android.os.SystemClock.uptimeMillis());
            } else {
                long mins = activeMs / 60000L;
                if (mins >= st.getQuizTimeoutMin()) {
                    Log.w(TAG, "做题超时" + mins + "分钟(活跃计时) → 作废本组换新题（不护眼）");
                    java.util.Set<String> oldIds = new java.util.HashSet<>(st.getQuizIds());
                    st.finishQuiz();
                    st.setQuizTimedOut(true);          // 让答题页显示"上一组超时，换了新题"
                    st.reshuffleQuiz(this, oldIds);    // 排除刚放弃这组，抽一组全新题
                    st.setQuizActive(true);
                    st.setQuizIndex(0);
                    st.setQuizTries(0);
                    st.setQuizStartedAt(android.os.SystemClock.uptimeMillis());
                    st.setWatchSeconds(0);
                    launchQuiz();
                    return;
                }
            }
        }

        // 4. 题目页被切走 → 拉回（防止孩子按返回键绕过）
        if (st.isQuizActive() && frontFresh && !onQuiz && watching) {
            Log.i(TAG, "答题中被切回视频 → 拉回题目页");
            launchQuiz();
        }
    }

    /**
     * 【2026-11-30 反向纳管】是否判定"孩子在看电视"。
     * 新逻辑：默认所有前台App都算看电视，只有明确豁免的（桌面/门禁/系统UI/学习App等）
     * 才算没在看。识别不可靠时默认纳管，杜绝"换个没见过的App就绕过门禁"。
     *
     * 启动冷静期：服务刚起来 20 秒内、且前台识别还不可靠时，先不弹题——
     * 避免开机瞬间无障碍还没读到前台，把"桌面"误判成电视立刻弹题。
     * 20 秒后仍读不到则按 fail-safe 纳管（宁可多拦，不可漏拦）。
     */
    private boolean isWatching(String pkg, boolean fresh, long now) {
        if (!fresh && now - serviceStartAt < 20000L) return false; // 开机冷静期
        return GateState.isManaged(pkg, fresh);
    }

    /** 出题（题库空了自动补，自愈） */
    private void pushQuiz() {
        // 【2026-12-20】当日到额锁定：绝不弹题，杜绝答题续命绕过40分钟上限。
        // 放在最前面，任何调用路径（tick / 测试端点）都遵守。
        if (st.isDailyLocked()) {
            Log.i(TAG, "当日已锁定，拒绝弹题");
            return;
        }
        List<String> ids = st.getQuizIds();
        // 【2026-12-09 质检修复】原来只在 ids 为空时抽题：若残留 1~2 个 id，
        // 孩子答对 1~2 题就 unlockByQuiz（本应连对 3 题）。不足一轮一律重抽。
        if (ids.size() < GateState.QUIZ_COUNT) {
            List<JSONObject> all = st.getQuestions(this);
            if (all.isEmpty()) { Log.e(TAG, "题库为空，无法弹题"); return; }
            // 已答对的题不再出现；剩余不足一轮时重置，重新开始下一轮
            java.util.Set<String> mastered = st.getMastered();
            int unmastered = 0;
            for (JSONObject q : all) {
                try { if (!mastered.contains(q.getString("id"))) unmastered++; }
                catch (Exception ignored) {}
            }
            if (unmastered < GateState.QUIZ_COUNT) {
                Log.i(TAG, "未掌握题不足" + unmastered + "道，重置已掌握记录开始新一轮");
                st.clearMastered();
            }
            // 【2026-12-12】统一抽题入口：按 70% 填空 / 30% 选择配额抽，
            // 三级降级保证一定抽满 3 题（原来这里和 reshuffleQuiz 各有一套重复逻辑）。
            ids = st.pickQuizIds(this, null);
            st.setQuizIds(ids);
            if (ids.size() < GateState.QUIZ_COUNT)
                Log.e(TAG, "抽题不足：" + ids.size() + " 道");
        }
        st.setQuizActive(true);
        st.setQuizIndex(0);
        st.setQuizTries(0);
        // 【2026-12-12 修复】做题计时起点用 uptime（活跃时间），与超时判断同源。
        st.setQuizStartedAt(android.os.SystemClock.uptimeMillis());
        st.setWatchSeconds(0);
        launchQuiz();
    }

    private void launchQuiz() {
        Intent i = new Intent(this, QuizActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(i);
    }

    /**
     * 【2026-12-09 根治】护眼"强制关闭"改为弹全屏休息页，不再用 lockNow()。
     * 原因：Android TV 上 device admin 的 lockNow() 会把屏幕锁成"假关机"——
     * 遥控器电源键唤不醒、必须拔电源插头（用户 11-29、12-09 两次实测踩坑）。
     * RestActivity 不拦截电源键，电视可正常休眠唤醒，孩子仍被挡在视频之外。
     */
    private void launchRest() {
        try {
            Intent i = new Intent(this, RestActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
            Log.i(TAG, "已弹护眼休息页（不锁屏）");
        } catch (Exception e) {
            Log.e(TAG, "弹休息页失败，回桌面兜底", e);
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivity(home); } catch (Exception ignored) {}
        }
    }

    /** 仅供测试端点 /api/test/lock 使用：也改为休息页，避免误触发假关机 */
    private void lockNow() {
        launchRest();
    }

    // ---------------- 内嵌 HTTP 服务（纯Socket，Android原生）----------------
    private void startHttpServer() {
        http = new TinyHttpServer(GateState.PORT, new TinyHttpServer.Handler() {
            @Override public Object[] handle(String method, String path, String query, String body) {
                return route(method, path, query, body);
            }
        });
        Thread t = new Thread(new Runnable() {
            @Override public void run() { http.start(); }
        }, "http-server");
        t.setDaemon(true);
        t.start();
    }

    private Object[] resp(int code, String ctype, String body) {
        return new Object[]{code, ctype, body};
    }
    private Object[] json(int code, JSONObject o) {
        return resp(code, "application/json; charset=utf-8", o.toString());
    }

    private boolean authed(String query) {
        return query != null && st != null && query.contains("token=" + st.getToken());
    }

    private Object[] route(String method, String path, String query, String body) {
        if (path.equals("/api/health")) {
            if (!authed(query)) return json(401, err("unauthorized"));
            JSONObject o = new JSONObject();
            try {
                o.put("ok", true);
                o.put("device", "tv");
                o.put("port", GateState.PORT);
                o.put("questions", st.getQuestions(this).size());
                o.put("device_owner", isDeviceOwner());
            } catch (Exception ignored) {}
            return json(200, o);
        }
        if (path.equals("/api/state")) {
            if (!authed(query)) return json(401, err("unauthorized"));
            return json(200, st.snapshot(this));
        }
        if (path.equals("/api/parent/reset")) {
            // 【2026-11-30】复位到未授权初始态，专供测试后清残留 / 家长想重新上锁。
            // 不放行（区别于 approve），清掉 allow_until 让"开机看电视必弹题"恢复。
            if (!authed(query)) return json(401, err("unauthorized"));
            st.resetToLocked();
            JSONObject o = new JSONObject();
            try { o.put("ok", true); o.put("locked", true); }
            catch (Exception ignored) {}
            Log.i(TAG, "复位到未授权初始态（测试残留清理/重新上锁）");
            return json(200, o);
        }
        if (path.equals("/api/parent/approve")) {
            if (!authed(query)) return json(401, err("unauthorized"));
            st.approve();
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(home);
            JSONObject o = new JSONObject();
            try { o.put("ok", true); o.put("minutes", GateState.ALLOW_MINUTES); }
            catch (Exception ignored) {}
            Log.i(TAG, "家长确认，放行" + GateState.ALLOW_MINUTES + "分钟");
            return json(200, o);
        }
        if (path.equals("/api/settings")) {
            if (!authed(query)) return json(401, err("unauthorized"));
            try {
                JSONObject req = new JSONObject(body);
                if (req.has("quiz_timeout_min")) {
                    int m = req.getInt("quiz_timeout_min");
                    if (m != 10 && m != 15 && m != 20 && m != 30)
                        return json(400, err("invalid timeout"));
                    st.setQuizTimeoutMin(m);
                }
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("quiz_timeout_min", st.getQuizTimeoutMin());
                return json(200, o);
            } catch (Exception e) { return json(400, err("bad request")); }
        }
        if (path.equals("/api/quiz/next")) {
            if (!authed(query)) return json(401, err("unauthorized"));
            List<String> ids = st.getQuizIds();
            int idx = st.getQuizIndex();
            if (ids.isEmpty() || idx >= ids.size()) {
                JSONObject o = new JSONObject();
                try { o.put("done", true); } catch (Exception ignored) {}
                return json(200, o);
            }
            JSONObject q = st.findQuestion(this, ids.get(idx));
            if (q == null) {
                JSONObject o = new JSONObject();
                try { o.put("done", true); } catch (Exception ignored) {}
                return json(200, o);
            }
            JSONObject o = new JSONObject();
            try {
                o.put("done", false);
                o.put("index", idx + 1);
                o.put("total", ids.size());
                o.put("prompt", q.getString("prompt"));
                o.put("type", q.optString("type", "choice")); // fill=填空（无选项可猜）
                o.put("options", q.getJSONArray("options"));
                o.put("kind", q.optString("kind", ""));
            } catch (Exception e) { try { o.put("done", true); } catch (Exception ignored) {} }
            return json(200, o);
        }
        if (path.equals("/api/quiz/answer")) {
            if (!authed(query)) return json(401, err("unauthorized"));
            try {
                JSONObject req = new JSONObject(body);
                String ans = req.getString("answer");
                List<String> ids = st.getQuizIds();
                int idx = st.getQuizIndex();
                // 【2026-11-29 修复】无越界保护：状态竞态（家长确认清了quiz）时
                // ids.get(idx) 抛 IndexOutOfBounds → 400，孩子卡在题目页。加范围校验。
                if (ids.isEmpty() || idx < 0 || idx >= ids.size()) {
                    return json(200, err("quiz_not_active"));
                }
                JSONObject q = st.findQuestion(this, ids.get(idx));
                if (q == null) return json(200, err("question_missing"));
                // 【2026-12-12 填空】fill 题提交的是数字串，按 answer_value 比较；
                // choice 题提交的是 A/B/C/D。只用于自检/外部调用，电视 UI 本地判分。
                boolean isFill = "fill".equals(q.optString("type", "choice"));
                String correct = isFill ? String.valueOf(st.answerDigits(q))
                                        : q.getString("answer");
                JSONObject o = new JSONObject();
                if (ans.trim().equals(correct)) {
                    st.addCorrect();
                    try { st.markMastered(ids.get(idx)); } catch (Exception ignored) {}
                    st.setQuizTries(0);
                    st.setQuizIndex(idx + 1);
                    o.put("correct", true);
                    o.put("explanation", q.getString("explanation"));
                    o.put("next", idx + 1 < ids.size());
                    if (idx + 1 >= ids.size()) st.unlockByQuiz();
                } else {
                    st.addWrong();
                    st.setQuizTries(st.getQuizTries() + 1);
                    JSONArray hints = q.getJSONArray("hints");
                    int hi = Math.min(st.getQuizTries() - 1, hints.length() - 1);
                    o.put("correct", false);
                    o.put("tries", st.getQuizTries());
                    o.put("hint", hi >= 0 ? hints.getString(hi) : "再想想");
                }
                return json(200, o);
            } catch (Exception e) { return json(400, err("bad request")); }
        }
        if (path.equals("/api/test/lock")) {
            if (!authed(query)) return json(401, err("unauthorized"));
            Log.w(TAG, "测试触发锁屏");
            lockNow();
            JSONObject o = new JSONObject();
            try { o.put("ok", true); o.put("admin_active", isAdminActive()); }
            catch (Exception ignored) {}
            return json(200, o);
        }
        if (path.equals("/api/test/quiz")) {
            if (!authed(query)) return json(401, err("unauthorized"));
            pushQuiz();
            JSONObject o = new JSONObject();
            try { o.put("ok", true); } catch (Exception ignored) {}
            return json(200, o);
        }
        if (path.equals("/api/test/quiztimeout")) {
            if (!authed(query)) return json(401, err("unauthorized"));
            // 【2026-12-18】测试：把做题计时起点设成"已超时"，让真实 tick 路径
            // 处理超时（验证"换题不护眼"新逻辑）。先确保有活跃题目。
            Log.w(TAG, "测试：模拟做题已超时");
            if (!st.isQuizActive()) pushQuiz();
            st.setQuizStartedAt(android.os.SystemClock.uptimeMillis()
                    - (st.getQuizTimeoutMin() + 1) * 60000L);
            JSONObject o = new JSONObject();
            try {
                o.put("ok", true);
                o.put("quiz_ids_before", String.join(",", st.getQuizIds()));
                o.put("timeout_min", st.getQuizTimeoutMin());
            } catch (Exception ignored) {}
            return json(200, o);
        }
        if (path.equals("/api/test/reststale")) {
            if (!authed(query)) return json(401, err("unauthorized"));
            // 【2026-12-12】测试：写一个"已过期"的护眼态，验证 tick 每轮自动恢复
            Log.w(TAG, "测试写入过期护眼态");
            st.setForcedOffAt(System.currentTimeMillis() - GateState.REST_MS - 1000);
            st.setForceReason("测试：模拟护眼休息已过期");
            JSONObject o = new JSONObject();
            try { o.put("ok", true); o.put("rest_minutes", GateState.REST_MINUTES); }
            catch (Exception ignored) {}
            return json(200, o);
        }
        if (path.equals("/api/test/dailylimit_arm")) {
            if (!authed(query)) return json(401, err("unauthorized"));
            // 【2026-12-20】测试：把当日累计设到"差5秒到额"并放行，让真实 tick 在
            // watching 时自然累加触发锁当天（测的是真实链路，不是绕过）。调用方需让
            // 电视前台处于被纳管 App 并等约10秒，再读 /api/state 验证 daily_locked。
            Log.w(TAG, "测试：当日累计置为到额前5秒并放行");
            st.setAllowUntil(System.currentTimeMillis() + GateState.ALLOW_MINUTES * 60L * 1000);
            st.setDailyLocked(false);
            st.setWatchSeconds(0);
            st.setTodayWatchSeconds(GateState.DAILY_LIMIT_SEC - 5);
            JSONObject o = new JSONObject();
            try {
                o.put("ok", true);
                o.put("today_watch_seconds", st.getTodayWatchSeconds());
                o.put("daily_limit_sec", GateState.DAILY_LIMIT_SEC);
            } catch (Exception ignored) {}
            return json(200, o);
        }
        if (path.equals("/parent")) {
            if (!authed(query)) return resp(401, "text/plain; charset=utf-8", "unauthorized");
            return resp(200, "text/html; charset=utf-8", parentHtml());
        }
        // 【2026-12-09 质检修复·安全】根路径原来直接回 "Use /parent?token=xxx"，
        // 局域网内任何设备（包括电视自带浏览器 127.0.0.1:9131）都能拿到 token，
        // 孩子即可自行 /api/parent/approve 放行。现在根路径不返回任何凭据。
        return resp(200, "text/plain; charset=utf-8", "TVGate running on TV.");
    }

    private boolean isDeviceOwner() {
        DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        return dpm != null && dpm.isDeviceOwnerApp(getPackageName());
    }
    private boolean isAdminActive() {
        DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        ComponentName admin = new ComponentName(this, GateDeviceAdmin.class);
        return dpm != null && dpm.isAdminActive(admin);
    }

    private JSONObject err(String m) {
        JSONObject o = new JSONObject();
        try { o.put("error", m); } catch (Exception ignored) {}
        return o;
    }

    private String parentHtml() {
        return "<!DOCTYPE html><html><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
            + "<title>TVGate 家长控制台</title><style>"
            + "body{font-family:-apple-system,sans-serif;background:#eef2f6;color:#1b2733;margin:0;padding:20px;}"
            + "h1{font-size:22px;margin:0 0 16px;} .card{background:#fff;border-radius:14px;padding:20px;margin-bottom:16px;box-shadow:0 2px 12px #0001;}"
            + "button{background:#35526f;color:#fff;border:0;border-radius:10px;padding:14px 24px;font-size:17px;width:100%;}"
            + "select{font-size:16px;padding:10px;border-radius:8px;border:1px solid #ccd;} .big{font-size:26px;font-weight:600;}"
            + ".ok{color:#b23;} .muted{color:#667;} .row{display:flex;justify-content:space-between;padding:6px 0;}"
            + "</style></head><body><h1>TVGate · 家长控制台</h1>"
            + "<div class='card' id='s'>加载中…</div>"
            + "<div class='card'><button onclick='approve()'>确认作业已完成 · 放行30分钟</button></div>"
            + "<div class='card'><div>做题超时 → 护眼休息" + GateState.REST_MINUTES + "分钟后自动恢复（不关电视）</div>"
            + "<select id='tm' onchange='setTimeoutMin()'><option>10</option><option>15</option><option>20</option><option>30</option></select></div>"
            + "<script>var T='" + st.getToken() + "';"
            + "function api(p,opt){return fetch(p+'?token='+T,opt).then(r=>r.json());}"
            + "function load(){api('/api/state').then(d=>{"
            + "var allowed=d.allowed?'已授权':'未授权';var left=d.allowed?Math.ceil((d.allow_until-Date.now())/60000)+'分钟':'—';"
            + "document.getElementById('s').innerHTML='<div class=big>'+allowed+'</div>'"
            + "+'<div class=row><span>剩余放行</span><span>'+left+'</span></div>'"
            + "+'<div class=row><span>观影计时</span><span>'+Math.floor(d.watch_seconds/60)+'分'+d.watch_seconds%60+'秒</span></div>'"
            + "+'<div class=row><span>今日累计</span><span>'+Math.floor(d.today_watch_seconds/60)+' / '+d.daily_limit_min+' 分钟</span></div>'"
            + "+(d.daily_locked?'<div class=ok>今日已看满'+d.daily_limit_min+'分钟，已锁定不能再看（家长放行或明天自动恢复）</div>':'')"
            + "+'<div class=row><span>今日答对/答错</span><span>'+d.today_correct+' / '+d.today_wrong+'</span></div>'"
            + "+'<div class=row><span>题库</span><span>'+d.question_count+'道</span></div>'"
            + "+'<div class=row><span>已掌握(不再出)</span><span>'+d.mastered_count+'道</span></div>'"
            + "+(d.forced_off_at>0?'<div class=ok>护眼休息中（约'+Math.max(0,d.rest_minutes-Math.floor((Date.now()-d.forced_off_at)/60000))+'分钟后自动恢复）：'+d.force_reason+'</div>':'');"
            + "document.getElementById('tm').value=d.quiz_timeout_min;});}"
            + "function approve(){api('/api/parent/approve',{method:'POST'}).then(()=>load());}"
            + "function setTimeoutMin(){api('/api/settings',{method:'POST',headers:{'Content-Type':'application/json'},"
            + "body:JSON.stringify({quiz_timeout_min:parseInt(document.getElementById('tm').value)})});}"
            + "load();setInterval(load,5000);</script></body></html>";
    }
}

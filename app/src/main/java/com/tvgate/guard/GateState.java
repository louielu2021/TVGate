package com.tvgate.guard;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 门禁状态：全部存本地 SharedPreferences，不依赖电脑。
 */
public class GateState {
    /**
     * 家长页/API 访问口令：首次启动随机生成并持久化，之后固定复用。
     * 开源版刻意不硬编码口令（避免所有使用者共用一把钥匙）。
     * 生成用 UUID 随机串，等价于 secrets.token_urlsafe；存在本机 SharedPreferences，
     * 卸载重装会重新生成。家长在电视端"家长页"或启动日志里查看当前口令。
     */
    public String getToken() {
        String t = sp.getString("access_token", "");
        if (t == null || t.isEmpty()) {
            t = java.util.UUID.randomUUID().toString().replace("-", "")
                 + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            sp.edit().putString("access_token", t).apply();
        }
        return t;
    }
    public static final int PORT = 9131;

    // 默认规则
    public static final int ALLOW_MINUTES = 30;      // 家长确认放行时长
    public static final int QUIZ_UNLOCK_MINUTES = 15; // 连续答对3题后的放行时长
    public static final int WATCH_TRIGGER_SEC = 480; // 看满8分钟弹题
    public static final int QUIZ_COUNT = 3;          // 每次弹3题
    public static final int DEFAULT_QUIZ_TIMEOUT_MIN = 15; // 做题超时默认15分钟
    public static final int REST_MINUTES = 15; // 护眼休息时长：到期自动恢复待答题（2026-12-12 修复）
    // 【2026-12-20 用户拍板】当日累计观看硬上限40分钟：防"答题续命无限看"。
    // 与 WATCH_TRIGGER_SEC(看8分钟弹题) 完全不同：watch_seconds 每次放行清零（本轮计时），
    // today_watch_seconds 只在跨天清零（当日累计，真实观看时长），答题放行不清零。
    // 到额 → capDay() 锁当天：不再弹题、不给答题续命、不能看，除非家长放行或次日自动重置。
    public static final int DAILY_LIMIT_MIN = 40;
    public static final long DAILY_LIMIT_SEC = DAILY_LIMIT_MIN * 60L;

    // 【2026-11-30 反向纳管，逻辑重构】
    // 旧逻辑是"命中视频白名单才算看电视"——新装视频App不在白名单就漏判，
    // 用户质疑"为什么要看每一个APP？新装的APP就不行了吗？"——质疑成立。
    // 新逻辑反过来：默认所有前台App都算"看电视"，只豁免极少数"明确不是儿童娱乐"的：
    //   门禁自己(题目页) / 桌面launcher / 系统UI / 设置 / 输入法 / 语音助手 / 维护工具 / 已知学习App。
    // 任何新装App自动被纳管，不用再追着补白名单；识别不可靠时(normal=false)也默认纳管，防绕过。
    public static final String[] EXEMPT_HINTS = {
        "com.tvgate.guard",        // 门禁自己（题目页/休息页；v1/v2 前缀都覆盖）
        "app.orchard.tv",          // TCL 桌面 launcher（2026-11-30 实测前台）
        "com.android.launcher",    // 标准 Android 桌面兜底
        "com.tcl.launcher",        // TCL 桌面兜底
        "com.android.systemui",    // 系统UI
        "com.android.settings",    // 系统设置
        "com.tcl.settings",        // 【2026-12-09 实测】TCL 设置 com.tcl.settings/.ui.MainActivity；
                                   // 不豁免会被判"在看电视"，家长进设置被反复弹回主页
        "com.android.tv.settings", // Android TV 标准设置兜底
        "com.tcl.initsetup",       // 初始设置向导
        "com.tcl.packageinstaller",// 安装器（家长装 App 不该被门禁打断）
        "com.android.inputmethod", // 输入法
        "com.sohu.inputmethod",    // 搜狗输入法
        "com.iflytek.xiri",        // 讯飞语音助手（系统级，实测已装）
        "com.tailscale.ipn",       // 维护工具，非儿童娱乐
        "com.hongen.app.word.ott"  // 识字学习App（学习不算看电视）
    };

    /** 该前台是否应被门禁纳管。fresh=前台识别是否新鲜可靠。 */
    public static boolean isManaged(String pkg, boolean fresh) {
        if (!fresh) return true;                 // 识别不可靠 → 默认纳管（fail-safe，防绕过）
        if (pkg == null || pkg.isEmpty()) return true;
        String p = pkg.toLowerCase(Locale.getDefault());
        for (String h : EXEMPT_HINTS) if (p.contains(h)) return false; // 明确豁免
        return true;                             // 其余一律纳管（含新装 App）
    }

    private final SharedPreferences sp;
    private List<JSONObject> questions;

    public GateState(Context ctx) {
        sp = ctx.getSharedPreferences("gate", Context.MODE_PRIVATE);
    }

    private String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date());
    }

    /** 跨天重置当日统计 */
    public void rolloverIfNeeded() {
        String d = sp.getString("date", "");
        if (!d.equals(today())) {
            sp.edit()
               .putString("date", today())
               .putInt("today_correct", 0)
               .putInt("today_wrong", 0)
               .putLong("watch_seconds", 0)
               .putLong("today_watch_seconds", 0)   // 【2026-12-20】当日累计观看时长，跨天清零
               .putBoolean("daily_locked", false)   // 【2026-12-20】当日到额锁定，跨天解除
               .putInt("wrong_streak", 0)
               .apply();
        }
    }

    /**
     * 【2026-12-09 修复】开机/服务启动时清掉过期的护眼休息态。
     * forced_off_at 存在 SharedPreferences，断电重启不会消失：实测 21:58 的残留
     * 跨开机仍在，服务一直挂着"护眼休息态"，家长进 TCL 设置被每5秒拉回桌面
     * （用户报"还没到设置又返回第一页面，多次如此"）。
     * 语义：护眼休息是当次惩罚，超过 30 分钟后开机自动解除，不需家长手动 reset；
     * 30 分钟内重启仍保留，防孩子靠重启绕过。
     */
    public static final long REST_MS = REST_MINUTES * 60L * 1000;
    /**
     * 【2026-12-12 修复】护眼休息到期 → 自动恢复到"待答题"状态。
     * 旧版只在服务启动时检查一次、阈值30分钟；服务常驻一整天不重启就永远不清——
     * 实测今早09:14触发、09:58仍挂着，孩子开机即被挡（用户报"护眼已到看不了"）。
     * 现在 tick 每轮（约5秒）都调用：休息满 REST_MINUTES 就自动 clearForce。
     * 注意：clearForce 只清 forced_off，**不放行**——孩子再打开视频会重新弹题，
     * 守住"答不出就是不能看"。重启不能提前解除（按触发时间戳算）。
     */
    public boolean clearStaleForcedOff() {
        // 【2026-12-20】当日到额锁定不按"护眼15分钟"自动解除：
        // 到额锁定是"今天不能再看"，不是休息一会儿就好。只能家长放行或次日跨天解除。
        // 否则 forced_off_at 被清0 → 孩子又能看 → 40分钟上限形同虚设。
        if (isDailyLocked()) return false;
        long t = getForcedOffAt();
        if (t <= 0 || System.currentTimeMillis() - t < REST_MS) return false;
        String reason = getForceReason();
        clearForce();
        android.util.Log.i("TVGate", "护眼休息已满" + REST_MINUTES
                + "分钟，自动恢复待答题（未放行，原原因：" + reason + "）");
        return true;
    }

    public long getAllowUntil() { return sp.getLong("allow_until", 0); }
    public void setAllowUntil(long v) { sp.edit().putLong("allow_until", v).apply(); }

    public long getWatchSeconds() { return sp.getLong("watch_seconds", 0); }
    public void setWatchSeconds(long v) { sp.edit().putLong("watch_seconds", v).apply(); }
    public void addWatchSeconds(long v) {
        sp.edit().putLong("watch_seconds", getWatchSeconds() + v).apply();
    }

    // ===== 【2026-12-20】当日累计观看硬上限 =====
    /** 当日累计真实观看秒数：只在跨天清零；答题放行/家长放行都不清零。 */
    public long getTodayWatchSeconds() { return sp.getLong("today_watch_seconds", 0); }
    public void setTodayWatchSeconds(long v) { sp.edit().putLong("today_watch_seconds", v).apply(); }
    public void addTodayWatchSeconds(long v) {
        sp.edit().putLong("today_watch_seconds", getTodayWatchSeconds() + v).apply();
    }
    /** 当日是否已到额锁定（到额后不给看、不给答题续命，除非家长放行或次日）。 */
    public boolean isDailyLocked() { return sp.getBoolean("daily_locked", false); }
    public void setDailyLocked(boolean v) { sp.edit().putBoolean("daily_locked", v).apply(); }
    /**
     * 当日累计到额 → 锁当天：立即收回放行、停答题、进护眼页（大字写明已看满40分钟）。
     * 关键：只清 allow_until / quiz，绝不清 today_watch_seconds（否则又能量复计算）。
     * 家长放行 approve() 是唯一人工解锁入口；次日 rollover 自动解锁。
     */
    public void capDay(long nowMs, String reason) {
        sp.edit()
          .putLong("allow_until", 0)
          .putBoolean("daily_locked", true)
          .putLong("forced_off_at", nowMs)
          .putString("force_reason", reason)
          .apply();
        finishQuiz();
    }

    public boolean isQuizActive() { return sp.getBoolean("quiz_active", false); }
    public void setQuizActive(boolean v) { sp.edit().putBoolean("quiz_active", v).apply(); }

    public int getQuizTimeoutMin() { return sp.getInt("quiz_timeout_min", DEFAULT_QUIZ_TIMEOUT_MIN); }
    public void setQuizTimeoutMin(int v) { sp.edit().putInt("quiz_timeout_min", v).apply(); }

    public long getQuizStartedAt() { return sp.getLong("quiz_started_at", 0); }
    public void setQuizStartedAt(long v) { sp.edit().putLong("quiz_started_at", v).apply(); }

    public int getQuizIndex() { return sp.getInt("quiz_index", 0); }
    public void setQuizIndex(int v) { sp.edit().putInt("quiz_index", v).apply(); }

    public int getQuizTries() { return sp.getInt("quiz_tries", 0); }
    public void setQuizTries(int v) { sp.edit().putInt("quiz_tries", v).apply(); }

    // 【2026-12-18】超时换题标记：上一组因为15分钟没答被作废、换了新题。
    // 答题页读到它就在提示区写明原因和出路，读完即清（避免旧提示残留到下一组）。
    public boolean isQuizTimedOut() { return sp.getBoolean("quiz_timed_out", false); }
    public void setQuizTimedOut(boolean v) { sp.edit().putBoolean("quiz_timed_out", v).apply(); }

    /** 【2026-12-09 防瞎选】本轮连续答错次数：答对清零，累计到阈值直接护眼，防无限蒙 */
    public static final int WRONG_STREAK_LIMIT = 5;
    public int getWrongStreak() { return sp.getInt("wrong_streak", 0); }
    public void setWrongStreak(int v) { sp.edit().putInt("wrong_streak", v).apply(); }

    public int getTodayCorrect() { return sp.getInt("today_correct", 0); }
    public int getTodayWrong() { return sp.getInt("today_wrong", 0); }
    public void addCorrect() { sp.edit().putInt("today_correct", getTodayCorrect() + 1).apply(); }
    public void addWrong() { sp.edit().putInt("today_wrong", getTodayWrong() + 1).apply(); }

    public long getForcedOffAt() { return sp.getLong("forced_off_at", 0); }
    public void setForcedOffAt(long v) { sp.edit().putLong("forced_off_at", v).apply(); }
    public String getForceReason() { return sp.getString("force_reason", ""); }
    public void setForceReason(String v) { sp.edit().putString("force_reason", v).apply(); }

    public void clearForce() {
        sp.edit().putLong("forced_off_at", 0).putString("force_reason", "").apply();
    }

    /**
     * 【2026-11-30】复位到"未授权、等待答题"的初始态。
     * 与 approve() 的区别：approve 会放行30分钟（测试后用它"清残留"反而留下放行，
     * 导致孩子开机看电视不弹题——2026-11-30 晚事故）。resetToLocked 不放行，
     * 清掉 allow_until/watch_seconds/quiz/锁屏残留，让门禁恢复"看电视必弹题"。
     * 已掌握题(mastered_ids)保留，不丢孩子的学习记录。
     */
    public void resetToLocked() {
        sp.edit()
          .putLong("allow_until", 0)
          .putLong("watch_seconds", 0)
          .putLong("today_watch_seconds", 0)   // 【2026-12-20】测试复位/重新上锁：当日累计也清零
          .putBoolean("daily_locked", false)
          .putBoolean("quiz_active", false)
          .putInt("quiz_index", 0)
          .putInt("quiz_tries", 0)
          .putInt("wrong_streak", 0)
          .putLong("quiz_started_at", 0)
          .putLong("forced_off_at", 0)
          .putString("force_reason", "")
          .apply();
        clearQuizIds();
    }

    /** 家长确认：放行，清quiz */
    public void approve() {
        rolloverIfNeeded();
        sp.edit()
          .putLong("parent_approved_at", System.currentTimeMillis())
          .putLong("allow_until", System.currentTimeMillis() + ALLOW_MINUTES * 60L * 1000)
          .putLong("watch_seconds", 0)
          .putLong("today_watch_seconds", 0)   // 【2026-12-20】家长确认=新一轮授权：当日累计重新计
          .putBoolean("daily_locked", false)   // 家长可解除当日到额锁定（家长权威）
          .putBoolean("quiz_active", false)
          .putInt("quiz_index", 0)
          .putInt("quiz_tries", 0)
          .putInt("wrong_streak", 0)
          .putLong("quiz_started_at", 0)
          .putLong("forced_off_at", 0)
          .putString("force_reason", "")
          .apply();
        clearQuizIds();
    }

    /** 连续答对3题放行15分钟：恢复观看权限并重置观影计时（做题即解锁） */
    public void unlockByQuiz() {
        rolloverIfNeeded();
        // 【2026-12-20 防御】当日已到额锁定 → 答对也不放行，否则孩子答题续命绕过40分钟上限。
        if (isDailyLocked()) { finishQuiz(); return; }
        sp.edit()
          .putLong("allow_until", System.currentTimeMillis() + QUIZ_UNLOCK_MINUTES * 60L * 1000)
          .putLong("watch_seconds", 0)
          .apply();
        finishQuiz();
    }

    /** 已掌握题：答对过的题不再出现 */
    public java.util.Set<String> getMastered() {
        java.util.Set<String> out = new java.util.HashSet<>();
        String s = sp.getString("mastered_ids", "");
        if (s != null && !s.isEmpty())
            for (String x : s.split(",")) if (!x.isEmpty()) out.add(x);
        return out;
    }
    public void markMastered(String id) {
        java.util.Set<String> m = getMastered();
        m.add(id);
        sp.edit().putString("mastered_ids", String.join(",", m)).apply();
    }
    public int masteredCount() { return getMastered().size(); }
    public void clearMastered() { sp.edit().putString("mastered_ids", "").apply(); }

    /** 结束本轮答题 */
    public void finishQuiz() {
        sp.edit()
          .putBoolean("quiz_active", false)
          .putInt("quiz_index", 0)
          .putInt("quiz_tries", 0)
          .putInt("wrong_streak", 0)
          .putLong("quiz_started_at", 0)
          .apply();
        clearQuizIds();
    }

    public List<String> getQuizIds() {
        String s = sp.getString("quiz_ids", "");
        List<String> out = new ArrayList<>();
        if (s != null && !s.isEmpty()) {
            for (String x : s.split(",")) if (!x.isEmpty()) out.add(x);
        }
        return out;
    }
    public void setQuizIds(List<String> ids) {
        sp.edit().putString("quiz_ids", String.join(",", ids)).apply();
    }
    public void clearQuizIds() { sp.edit().putString("quiz_ids", "").apply(); }

    /** 加载题库（assets） */
    public List<JSONObject> getQuestions(Context ctx) {
        if (questions != null) return questions;
        questions = new ArrayList<>();
        try {
            InputStream is = ctx.getAssets().open("questions.json");
            byte[] buf = new byte[is.available()];
            is.read(buf);
            is.close();
            JSONObject root = new JSONObject(new String(buf, StandardCharsets.UTF_8));
            JSONArray arr = root.getJSONArray("questions");
            for (int i = 0; i < arr.length(); i++) questions.add(arr.getJSONObject(i));
        } catch (Exception e) {
            android.util.Log.e("TVGate", "加载题库失败", e);
        }
        return questions;
    }

    /** 按id找题 */
    public JSONObject findQuestion(Context ctx, String id) {
        for (JSONObject q : getQuestions(ctx)) {
            try { if (id.equals(q.getString("id"))) return q; } catch (Exception ignored) {}
        }
        return null;
    }

    /**
     * 【2026-12-12 填空题】每组的题型配额，目标长期填空 70% / 选择 30%。
     * 题库本身 fill 108 : choice 47 ≈ 70:30；但每次只抽 3 题，纯随机会让某组
     * 全是选择（孩子刚好那组就不用思考了）。所以按 10 组为一个循环：
     *   1 组 3 填空 + 9 组 (2 填空 + 1 选择) = 21 填空 / 30 题 = 70% 整。
     * round 持久化在 quiz_round，每次抽新组 +1。
     */
    public static int fillQuota(int round) {
        return (round % 10 == 0) ? 3 : 2;
    }

    private static List<JSONObject> poolOf(List<JSONObject> all, java.util.Set<String> mastered,
                                           java.util.Set<String> exclude, int level, String type) {
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject q : all) {
            try {
                String id = q.getString("id");
                if (level < 2 && exclude != null && exclude.contains(id)) continue;
                if (level < 1 && mastered.contains(id)) continue;
                if (type != null && !type.equals(q.optString("type", "choice"))) continue;
                out.add(q);
            } catch (Exception ignored) {}
        }
        return out;
    }

    private static int countType(List<JSONObject> list, String type) {
        int n = 0;
        for (JSONObject q : list) if (type.equals(q.optString("type", "choice"))) n++;
        return n;
    }

    private static void takeRandom(List<JSONObject> picked, java.util.Set<String> used,
                                   List<JSONObject> pool, int n, java.util.Random r) {
        if (n <= 0) return;
        List<JSONObject> avail = new ArrayList<>();
        for (JSONObject q : pool) {
            try { if (!used.contains(q.getString("id"))) avail.add(q); } catch (Exception ignored) {}
        }
        java.util.Collections.shuffle(avail, r);
        for (int i = 0; i < n && i < avail.size(); i++) {
            try {
                String id = avail.get(i).getString("id");
                picked.add(avail.get(i));
                used.add(id);
            } catch (Exception ignored) {}
        }
    }

    /**
     * 【2026-12-12】统一抽题入口（原 pushQuiz / reshuffleQuiz 各有一套重复逻辑，
     * 两处口径不一致正是会坑人的地方，合并成这一处）。
     * 三级降级，保证一定能抽满 QUIZ_COUNT 题：
     *   0 级=未掌握且非刚错组；1 级=允许已掌握；2 级=连刚错组也允许
     *   → 仍不满（题库某题型太少）则无视题型补满。
     * 组内顺序最后再打乱，避免"填空总在前两题"。
     */
    public List<String> pickQuizIds(Context ctx, java.util.Set<String> excludeIds) {
        List<JSONObject> all = getQuestions(ctx);
        List<String> ids = new ArrayList<>();
        if (all.isEmpty()) return ids;
        java.util.Set<String> mastered = getMastered();
        int round = sp.getInt("quiz_round", 0);
        int fillNeed = fillQuota(round);
        int choiceNeed = QUIZ_COUNT - fillNeed;
        java.util.Random r = new java.util.Random();
        List<JSONObject> picked = new ArrayList<>();
        java.util.Set<String> used = new java.util.HashSet<>();

        for (int level = 0; level <= 2 && picked.size() < QUIZ_COUNT; level++) {
            int fHave = countType(picked, "fill");
            int cHave = countType(picked, "choice");
            takeRandom(picked, used, poolOf(all, mastered, excludeIds, level, "fill"),
                       fillNeed - fHave, r);
            takeRandom(picked, used, poolOf(all, mastered, excludeIds, level, "choice"),
                       choiceNeed - cHave, r);
        }
        if (picked.size() < QUIZ_COUNT) {
            takeRandom(picked, used, poolOf(all, mastered, excludeIds, 3, null),
                       QUIZ_COUNT - picked.size(), r);
        }
        java.util.Collections.shuffle(picked, r);
        for (JSONObject q : picked) {
            try { ids.add(q.getString("id")); } catch (Exception ignored) {}
        }
        sp.edit().putInt("quiz_round", round + 1).apply();
        android.util.Log.i("TVGate", "抽题：第" + (round + 1) + "组 配额填空" + fillNeed
                + "/选择" + choiceNeed + " → 实际 " + describeTypes(ctx, ids));
        return ids;
    }

    /** 诊断用：把 id 列表打成 "填,填,选" 便于日志/自检核对比例 */
    public String describeTypes(Context ctx, List<String> ids) {
        StringBuilder sb = new StringBuilder();
        for (String id : ids) {
            JSONObject q = findQuestion(ctx, id);
            String t = q == null ? "?" : q.optString("type", "choice");
            if (sb.length() > 0) sb.append(",");
            sb.append("fill".equals(t) ? "填" : "选");
        }
        return sb.toString();
    }

    /**
     * 【2026-12-09 防瞎选】从题库抽"未掌握"的新题组，替换当前整组。
     * 答错一次就调用它整组换掉：孩子无法在同一道题上 A→B→C→D 穷举。
     * 同时把 quiz_index / quiz_tries 清零，逼孩子从新的一组第1题重新连续答对。
     * @param excludeIds 当前这组将被作废的题 id（尽量不再抽到）
     */
    public void reshuffleQuiz(Context ctx, java.util.Set<String> excludeIds) {
        List<String> ids = pickQuizIds(ctx, excludeIds);
        sp.edit()
          .putString("quiz_ids", String.join(",", ids))
          .putInt("quiz_index", 0)      // 回到第1题
          .putInt("quiz_tries", 0)      // 提示清零
          // 【2026-12-12 修复】换题=重开一道题的做题时限：计时起点归零到当前活跃时间。
          // 否则计时从整轮第一题累计，孩子答错跳到新题时可能已被判"做题超时"。
          .putLong("quiz_started_at", android.os.SystemClock.uptimeMillis())
          .apply();
    }

    /** 取当前题的正确答案数字串（填空题判分用；题库 155 题答案均为整数） */
    public String answerDigits(JSONObject q) {
        if (q == null) return null;
        try {
            if (q.has("answer_value")) {
                double v = q.optDouble("answer_value", Double.NaN);
                if (!Double.isNaN(v))
                    return (v == Math.floor(v)) ? String.valueOf((long) v) : String.valueOf(v);
            }
        } catch (Exception ignored) {}
        // 兜底：老题只有 options 时从正确选项文字里取数字
        try {
            JSONObject correctOpt = null;
            JSONArray arr = q.getJSONArray("options");
            String key = q.getString("answer");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                if (key.equals(o.getString("key"))) { correctOpt = o; break; }
            }
            if (correctOpt == null) return null;
            String text = correctOpt.getString("text");
            java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\d+(?:\\.\\d+)?").matcher(text);
            return m.find() ? m.group() : null;
        } catch (Exception e) { return null; }
    }

    /** 状态快照（给家长页/API） */
    public JSONObject snapshot(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            o.put("date", sp.getString("date", today()));
            o.put("allow_until", getAllowUntil());
            o.put("allowed", System.currentTimeMillis() < getAllowUntil());
            o.put("watch_seconds", getWatchSeconds());
            // 【2026-12-20】当日累计观看上限自检字段
            o.put("today_watch_seconds", getTodayWatchSeconds());
            o.put("daily_limit_min", DAILY_LIMIT_MIN);
            o.put("daily_locked", isDailyLocked());
            o.put("quiz_active", isQuizActive());
            o.put("quiz_index", getQuizIndex());
            o.put("quiz_timeout_min", getQuizTimeoutMin());
            o.put("rest_minutes", REST_MINUTES);
            o.put("quiz_started_at", getQuizStartedAt());
            o.put("today_correct", getTodayCorrect());
            o.put("today_wrong", getTodayWrong());
            o.put("forced_off_at", getForcedOffAt());
            o.put("force_reason", getForceReason());
            o.put("question_count", getQuestions(ctx).size());
            // 【2026-12-12 填空】自检字段：题库题型比例 + 当前这组题型（如 "填,填,选"）
            // unmastered_* = 还没做过/没答对过的池子里填空与选择各多少——决定孩子
            // 接下来实际会遇到什么题（已掌握 100+ 题时，未掌握池才是真实体验）。
            int nFill = 0, nChoice = 0, umFill = 0, umChoice = 0;
            java.util.Set<String> mastered = getMastered();
            for (JSONObject q : getQuestions(ctx)) {
                boolean isFillQ = "fill".equals(q.optString("type", "choice"));
                if (isFillQ) nFill++; else nChoice++;
                try {
                    if (!mastered.contains(q.getString("id"))) {
                        if (isFillQ) umFill++; else umChoice++;
                    }
                } catch (Exception ignored) {}
            }
            o.put("fill_count", nFill);
            o.put("choice_count", nChoice);
            o.put("unmastered_fill", umFill);
            o.put("unmastered_choice", umChoice);
            try { o.put("quiz_types", describeTypes(ctx, getQuizIds())); } catch (Exception ignored) {}
            o.put("mastered_count", masteredCount());
            o.put("wrong_streak", getWrongStreak());
            // 【自检字段】让电脑侧只读探测能确认"前台识别 + 纳管判断"，不再靠猜
            o.put("front_pkg", GateAccessibility.getFrontPkg());
            o.put("front_fresh", GateAccessibility.isFresh());
            o.put("managed", isManaged(GateAccessibility.getFrontPkg(),
                                       GateAccessibility.isFresh()));
        } catch (Exception e) { android.util.Log.e("TVGate", "snapshot错误", e); }
        return o;
    }
}

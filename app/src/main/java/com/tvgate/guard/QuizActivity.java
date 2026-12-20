package com.tvgate.guard;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * 全屏答题（2026-12-09 防瞎选重构）：
 *   - 选项顺序每次随机打乱：孩子记住"答案总是C"无效。
 *   - 答错一次 → 整组题立即作废（状态层）、连对清零，但**页面停在这一题**：
 *     放大显示"答错了 + 思路"，选项标灰锁定，孩子按【确认】才换下一题
 *     （20 秒不按自动换）。这样孩子看得懂发生了什么，也不会原地重猜同一题。
 *   - 连续答错5次 → 护眼休息：防止无限蒙题。
 *   - 答错只给思路骨架（题库保证提示不含最终答案），不给答案。
 *   - 必须连续答对3题才放行；答错任何一题都要重新连对。
 * 交互不变：方向键移动焦点、OK提交、数字键1-4直选（已实测可用）。
 */
public class QuizActivity extends Activity {
    private GateState st;
    private TextView tvHead, tvPrompt, tvHint, tvCount, tvProgress;
    private LinearLayout optsBox;
    private Button[] optBtns;
    private Button btnNext;
    private int sel = 0;
    private List<String> keys = new ArrayList<>();
    private List<String> texts = new ArrayList<>();
    private String correct;
    private JSONObject currentQ;
    private String shownId = "";
    private boolean switching = false; // 答错后正在换题，屏蔽按键防连点
    private boolean waitingNext = false; // 讲解态：已作废，等孩子按确认换新题
    private Runnable autoNext;
    // 【2026-12-12 填空】题型与数字输入状态
    private boolean isFill = false;
    private String input = "";
    private TextView tvAnswer;
    private Button[] numBtns;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        st = new GateState(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF1b2733);
        root.setPadding(80, 44, 80, 24);

        tvHead = new TextView(this);
        // 【2026-12-18】把"出路"写明白：不会做可以找爸爸妈妈，别让孩子困在题目页。
        tvHead.setText("数学时间 · 连对3题看15分钟\n不会做？按返回键找爸爸妈妈放行");
        tvHead.setTextColor(0xFFffd166);
        tvHead.setTextSize(26);
        root.addView(tvHead);

        tvCount = new TextView(this);
        tvCount.setTextColor(0xFF8fa8c2);
        tvCount.setTextSize(20);
        root.addView(tvCount);

        tvPrompt = new TextView(this);
        tvPrompt.setTextSize(40);
        tvPrompt.setTextColor(0xFFe8eef5);
        tvPrompt.setPadding(0, 18, 0, 12);
        root.addView(tvPrompt, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 【2026-12-12 填空】答案输入显示区：只在填空题出现，紧贴题面下方。
        // 遥控器没有数字键，所以下面 optsBox 会变成 3×3 数字键盘 + 退格 + 提交。
        tvAnswer = new TextView(this);
        tvAnswer.setTextSize(46);
        tvAnswer.setTextColor(0xFFffd166);
        tvAnswer.setGravity(android.view.Gravity.CENTER);
        tvAnswer.setMinHeight(92);
        tvAnswer.setVisibility(android.view.View.GONE);
        root.addView(tvAnswer);

        tvHint = new TextView(this);
        tvHint.setTextSize(22);
        tvHint.setTextColor(0xFF9fd3a0);
        tvHint.setMinHeight(90);
        root.addView(tvHint);

        optsBox = new LinearLayout(this);
        optsBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(optsBox, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f));

        btnNext = new Button(this);
        btnNext.setText("下一题  ▶  按确认");
        btnNext.setTextSize(28);
        btnNext.setAllCaps(false);
        btnNext.setTextColor(0xFFFFFFFF);
        btnNext.setBackgroundColor(0xFF35526f);
        btnNext.setVisibility(android.view.View.GONE);
        btnNext.setOnClickListener(v -> goNext());
        root.addView(btnNext, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tvProgress = new TextView(this);
        tvProgress.setTextColor(0xFF8fa8c2);
        tvProgress.setTextSize(18);
        root.addView(tvProgress);

        TextView foot = new TextView(this);
        foot.setText("方向键移动 · 确认键确定　|　答错换题，连对3题看15分钟 · 找爸爸妈妈可放行");
        foot.setTextColor(0xFF6d8296);
        foot.setTextSize(16);
        root.addView(foot);

        setContentView(root);
        loadQuestion();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!st.isQuizActive() || st.getQuizIds().isEmpty()) { finish(); return; }
        // 讲解态保持原样：题干和思路都来自同一道题（currentQ），同源不冲突；
        // 若此时重载会把刚看的思路冲掉。
        if (waitingNext) return;
        loadQuestion(); // 其余情况每次都整体刷新，杜绝"题干A题、提示B题"错位
        tvHead.postDelayed(this::focusFirstInput, 300);
    }

    private void loadQuestion() {
        List<String> ids = st.getQuizIds();
        int idx = st.getQuizIndex();
        if (ids.isEmpty() || idx >= ids.size()) { finish(); return; }
        JSONObject q = st.findQuestion(this, ids.get(idx));
        if (q == null) { finish(); return; }
        String prevId = shownId;
        currentQ = q;
        try { shownId = q.getString("id"); } catch (Exception ignored) {}

        // 【2026-12-20】大屏幕提示当日累计观看时长（答题中时长不增长，显示进入答题前的累计）
        long watchedMin = st.getTodayWatchSeconds() / 60;
        tvHead.setText("数学时间 · 连对3题看15分钟\n今天已看 " + watchedMin + " / " + GateState.DAILY_LIMIT_MIN + " 分钟 · 不会做找爸爸妈妈");

        try {
            String countText = "第 " + (idx + 1) + " / " + ids.size() + " 题　·　" + kindCn(q.optString("kind", ""));
            // 【2026-12-18】上一组15分钟没答被作废、换了新题 → 在这一行明确说明，读完即清。
            // 放在题干上方的 tvCount，不占提示区高度，不会挤扁填空键盘第4行。
            if (st.isQuizTimedOut()) {
                countText = "刚才那组15分钟没答，已换一组新题 · 连对3题就能看";
                st.setQuizTimedOut(false);
                tvCount.setTextColor(0xFFffd166);
            } else {
                tvCount.setTextColor(0xFF8fa8c2);
            }
            tvCount.setText(countText);
            tvPrompt.setText(q.getString("prompt"));
            isFill = "fill".equals(q.optString("type", "choice"));

            tvHint.setText("");
            tvHint.setTextSize(22);
            tvHint.setTextColor(0xFF9fd3a0);
            tvHint.setMinHeight(90);
            tvHint.setTypeface(android.graphics.Typeface.DEFAULT);
            waitingNext = false;
            if (btnNext != null) btnNext.setVisibility(android.view.View.GONE);

            boolean keepOrder = false;
            if (isFill) {
                // 【2026-12-12 填空】不给选项：答案必须自己算出来，没有可猜的东西。
                input = "";
                correct = st.answerDigits(q);
                if (correct == null) correct = q.optString("answer_value", "");
                tvAnswer.setVisibility(android.view.View.VISIBLE);
                showAnswer();
                // 提示区不占固定高度（空着 90px 会把数字键盘第4行挤扁）；
                // 这里放一句浅色操作说明，孩子知道要自己填数字。
                tvHint.setMinHeight(0);
                tvHint.setTextColor(0xFF6d8296);
                tvHint.setText("用遥控器选数字，填好后选【提交】");
                buildKeypad();
            } else {
                correct = q.getString("answer");
                tvAnswer.setVisibility(android.view.View.GONE);

                // 【防瞎选①】选项随机打乱：新题每次出现顺序都不同，记住位置无效。
                // 【2026-12-09 质检修复】同一道题重新加载（onResume：按 HOME 切走再回来、
                // 系统弹窗）保持原顺序——同一题整轮只出现一次，不构成作弊；而整体跳位
                // 会让孩子按错选项。
                JSONArray arr = q.getJSONArray("options");
                java.util.LinkedHashMap<String, String> byKey = new java.util.LinkedHashMap<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    byKey.put(o.getString("key"), o.getString("text"));
                }
                keepOrder = q.getString("id").equals(prevId)
                        && keys.size() == byKey.size() && byKey.keySet().containsAll(keys);
                if (!keepOrder) {
                    List<String> ks = new ArrayList<>(byKey.keySet());
                    Collections.shuffle(ks, new Random());
                    keys.clear(); texts.clear();
                    for (String k : ks) { keys.add(k); texts.add(byKey.get(k)); }
                    sel = 0;
                } else {
                    for (int i = 0; i < keys.size(); i++) texts.set(i, byKey.get(keys.get(i)));
                }
                buildOptions();
            }

            optsBox.setVisibility(android.view.View.VISIBLE);
            tvProgress.setText("已连对 " + idx + " / " + GateState.QUIZ_COUNT
                    + " 题　·　答错要重新连对");
            if (!keepOrder && !isFill) sel = 0;
            highlight();
            switching = false;
        } catch (Exception e) {
            Log.e("TVGate", "加载题目失败", e);
            finish();
        }
    }

    private void buildOptions() {
        optsBox.removeAllViews();
        optBtns = new Button[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            final int idx = i;
            Button btn = new Button(this);
            btn.setText(keys.get(i) + ".  " + texts.get(i));
            btn.setTextSize(26);
            btn.setAllCaps(false);
            btn.setOnClickListener(v -> submit(keys.get(idx)));
            btn.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) { sel = idx; highlight(); }
            });
            btn.setFocusable(true);
            btn.setFocusableInTouchMode(true);
            optBtns[i] = btn;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            lp.setMargins(0, 12, 0, 12);
            optsBox.addView(btn, lp);
        }
        if (optBtns.length > 0) optBtns[0].requestFocus();
    }

    /**
     * 【2026-12-12 填空】3×3 数字键盘（1-9 / 删除 / 0 / 提交），全部是可聚焦 Button：
     * 遥控器方向键由系统做焦点导航、OK 键由 Button 的 onClick 接收——这是 2026-11-30
     * 实测在 TCL 遥控器上唯一可靠的模式（Activity.onKeyDown 收不到被 Button 消费的 OK）。
     */
    private void buildKeypad() {
        optsBox.removeAllViews();
        optBtns = null;
        String[] rows = {"123", "456", "789", "⌫0✓"};
        numBtns = new Button[12];
        int n = 0;
        for (int r = 0; r < rows.length; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++) {
                final char ch = rows[r].charAt(c);
                final Button btn = new Button(this);
                btn.setAllCaps(false);
                btn.setTextColor(0xFFe8eef5);
                btn.setTextSize(34);
                btn.setText(String.valueOf(ch));
                btn.setFocusable(true);
                btn.setFocusableInTouchMode(true);
                btn.setMinHeight(0);       // 让 4 行按 weight 均分，否则默认 minHeight 可能把提交键挤出屏幕
                btn.setMinimumHeight(0);
                btn.setPadding(0, 0, 0, 0);
                final int normalColor;
                if (ch == '⌫') {
                    btn.setText("删除");
                    btn.setTextSize(28);
                    normalColor = 0xFF4a3c4a;
                    btn.setOnClickListener(v -> inputDel());
                } else if (ch == '✓') {
                    btn.setText("提交");
                    btn.setTextSize(32);
                    normalColor = 0xFF2f6b45;
                    btn.setOnClickListener(v -> submitFill());
                } else {
                    normalColor = 0xFF2c4056;
                    btn.setOnClickListener(v -> inputDigit(ch));
                }
                btn.setBackgroundColor(normalColor);
                // 纯色背景会盖掉系统焦点高亮，必须自己画且跟焦点走（项目既有坑）
                btn.setOnFocusChangeListener((v, hasFocus) -> v.setBackgroundColor(
                        hasFocus ? 0xFF3a5a7d : normalColor));
                numBtns[n++] = btn;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                lp.setMargins(10, 6, 10, 6);
                row.addView(btn, lp);
            }
            optsBox.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        if (numBtns.length > 0) numBtns[0].requestFocus();
    }

    private void showAnswer() {
        if (tvAnswer == null) return;
        tvAnswer.setText(input.isEmpty() ? "答案：＿＿＿" : "答案：" + input);
    }

    private void inputDigit(char d) {
        if (waitingNext || switching) return;
        if (input.length() >= 5) return;          // 题库答案最大 4 位，留一位余量
        if ("0".equals(input)) input = "";        // 前导 0 没意义，直接替换
        input = input + d;
        showAnswer();
    }

    private void inputDel() {
        if (waitingNext || switching) return;
        if (!input.isEmpty()) input = input.substring(0, input.length() - 1);
        showAnswer();
    }

    private void submitFill() {
        if (waitingNext || switching) return;
        if (input.isEmpty()) {
            tvHint.setTextColor(0xFFffb3b3);
            tvHint.setText("先用方向键选数字，把答案填进去，再选【提交】");
            return;
        }
        submit(input);
    }

    /** 把焦点交给当前题型的第一个可操作控件 */
    private void focusFirstInput() {
        if (isFill) {
            if (numBtns != null && numBtns.length > 0) numBtns[0].requestFocus();
        } else if (optBtns != null && optBtns.length > 0) {
            optBtns[Math.min(sel, optBtns.length - 1)].requestFocus();
        }
    }

    private void highlight() {
        if (optBtns == null) return;
        for (int i = 0; i < optBtns.length; i++) {
            if (i == sel) {
                optBtns[i].setBackgroundColor(0xFF3a5a7d);
                optBtns[i].setTextColor(0xFFffd166);
            } else {
                optBtns[i].setBackgroundColor(0xFF2c4056);
                optBtns[i].setTextColor(0xFFe8eef5);
            }
        }
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        // 讲解态：任何确认键/数字键 = 换下一道新题；其余键忽略（不让重猜）
        if (waitingNext) {
            if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_DPAD_CENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER
                    || (code >= KeyEvent.KEYCODE_1 && code <= KeyEvent.KEYCODE_9)) {
                goNext();
            }
            return true;
        }
        // 【2026-12-12 填空】填空模式：方向键必须交给系统做 Button 焦点导航，
        // 不能在 onKeyDown 里 return true 拦掉（拦掉就移不动焦点）。这里只补两条：
        // 遥控器若带数字键就直接输入；删除键当退格。
        if (isFill) {
            if (!switching && code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
                inputDigit((char) ('0' + (code - KeyEvent.KEYCODE_0)));
                return true;
            }
            if (!switching && (code == KeyEvent.KEYCODE_DEL || code == KeyEvent.KEYCODE_FORWARD_DEL)) {
                inputDel();
                return true;
            }
            if (code == KeyEvent.KEYCODE_BACK) return true; // 答题中禁止退出
            return super.onKeyDown(code, e);
        }
        if (optBtns == null || optBtns.length == 0 || switching) return true;
        android.view.View f = getCurrentFocus();
        if (f != null) {
            for (int i = 0; i < optBtns.length; i++) {
                if (optBtns[i] == f) { sel = i; break; }
            }
        }
        if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (sel > 0) { sel--; optBtns[sel].requestFocus(); highlight(); }
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (sel < optBtns.length - 1) { sel++; optBtns[sel].requestFocus(); highlight(); }
            return true;
        }
        if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_DPAD_CENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            submit(keys.get(sel));
            return true;
        }
        if (code >= KeyEvent.KEYCODE_1 && code <= KeyEvent.KEYCODE_9) {
            int n = code - KeyEvent.KEYCODE_1;
            if (n < optBtns.length) {
                sel = n;
                optBtns[n].requestFocus();  // 【2026-12-09 质检修复】高亮必须跟焦点走
                highlight();
                submit(keys.get(sel));
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_BACK) return true; // 答题中禁止退出
        return true;
    }

    private void submit(String answer) {
        if (switching) return;
        List<String> ids = st.getQuizIds();
        int idx = st.getQuizIndex();
        if (ids.isEmpty() || idx < 0 || idx >= ids.size()) { finish(); return; }
        JSONObject q = currentQ;
        if (q == null) { loadQuestion(); return; }
        try { if (!shownId.equals(ids.get(idx))) { loadQuestion(); return; } }
        catch (Exception ignored) {}

        if (answer.equals(correct)) {
            st.addCorrect();
            try { st.markMastered(shownId); } catch (Exception ignored) {}
            st.setQuizTries(0);
            st.setWrongStreak(0);            // 答对清零连续答错
            st.setQuizIndex(idx + 1);
            if (idx + 1 >= ids.size()) {
                st.unlockByQuiz();           // 连对3题 → 放行15分钟
                finish();
            } else {
                loadQuestion();
            }
        } else {
            // 【防瞎选②】答错即整组作废（状态层立刻换掉，防止按 HOME 回来重猜同一题），
            // 但页面停在这一题上，放大显示"答错 + 思路"，等孩子按确认再换新题。
            st.addWrong();
            int streak = st.getWrongStreak() + 1;
            st.setWrongStreak(streak);

            StringBuilder hint = new StringBuilder();
            try {
                JSONArray hints = q.getJSONArray("hints");
                // 提示随连续答错次数递进：第1次给思路1，第2次给思路2……直到护眼
                int hi = Math.min(streak - 1, hints.length() - 1);
                hint.append("思路").append(hi + 1).append("：").append(hints.getString(hi));
            } catch (Exception ex) {
                hint.append("换个方法再算算");
            }

            Set<String> old = new HashSet<>(st.getQuizIds());
            st.reshuffleQuiz(this, old);   // 这组立即作废，新一组已就绪
            st.setQuizTries(0);

            if (streak >= GateState.WRONG_STREAK_LIMIT) {
                // 【防瞎选③】连续答错达阈值 → 护眼休息（不放行）
                waitingNext = true;
                switching = true;
                tvHint.setTextSize(28);
                tvHint.setTextColor(0xFFffd166);
                tvHint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                tvHint.setMinHeight(300);
                tvHint.setText("连续答错 " + streak + " 次，先休息一下眼睛吧\n\n" + hint
                        + "\n\n休息好了，请找爸爸妈妈解除");
                tvAnswer.setVisibility(android.view.View.GONE);
                optsBox.setVisibility(android.view.View.GONE);
                tvProgress.setText("答不动了 · 马上进入护眼休息");
                tvHint.postDelayed(() -> {
                    // 写护眼休息态，门禁服务下个tick(~5秒)检测到会弹护眼休息页
                    st.setForcedOffAt(System.currentTimeMillis());
                    st.setForceReason("连续答错" + streak + "次，护眼休息");
                    st.finishQuiz();
                    finish();
                }, 2500);
            } else {
                waitingNext = true;
                switching = true;
                tvHint.setTextSize(30);
                tvHint.setTextColor(0xFFffd166);
                tvHint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                tvHint.setMinHeight(320);
                String you = isFill
                        ? "你填的是 " + answer + "，这个不对"
                        : "你选的是 " + answer + pickText(answer) + "，这个不对";
                tvAnswer.setVisibility(android.view.View.GONE);
                tvHint.setText("这道题答错了（连续答错 " + streak + "/"
                        + GateState.WRONG_STREAK_LIMIT + "）\n"
                        + you + "\n\n" + hint
                        + "\n\n看懂了，按【确认】换一道新题");
                // 选项已锁定，讲解时收起，避免把文字挤扁（2026-12-09 截图实测裁剪）
                optsBox.setVisibility(android.view.View.GONE);
                btnNext.setVisibility(android.view.View.VISIBLE);
                btnNext.requestFocus();
                tvProgress.setText("这组题已作废 · 答错要重新连对 3 题");
                // 兜底：孩子一直不按，20 秒后自动换，避免卡在这一页
                if (autoNext != null) tvPrompt.removeCallbacks(autoNext);
                autoNext = () -> { if (waitingNext) goNext(); };
                tvPrompt.postDelayed(autoNext, 20000);
            }
        }
    }

    /** 讲解态：锁住选项（选错那个标暗红，其余标灰），让"按不动"有明确原因 */
    private void lockOptions(String chosen, boolean rest) {
        if (optBtns == null) return;
        int ci = keys.indexOf(chosen);
        for (int i = 0; i < optBtns.length; i++) {
            Button b = optBtns[i];
            b.setEnabled(false);
            b.setFocusable(false);
            if (!rest && i == ci) {
                b.setBackgroundColor(0xFF6b2f2f);   // 你选的这个
                b.setTextColor(0xFFffb3b3);
            } else {
                b.setBackgroundColor(0xFF243241);
                b.setTextColor(0xFF7d8fa3);
            }
        }
        // 焦点由 btnNext 接管（锁定后下面按钮已不可聚焦，方向键不会误触）
    }

    /** 题目类型中文化：别把 word/calc/life 直接显示给孩子 */
    private String kindCn(String kind) {
        if ("word".equals(kind)) return "应用题";
        if ("calc".equals(kind)) return "计算题";
        if ("life".equals(kind)) return "生活题";
        return "";
    }

    /** 取出某个选项的显示文字，用于"你选的是 C. 15" */
    private String pickText(String key) {
        int i = keys.indexOf(key);
        return (i >= 0 && i < texts.size()) ? ". " + texts.get(i) : "";
    }

    /** 讲解态结束：加载已就绪的新题 */
    private void goNext() {
        if (!waitingNext) return;
        waitingNext = false;
        switching = false;
        if (autoNext != null) tvPrompt.removeCallbacks(autoNext);
        loadQuestion();
    }
}

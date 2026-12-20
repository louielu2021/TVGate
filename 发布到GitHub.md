# 如何发布到 GitHub

这个项目已经整理成可直接发布的状态：代码、文档、许可、`.gitignore` 都齐了，隐私信息已清理，从零编译已验证通过。下面是发布步骤。

## ⭐ 当前状态：首版已推送，本地有 4 个更新待推送（先看这）

**你已经成功把首版推到 GitHub**（`louielu2021/tvgate-android`，10 个文件都在）。但之后本地又改了 4 个文件、还没推上去——**GitHub 上现在还是旧版（题库 155 题），本地已是新版（题库 102 题）**。

这次待推送的 4 个改动（2026-12-20 孩子实测反馈后修的）：
- `data/questions.json` + `app/src/main/assets/questions.json`：题库从 155 题收紧到 102 题（只留三年级上册，剔除下册超纲题），两文件 md5 一致。
- `app/src/main/java/com/tvgate/guard/RestActivity.java`：护眼页文案修复——连错5次时只显示"做错太多，休息一下"，不再误显"你今天已看8分钟"。
- `发布到GitHub.md`：本说明文档。

**把这 4 个改动推到 GitHub，只需 3 条命令（复制粘贴）：**

```bash
cd "/Users/louie/Desktop/LouieAgent/TV功能修改/open-source/TVGate"
git add -A && git commit -m "fix: 题库只留三年级上册(155→102)+护眼文案区分原因"
git push -u origin main
```

push 时若弹出凭证：Username 填 `louielu2021`，Password 粘贴你的 `ghp_` 令牌（见下方"关于登录凭证"）。推完刷新仓库，题库应显示 102 题。

> 以后每次改了本地代码想同步到 GitHub，都是这同一套：`git add -A` → `git commit -m "说明"` → `git push`。不用重新建仓库、不用重新 push 首版。

## 发布前最后确认（首次发布用，已推送可跳过）

```bash
cd "/Users/louie/Desktop/LouieAgent/TV功能修改/open-source/TVGate"   # 直接用绝对路径，从任何位置运行都可以

# 1. 确认无隐私残留（应无输出；排除本文件，因为命令本身含搜索词会命中自己）
grep -rInE "zljmUZ|函函|/Users/louie|192\.168\.|100\.94\.|b8:ab:62|com\.louie" . --exclude='发布到GitHub.md'

# 2. 确认能从零编译（应产出 build/TVGate.apk）
bash tools/setup_build_env.sh   # 首次
bash build.sh

# 3. 清理编译产物（.gitignore 已排除，但保持干净）
rm -rf build debug.keystore
```

## 第一步：在 GitHub 建仓库

1. 打开 <https://github.com/new>
2. Repository name **必须填 `tvgate-android`**（本地已按这个名字配好，填别的名字 push 会失败）
3. Description 建议：`看电视前先做题 · 安卓电视离线作业门禁`
4. 选 **Public**（要让别人用）
5. **不要**勾选 "Add a README / .gitignore / license"——本地都已有，避免冲突
6. 点 Create repository

## 第二步：本地提交并推送

**⚠️ 如果本地已经 `git init` + `git add` + `git commit` 过了（本项目的现状），不要重跑那几条，只需最后一句 push：**

```bash
cd "/Users/louie/Desktop/LouieAgent/TV功能修改/open-source/TVGate"   # 用绝对路径，从任何位置运行都可以
git remote -v                       # 确认显示 louielu2021/tvgate-android.git
git push -u origin main
```

**只有从零开始（本地从没 init）才跑完整流程：**

```bash
cd "/Users/louie/Desktop/LouieAgent/TV功能修改/open-source/TVGate"

git init
git add .
git commit -m "feat: TVGate 首版 — 安卓电视离线作业门禁"

git remote add origin https://github.com/<你的用户名>/tvgate-android.git
git branch -M main
git push -u origin main
```

> 把 `<你的用户名>` 换成你的 GitHub 用户名（本项目是 `louielu2021`）。仓库名**必须是 `tvgate-android`**，与本地 remote 一致。
>
> **推送时怎么登录**：本机 git 没存 GitHub 凭证，第一次 push 会要你输入。它不能直接用你的 GitHub 登录密码，要用一个叫 **Personal Access Token（个人访问令牌，简称 PAT）** 的东西——相当于给命令行用的专用密码。获取方法见下方"关于登录凭证"。

## 第三步：发一个 Release（让别人能直接下 APK）

1. 仓库页面右侧点 **Releases** → **Create a new release**
2. Tag 填 `v1.0.0`，标题填 `TVGate v1.0.0`
3. 说明里贴 README 的"功能"要点
4. 把编译好的 `build/TVGate.apk` 拖进去作为附件
5. 点 Publish release

这样别人就能在 Releases 页直接下载 APK，或 clone 源码自己编译。

## 建议补充（可选，提升观感）

- 在仓库 Settings → General 勾上 "Issues"，方便用户反馈适配机型。
- 拍几张电视上的实际截图（答题页、家长页、护眼页），放进 `docs/screenshots/` 并在 README 里引用——真实截图比文字更有说服力。本项目未内置截图，避免用假图。
- 在 README 顶部加一个你自己的 GitHub 仓库徽章。

## 关于登录凭证（push 要输入账号密码时看这）

本机 git 没存 GitHub 登录信息，push 时会弹出来要凭证。GitHub 从 2021 年起**不认账号密码**，要用 **Personal Access Token（PAT，个人访问令牌）**。它相当于一个专门给命令行用的密码，可以自己设有效期、随时撤销，比给账号密码安全。

**怎么拿到 PAT（一次，约 2 分钟）：**

1. 打开 <https://github.com/settings/tokens>
2. 点 **Generate new token** → **Generate new token (classic)**
3. Note 随便填，比如 `TVGate 上传`
4. Expiration 建议选 `90 days`（到期再换一个）
5. 勾选权限：**`repo`**（把这一项勾上，下面子项会自动全选）——只需这一个
6. 拉到最底下点 **Generate token**
7. **立刻复制那串 `ghp_` 开头的字符**（页面只显示这一次，关掉就再也看不到）

**push 时怎么用：**

在终端执行 `git push -u origin main` 后，它会提示：

- `Username:` → 填 `louielu2021`（你的 GitHub 用户名）
- `Password:` → **粘贴刚才那串 `ghp_...` 令牌**（不是你的 GitHub 登录密码；粘贴时屏幕不显示字符是正常的，直接回车）

成功后代码就上去了。之后这台电脑会记住凭证，不用再输。

> 如果 push 时**没有弹出输入提示**、而是直接报 `could not read Username` 或 `Authentication failed`，说明是终端没交互——把 push 命令换成这句，用环境变量临时带上令牌（令牌别写进任何文件）：
>
> ```bash
> GIT_TERMINAL_PROMPT=1 git push -u origin main
> ```

## 关于署名与许可（务必遵守）

- 代码是 MIT，题库是 CC BY-NC 4.0（作者 xiaoyang111222）——两个许可文件都已在仓库里，别删。
- 若你不接受题库的非商用限制，先[换成自己的题库](docs/QUESTION-BANK.md)再发布。
- README 和 LICENSE 里保留了第三方署名，合规。

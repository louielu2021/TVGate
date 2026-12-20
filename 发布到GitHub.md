# 如何发布到 GitHub

这个项目已经整理成可直接发布的状态：代码、文档、许可、`.gitignore` 都齐了，隐私信息已清理，从零编译已验证通过。下面是发布步骤。

## 发布前最后确认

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

1. 打开 https://github.com/new
2. Repository name 建议：`TVGate`（或 `tvgate-android`）
3. Description 建议：`看电视前先做题 · 安卓电视离线作业门禁`
4. 选 **Public**（要让别人用）
5. **不要**勾选 "Add a README / .gitignore / license"——本地都已有，避免冲突
6. 点 Create repository

## 第二步：本地提交并推送

```bash
cd "/Users/louie/Desktop/LouieAgent/TV功能修改/open-source/TVGate"   # 直接用绝对路径，从任何位置运行都可以

git init
git add .
git commit -m "feat: TVGate 首版 — 安卓电视离线作业门禁"

git remote add origin https://github.com/<你的用户名>/TVGate.git
git branch -M main
git push -u origin main
```

> 把 `<你的用户名>` 换成你的 GitHub 用户名。推送时可能要登录（浏览器或 Personal Access Token）。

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

## 关于署名与许可（务必遵守）

- 代码是 MIT，题库是 CC BY-NC 4.0（作者 xiaoyang111222）——两个许可文件都已在仓库里，别删。
- 若你不接受题库的非商用限制，先[换成自己的题库](docs/QUESTION-BANK.md)再发布。
- README 和 LICENSE 里保留了第三方署名，合规。

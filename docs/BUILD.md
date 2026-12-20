# 从源码编译

## 前提

- macOS（arm64 / Apple Silicon）或 Linux；本项目用一套精简工具链编译，不依赖 Android Studio。
- 能访问网络（首次需下载 JDK17 + Android SDK 到用户缓存目录）。

## 一键编译

```bash
# 1. 首次：安装编译工具链（下载 JDK17 + Android SDK 28 + build-tools 35）
bash tools/setup_build_env.sh

# 2. 编译，产出 build/TVGate.apk
bash build.sh
```

产物在 `build/TVGate.apk`，约 60 KB（纯标准库，无第三方依赖）。

## 工具链装在哪

下载到 `~/.cache/tvgate-build/`，这是用户缓存目录，不会被系统的 `/tmp` 清理误删。想重装删掉这个目录再跑 `setup_build_env.sh` 即可。

## 关于签名

- `build.sh` 首次编译会在项目根生成 `debug.keystore` 并签名 APK，之后复用同一把密钥——**保证覆盖升级时签名一致**（签名变了系统会拒绝覆盖安装）。
- `debug.keystore` 已被 `.gitignore` 排除，不会提交。请自己保管：丢了它，以后只能先卸载旧版再装新版（数据会丢）。
- 想用正式密钥，把你的 keystore 放到项目根并改 `build.sh` 里的签名参数。

## 改规则 / 题库后要重新编译吗

- 改 Java 规则常量（时长、上限、题型比例）→ **要**重新编译安装。
- 改题库 `app/src/main/assets/questions.json` → **要**重新编译安装（题库被打进 APK）。
- 调"做题超时" → **不用**，家长页直接改，电视端无需重装。

## 编译失败排查

- 提示"缺 build-tools 35"或"缺 JDK17" → 先跑 `bash tools/setup_build_env.sh`。
- 提示 `javac` 相关错误 → 确认 JDK17 已装好：`ls ~/.cache/tvgate-build/`。
- 覆盖安装报签名冲突 → 说明旧版和现在用的不是同一把 keystore，先卸载旧版再装。

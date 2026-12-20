#!/bin/bash
# 重建 TVGate 编译工具链（/tmp 被系统清理后一键恢复）
# 安装到 ~/.cache/tvgate-build（用户缓存目录，不会被系统临时清理）
set -e
CACHE="$HOME/.cache/tvgate-build"
mkdir -p "$CACHE/dl"
cd "$CACHE"

if [ ! -d "$CACHE"/jdk-17*/Contents/Home ]; then
  echo "[1/3] 下载 JDK17（华为镜像，GitHub 在本机走代理 502）"
  curl -sL --max-time 300 -o dl/jdk17.tar.gz \
    "https://mirrors.huaweicloud.com/openjdk/17.0.2/openjdk-17.0.2_macos-aarch64_bin.tar.gz"
  tar -xzf dl/jdk17.tar.gz
fi

if [ ! -x "$CACHE/sdk/cmdline-tools/latest/bin/sdkmanager" ]; then
  echo "[2/3] 下载 Android cmdline-tools"
  curl -sL --max-time 300 -o dl/cmdtools.zip \
    "https://dl.google.com/android/repository/commandlinetools-mac-11076708_latest.zip"
  unzip -q -o dl/cmdtools.zip -d cmdtmp
  mkdir -p sdk/cmdline-tools
  rm -rf sdk/cmdline-tools/latest
  mv cmdtmp/cmdline-tools sdk/cmdline-tools/latest
fi

echo "[3/3] 安装 platform 28 + build-tools 35"
export JAVA_HOME=$(ls -d "$CACHE"/jdk-17*/Contents/Home | head -1)
yes | "$CACHE/sdk/cmdline-tools/latest/bin/sdkmanager" \
  --sdk_root="$CACHE/sdk" "platforms;android-28" "build-tools;35.0.0" >/dev/null 2>&1

echo "✅ 工具链就绪：$CACHE"
ls -d "$CACHE"/jdk-17*/Contents/Home "$CACHE/sdk/build-tools/35.0.0" "$CACHE/sdk/platforms/android-28"

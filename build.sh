#!/bin/bash
# TVGate 一键编译脚本（arm64 Mac 原生）
set -e
PROJ="$(cd "$(dirname "$0")" && pwd)"
# 【2026-12-09 加固】工具链从 /tmp 迁到 ~/.cache（/tmp 会被系统清理，
# 2026-12-09 编译失败就是 /tmp/android-sdk + JDK 被清）。首次需跑
# tools/setup_build_env.sh 下载 JDK17 + Android sdk 到此目录。
CACHE="$HOME/.cache/tvgate-build"
SDK=$CACHE/sdk
BT=$SDK/build-tools/35.0.0
JAVA_HOME=$(ls -d "$CACHE"/jdk-17*/Contents/Home 2>/dev/null | head -1)
cd "$PROJ"

[ -d "$BT" ] || { echo "缺 build-tools 35，请跑 tools/setup_build_env.sh"; exit 1; }
[ -x "$JAVA_HOME/bin/javac" ] || { echo "缺 JDK17，请跑 tools/setup_build_env.sh"; exit 1; }

rm -rf build && mkdir -p build/gen build/obj build/dex build/res
# keystore 固定放项目根，不随 build 清理，保证升级安装签名一致
[ -f debug.keystore ] && cp debug.keystore build/debug.keystore || true

echo "[1/6] 编译资源"
$BT/aapt2 compile --dir app/src/main/res -o build/res/compiled.zip

echo "[2/6] 链接资源"
$BT/aapt2 link -o build/base.apk \
  -I $SDK/platforms/android-28/android.jar \
  --manifest app/src/main/AndroidManifest.xml \
  -R build/res/compiled.zip \
  --java build/gen --min-sdk-version 21 --target-sdk-version 28 \
  --version-code 1 --version-name 1.0 --auto-add-overlay

echo "[3/6] 编译Java"
find build/gen app/src/main/java -name '*.java' > build/sources.txt
$JAVA_HOME/bin/javac -encoding UTF-8 -source 8 -target 8 \
  -cp $SDK/platforms/android-28/android.jar -d build/obj @build/sources.txt 2>/dev/null

echo "[4/6] 生成dex"
find build/obj -name '*.class' > build/classes.txt
$JAVA_HOME/bin/java -cp $BT/lib/d8.jar com.android.tools.r8.D8 \
  --lib $SDK/platforms/android-28/android.jar \
  --min-api 21 --output build/dex @build/classes.txt

echo "[5/6] 打包"
cp build/base.apk build/final.apk
(cd build/dex && zip -q ../../build/final.apk classes.dex)
(cd app/src/main && zip -q ../../../build/final.apk assets/questions.json)
$BT/zipalign -f 4 build/final.apk build/aligned.apk

echo "[6/6] 签名"
if [ ! -f build/debug.keystore ]; then
  $JAVA_HOME/bin/keytool -genkeypair -keystore build/debug.keystore \
    -storepass android -keypass android -alias androiddebugkey \
    -dname "CN=TVGate,O=Home,C=CN" -keyalg RSA -keysize 2048 -validity 10000 2>/dev/null
fi
$JAVA_HOME/bin/java -jar $BT/lib/apksigner.jar sign \
  --ks build/debug.keystore --ks-pass pass:android --key-pass pass:android \
  --out build/TVGate.apk build/aligned.apk
cp build/debug.keystore debug.keystore

echo "✅ 完成: $PROJ/build/TVGate.apk"
ls -lh build/TVGate.apk

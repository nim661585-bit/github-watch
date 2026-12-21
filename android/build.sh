#!/usr/bin/env bash
# GitHub 手表端 · APK 构建脚本（不依赖 Gradle / Android Studio）
# 需要：JDK 17+、Android SDK 的 build-tools 34.0.0 与 platforms/android-34
# 用法：ANDROID_HOME=/path/to/sdk ./build.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
WEB="$(cd "$ROOT/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then echo "请先设置 ANDROID_HOME（含 build-tools/34.0.0 与 platforms/android-34）"; exit 1; fi
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"
OUT="$ROOT/build"
DIST="${DIST_DIR:-$WEB/dist}"
VER_NAME="1.0.0"
VER_CODE="1"

[ -x "$BT/aapt2" ]  || { echo "找不到 aapt2：$BT"; exit 1; }
[ -f "$JAR" ]       || { echo "找不到 android.jar：$JAR"; exit 1; }

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/assets/www" "$DIST"

echo "==> 1/6 复制网页资源到 assets/www"
for f in index.html styles.css app.js manifest.webmanifest sw.js; do
  cp "$WEB/$f" "$OUT/assets/www/"
done
cp -r "$WEB/icons" "$OUT/assets/www/icons"

echo "==> 2/6 aapt2 编译资源并链接基础包"
"$BT/aapt2" compile --dir "$ROOT/res" -o "$OUT/res.zip"
"$BT/aapt2" link \
  -o "$OUT/base.apk" \
  -I "$JAR" \
  --manifest "$ROOT/AndroidManifest.xml" \
  -R "$OUT/res.zip" \
  --java "$OUT/gen" \
  -A "$OUT/assets" \
  --min-sdk-version 24 \
  --target-sdk-version 34 \
  --version-code "$VER_CODE" \
  --version-name "$VER_NAME" \
  --auto-add-overlay

echo "==> 3/6 javac 编译 Java 源码"
javac --release 11 -encoding UTF-8 -nowarn -cp "$JAR" -d "$OUT/classes" \
  $(find "$OUT/gen" "$ROOT/src" -name '*.java')

echo "==> 4/6 d8 生成 classes.dex"
"$BT/d8" --lib "$JAR" --min-api 24 --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

echo "==> 5/6 打包并对齐"
( cd "$OUT/dex" && zip -q -u "$OUT/base.apk" classes.dex )
"$BT/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"

echo "==> 6/6 签名"
KS="$ROOT/keystore.jks"
if [ ! -f "$KS" ]; then
  echo "    生成签名密钥（仅本地测试用，正式发布请换成自己的 keystore）"
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias ghwatch -keyalg RSA -keysize 2048 -validity 10950 \
    -dname "CN=GitHub Watch App, O=Local Build, C=CN" >/dev/null 2>&1
fi
APK="$DIST/GitHubWatch-$VER_NAME.apk"
"$BT/apksigner" sign \
  --ks "$KS" --ks-pass pass:android --key-pass pass:android --ks-key-alias ghwatch \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$APK" "$OUT/aligned.apk"

"$BT/apksigner" verify --print-certs "$APK" | head -4
ls -lh "$APK"
echo "完成：$APK"

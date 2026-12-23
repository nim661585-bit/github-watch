#!/usr/bin/env bash
# GitHub 手表端（原生 Wear OS）· APK 构建脚本（不依赖 Gradle / Android Studio）
# 需要：JDK 17+、Android SDK 的 build-tools 34.0.0 与 platforms/android-34
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
PARENT="$(cd "$ROOT/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then echo "请先设置 ANDROID_HOME（含 build-tools/34.0.0 与 platforms/android-34）"; exit 1; fi
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"
OUT="$ROOT/build"
DIST="${DIST_DIR:-$PARENT/dist}"
VER_NAME="2.0.12"
VER_CODE="14"

[ -x "$BT/aapt2" ]  || { echo "找不到 aapt2：$BT"; exit 1; }
[ -f "$JAR" ]       || { echo "找不到 android.jar：$JAR"; exit 1; }

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$DIST"

echo "==> 1/5 aapt2 编译资源并链接基础包"
"$BT/aapt2" compile --dir "$ROOT/res" -o "$OUT/res.zip"
"$BT/aapt2" link \
  -o "$OUT/base.apk" \
  -I "$JAR" \
  --manifest "$ROOT/AndroidManifest.xml" \
  -R "$OUT/res.zip" \
  --java "$OUT/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  --version-code "$VER_CODE" \
  --version-name "$VER_NAME" \
  --auto-add-overlay

echo "==> 2/5 javac 编译 Java 源码"
# 唯一的外部编译依赖：org.json（只用于编译；运行时用 Android 自带的 org.json）
JSONJAR="${JSON_JAR:-}"
if [ -z "$JSONJAR" ]; then
  if [ -f "$ROOT/lib/json-20240303.jar" ]; then
    JSONJAR="$ROOT/lib/json-20240303.jar"
  else
    JSONJAR="$OUT/lib/json-20240303.jar"
    mkdir -p "$OUT/lib"
    echo "    下载 org.json 编译依赖…"
    curl -fsSL -o "$JSONJAR" https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar
  fi
fi
javac --release 11 -encoding UTF-8 -nowarn -cp "$JSONJAR:$JAR" -d "$OUT/classes" \
  $(find "$OUT/gen" "$ROOT/src" -name '*.java')

echo "==> 3/5 d8 生成 classes.dex"
"$BT/d8" --lib "$JAR" --min-api 26 --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

echo "==> 4/5 打包并对齐"
( cd "$OUT/dex" && zip -q -u "$OUT/base.apk" classes.dex )
"$BT/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"

echo "==> 5/5 签名（复用 1.x 的本地测试密钥，可直接覆盖升级）"
KS="$ROOT/keystore.jks"
if [ ! -f "$KS" ]; then KS="$PARENT/android/keystore.jks"; fi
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
rm -f "$APK.idsig"
ls -lh "$APK"
echo "完成：$APK"

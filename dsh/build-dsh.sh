#!/bin/zsh
# build-dsh.sh — 无 gradle 构建链: aapt + javac + d8 + apksigner
# 输出 out/HarmonyDsh.apk (platform key 签名, sharedUserId=android.uid.system)
#
# 环境变量（全部可选，缺省用常见路径）：
#   ANDROID_HOME       Android SDK 根（默认 $HOME/Library/Android/sdk）
#   BUILD_TOOLS        build-tools 版本目录（默认 $ANDROID_HOME/build-tools/35.0.0）
#   QUICKJS_AAR        quickjs wrapper-android AAR 路径
#   QUICKJS_WRAPPER_JAR quickjs wrapper-java jar 路径
#   HARNESS_JS         harness.js 路径（默认 assets/harness.js；该文件由独立的
#                      harness 项目构建产出，不随本仓库分发）
set -e

PROJ="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$PROJ/.." && pwd)"
ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="${BUILD_TOOLS:-$ANDROID_HOME/build-tools/35.0.0}"
PLATFORM="$ANDROID_HOME/platforms/android-35/android.jar"
KEY="$ROOT/keys/platform.x509.pem"
KEY8="$ROOT/keys/platform.pk8"
AAR="${QUICKJS_AAR:-$HOME/.gradle/caches/modules-2/files-2.1/wang.harlon.quickjs/wrapper-android/3.2.3/3aee6ea67b3ab9e43ba2ba7d600afd007414a25e/wrapper-android-3.2.3.aar}"
WRAPJAR="${QUICKJS_WRAPPER_JAR:-$HOME/.gradle/caches/modules-2/files-2.1/wang.harlon.quickjs/wrapper-java/3.2.3/7b07f4c98f107743a9c67476d558c92ae50f4f84/wrapper-java-3.2.3.jar}"
HARNESS_JS="${HARNESS_JS:-$PROJ/assets/harness.js}"
[ -f "$PLATFORM" ] || { echo "缺少 android.jar: $PLATFORM（设 ANDROID_HOME）" >&2; exit 1; }
[ -f "$AAR" ] || { echo "缺少 QuickJS AAR: $AAR（设 QUICKJS_AAR）" >&2; exit 1; }
[ -f "$HARNESS_JS" ] || { echo "缺少 harness.js: $HARNESS_JS（设 HARNESS_JS）" >&2; exit 1; }

OUT="$PROJ/out"
OBJ="$OUT/obj"
GEN="$OUT/gen"
DEX="$OUT/dex"
rm -rf "$OBJ" "$GEN" "$DEX"
mkdir -p "$OBJ" "$GEN/classes" "$DEX"

echo "== 1. aapt 生成 R.java + 打资源包 =="
"$BT/aapt" package -f -M "$PROJ/AndroidManifest.xml" \
  -S "$PROJ/res" \
  -J "$GEN" \
  -I "$PLATFORM" \
  --auto-add-overlay

echo "== 2. javac 编译 =="
mkdir -p "$GEN/com/harmony/dsh"
mv "$GEN/R.java" "$GEN/com/harmony/dsh/R.java" 2>/dev/null || true
# AAR 的 classes.jar 解出(android Loader 类), 供 javac classpath
mkdir -p "$OUT/aar-classes"
(cd "$OUT/aar-classes" && unzip -o -q "$AAR" classes.jar && unzip -o -q classes.jar && rm classes.jar)
AAR_CLASSES="$OUT/aar-classes"
SRC=("${PROJ}"/src/com/harmony/dsh/*.java "$GEN"/com/harmony/dsh/R.java)
/usr/bin/javac -source 17 -target 17 \
  -classpath "$PLATFORM:$AAR_CLASSES:$WRAPJAR" \
  -d "$OBJ" "${SRC[@]}"

echo "== 3. 合并 wrapper classes =="
# AAR classes.jar: android Loader 类; WRAPJAR: wrapper 全部核心类(QuickJSContext/JSObject/...)
# 两套都要进 dex; 解到 /tmp 避开 exFAT AppleDouble
WCL="/tmp/dsh-wrapper-classes-$RANDOM"
rm -rf "$WCL" && mkdir -p "$WCL/aar" "$WCL/jar"
(cd "$WCL/aar" && unzip -o -q "$AAR" classes.jar && unzip -o -q classes.jar && rm classes.jar)
(cd "$WCL/jar" && unzip -o -q "$WRAPJAR")
find "$WCL" -name "._*" -delete 2>/dev/null

echo "== 4. d8 打 dex =="
find "$OBJ" -name "*.class" -not -name "._*" | grep -v "/\._" > "$OUT/classlist.txt"
find "$WCL" -name "*.class" -not -name "._*" | grep -v "/\._" >> "$OUT/classlist.txt"

"$BT/d8" --release --min-api 23 \
  --lib "$PLATFORM" \
  --output "$DEX" \
  $(cat "$OUT/classlist.txt")

echo "== 5. 组装 base.apk(资源+manifest) =="
"$BT/aapt" package -f -M "$PROJ/AndroidManifest.xml" \
  -S "$PROJ/res" \
  -I "$PLATFORM" \
  -F "$OUT/base.apk" \
  --min-sdk-version 23 --target-sdk-version 29

echo "== 6. 合入 dex/jni/assets =="
rm -rf "$OUT/payload" && mkdir -p "$OUT/payload"
# payload 先放 /tmp(避免 exFAT AppleDouble 污染), 解压前 copy 开 sparse 资源过滤
PAYLOAD="/tmp/dsh-payload-$RANDOM"
rm -rf "$PAYLOAD" && mkdir -p "$PAYLOAD/assets"
cp "$DEX/classes.dex" "$PAYLOAD/"
cp "$HARNESS_JS" "$PAYLOAD/assets/harness.js"
# QuickJS 原生库(arm64 + armv7); exFAT 解压产生的 ._* 用 zip -x 排除
(cd "$PAYLOAD" && unzip -o -q "$AAR" "jni/*" -x "jni/x86/*" "jni/x86_64/*" "META-INF/*" "*__MACOSX*" "*/._*")
# 清理 exFAT 侧 AppleDouble(AAR 本身从 mac 磁盘读, zip 内通常干净; 防御性删除)
find "$PAYLOAD" -name "._*" -delete 2>/dev/null
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$PAYLOAD" && zip -q -r "$OUT/unsigned.apk" classes.dex jni assets)
rm -rf "$PAYLOAD" "$OUT/payload"

echo "== 7. 对齐 + 签名 =="
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign \
  --key "$KEY8" --cert "$KEY" \
  --min-sdk-version 23 \
  --out "$OUT/HarmonyDsh.apk" \
  "$OUT/aligned.apk"

echo "== 完成 =="
ls -la "$OUT/HarmonyDsh.apk"
"$BT/apksigner" verify --print-certs "$OUT/HarmonyDsh.apk" | head -5

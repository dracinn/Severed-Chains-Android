#!/bin/bash
# Builds vkprobe.apk: libprobe.so (JNI) + libadrenotools/hook libs + bundled
# Turnip driver asset. Usage: ./build.sh [path-to-adrenotools-src]
set -euo pipefail
cd "$(dirname "$0")"

SDK=/Volumes/Storage/dev-env/android-sdk
NDK=$SDK/ndk/25.2.9519653
BT=$SDK/build-tools/37.0.0
ANDROID_JAR=$SDK/platforms/android-37/android.jar
CLANG=$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android27-clang
ADT=${1:-/tmp/adrenotools}

OUT=build
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/apk/lib/arm64-v8a" "$OUT/apk/assets"

# --- native ---
mkdir -p "$OUT/apk/lib/arm64-v8a"
$CLANG -shared -fPIC -O2 -o "$OUT/apk/lib/arm64-v8a/libprobe.so" \
  jni/probe.c -I"$ADT/include" -L"$ADT/build" -ladrenotools -llog -ldl -landroid
cp "$ADT/build/libadrenotools.so" "$OUT/apk/lib/arm64-v8a/"
cp "$ADT/build/src/hook/libmain_hook.so" "$ADT/build/src/hook/libhook_impl.so" \
   "$OUT/apk/lib/arm64-v8a/"

# --- driver asset ---
cp assets/vulkan.ad07xx.so "$OUT/apk/assets/"

# --- java ---
javac -source 17 -target 17 -cp "$ANDROID_JAR" -d "$OUT/classes" \
  src/com/scprobe/ProbeActivity.java
mkdir -p "$OUT/dex"
"$BT/d8" --lib "$ANDROID_JAR" --release --min-api 27 \
  --output "$OUT/dex" "$OUT/classes/com/scprobe/ProbeActivity.class"
cp "$OUT/dex/classes.dex" "$OUT/apk/classes.dex"

# --- apk ---
"$BT/aapt2" link -o "$OUT/apk_unsigned.apk" -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml -A "$OUT/apk/assets" \
  --java "$OUT/gen"
(cd "$OUT/apk" && zip -q -X "../apk_unsigned.apk" classes.dex && \
  zip -q -r -X "../apk_unsigned.apk" lib)

if [ ! -f "$OUT/debug.keystore" ]; then
  keytool -genkeypair -keystore "$OUT/debug.keystore" -alias probe \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass probe123 -keypass probe123 -dname "CN=scprobe" >/dev/null
fi
"$BT/apksigner" sign --ks "$OUT/debug.keystore" --ks-pass pass:probe123 \
  --key-pass pass:probe123 --out "$OUT/vkprobe.apk" "$OUT/apk_unsigned.apk"

echo "built $OUT/vkprobe.apk"

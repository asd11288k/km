#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"
ANDROID_JAR="/usr/lib/android-sdk/platforms/android-23/android.jar"
DX="${DX:-$(command -v dx || echo /usr/lib/android-sdk/build-tools/debian/dx)}"
BUILD_DIR="build"
DIST_DIR="dist"
rm -rf "$BUILD_DIR" "$DIST_DIR"
mkdir -p "$BUILD_DIR/gen" "$BUILD_DIR/obj" "$BUILD_DIR/apk" "$DIST_DIR"

echo "[1/6] aapt package R.java"
aapt package -f -m \
  -J "$BUILD_DIR/gen" \
  -M AndroidManifest.xml \
  -S res \
  -I "$ANDROID_JAR"

echo "[2/6] javac compile (Java 8 target, zero lambdas)"
find src "$BUILD_DIR/gen" -name "*.java" > "$BUILD_DIR/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$ANDROID_JAR" \
  -d "$BUILD_DIR/obj" \
  @"$BUILD_DIR/sources.txt"

echo "[3/6] dx dexing"
"$DX" --dex --output="$BUILD_DIR/apk/classes.dex" "$BUILD_DIR/obj"

echo "[4/6] aapt package resources + classes.dex + arm64-v8a native libs"
aapt package -f \
  -M AndroidManifest.xml \
  -S res \
  -I "$ANDROID_JAR" \
  -F "$BUILD_DIR/raw.apk"

(
  cd "$BUILD_DIR/apk"
  aapt add "../raw.apk" classes.dex
)

if [ -d "jniLibs/arm64-v8a" ]; then
  mkdir -p "$BUILD_DIR/native/lib/arm64-v8a"
  cp -f jniLibs/arm64-v8a/*.so "$BUILD_DIR/native/lib/arm64-v8a/"
  (
    cd "$BUILD_DIR/native"
    for f in lib/arm64-v8a/*.so; do
      aapt add "../raw.apk" "$f"
    done
  )
fi

echo "[5/6] zipalign"
zipalign -p -f 4 "$BUILD_DIR/raw.apk" "$BUILD_DIR/aligned.apk"

echo "[6/6] apksigner sign (fixed keystore)"
KEYSTORE="autoclaw-release.jks"
if [ -n "${ANDROID_KEYSTORE_B64:-}" ]; then
  echo "$ANDROID_KEYSTORE_B64" | base64 -d > "$BUILD_DIR/secret.jks"
  KEYSTORE="$BUILD_DIR/secret.jks"
fi

apksigner sign \
  --ks "$KEYSTORE" \
  --ks-key-alias autoclaw \
  --ks-pass pass:autoclaw_fixed_sign_2026 \
  --key-pass pass:autoclaw_fixed_sign_2026 \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --out "$DIST_DIR/AutoClawProxy-v1.0.7-arm64-v8a.apk" \
  "$BUILD_DIR/aligned.apk"

apksigner verify --verbose "$DIST_DIR/AutoClawProxy-v1.0.7-arm64-v8a.apk"
ls -lh "$DIST_DIR/AutoClawProxy-v1.0.7-arm64-v8a.apk"

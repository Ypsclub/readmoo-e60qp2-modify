#!/usr/bin/env bash
set -euo pipefail

APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$APP_DIR/.." && pwd)"
BUILD_DIR="$APP_DIR/build"
SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
BUILD_TOOLS="${BUILD_TOOLS:-$(ls -d "$SDK_ROOT/build-tools/"* 2>/dev/null | sort -V | tail -n 1 || true)}"
ANDROID_JAR="${ANDROID_JAR:-$(ls "$SDK_ROOT/platforms/"android-*/android.jar 2>/dev/null | sort -V | tail -n 1 || true)}"
ECJ_JAR="$ROOT/tools/ecj.jar"
OUT_APK="$ROOT/apks/eink-dashboard.apk"

if [ -z "$BUILD_TOOLS" ] || [ ! -d "$BUILD_TOOLS" ]; then
  echo "Error: Android SDK build-tools not found under $SDK_ROOT/build-tools" >&2
  echo "Set ANDROID_SDK_ROOT (or BUILD_TOOLS) and try again." >&2
  exit 1
fi

if [ -z "$ANDROID_JAR" ] || [ ! -f "$ANDROID_JAR" ]; then
  echo "Error: android.jar not found under $SDK_ROOT/platforms" >&2
  echo "Set ANDROID_SDK_ROOT (or ANDROID_JAR) and try again." >&2
  exit 1
fi

if [ ! -f "$ECJ_JAR" ]; then
  echo "Downloading Eclipse ECJ compiler to $ECJ_JAR..."
  mkdir -p "$(dirname "$ECJ_JAR")"
  curl -fL -o "$ECJ_JAR" https://repo1.maven.org/maven2/org/eclipse/jdt/ecj/3.33.0/ecj-3.33.0.jar
fi

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$ROOT/apks"

# 1. Generate R.java & package manifest/resources
"$BUILD_TOOLS/aapt" package -f -m \
  -J "$BUILD_DIR/gen" \
  -M "$APP_DIR/AndroidManifest.xml" \
  -I "$ANDROID_JAR" \
  -F "$BUILD_DIR/unsigned.apk"

# 2. Compile Java -> bytecode (Java 8 target for Android 4.4 / API 19 compatibility)
java -jar "$ECJ_JAR" \
  -source 1.8 -target 1.8 \
  -classpath "$ANDROID_JAR" \
  -d "$BUILD_DIR/classes" \
  "$APP_DIR/src/com/readmoo/einkdash/MainActivity.java"

# 3. Convert .class -> classes.dex (min-api 19)
"$BUILD_TOOLS/d8" --min-api 19 \
  --lib "$ANDROID_JAR" \
  --output "$BUILD_DIR/dex" \
  "$BUILD_DIR"/classes/com/readmoo/einkdash/*.class

# 4. Add classes.dex into APK
(cd "$BUILD_DIR/dex" && "$BUILD_TOOLS/aapt" add "$BUILD_DIR/unsigned.apk" classes.dex)

# 5. Zipalign
"$BUILD_TOOLS/zipalign" -f 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"

# 6. Create local debug keystore if needed & sign with APK v1 JAR signature (required by Android 4.4!)
KEYSTORE="$APP_DIR/debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass android -keypass android \
    -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=ReadmooE60QP2,O=Local,C=TW"
fi

"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --out "$OUT_APK" \
  "$BUILD_DIR/aligned.apk"

"$BUILD_TOOLS/apksigner" verify --verbose "$OUT_APK"
ls -lh "$OUT_APK"

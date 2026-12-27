#!/usr/bin/env bash
# Zero-Gradle, pure-CLI Android APK builder for C-Link (FOSS / F-Droid).
# Uses only standard Android SDK tools: aapt2, javac (JDK 17), d8, zipalign, apksigner.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
APP_ID="${APP_ID:-com.clink.car}"
VER_CODE="${VER_CODE:-28}"
VER_NAME="${VER_NAME:-2.4.0}"
MIN_SDK="${MIN_SDK:-30}"
TARGET_SDK="${TARGET_SDK:-36}"
OUT="$ROOT/build"

# Locate Android SDK (supports standard ANDROID_HOME / ANDROID_SDK_ROOT or local NETDIAG_HOME)
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -n "$SDK" ] && [ -d "$SDK/build-tools" ]; then
    BT_DIR="$(ls -d "$SDK/build-tools/"* | sort -V | tail -n 1)"
    PLAT_DIR="$(ls -d "$SDK/platforms/android-"* | sort -V | tail -n 1)"
    AAPT2="$BT_DIR/aapt2"
    D8_JAR="$BT_DIR/lib/d8.jar"
    ZIPALIGN="$BT_DIR/zipalign"
    APKSIGNER="$BT_DIR/apksigner"
    AJAR="$PLAT_DIR/android.jar"
elif [ -n "${NETDIAG_HOME:-}" ] && [ -d "$NETDIAG_HOME/tools" ]; then
    JDK_HOME="$NETDIAG_HOME/tools/jdk-17.0.21+9/Contents/Home"
    [ -d "$JDK_HOME" ] && export JAVA_HOME="$JDK_HOME" && export PATH="$JAVA_HOME/bin:$PATH"
    BT_DIR="$NETDIAG_HOME/tools/android-16"
    AAPT2="$BT_DIR/aapt2"
    D8_JAR="$BT_DIR/lib/d8.jar"
    ZIPALIGN="$BT_DIR/zipalign"
    APKSIGNER="$BT_DIR/apksigner"
    AJAR="$NETDIAG_HOME/tools/android-36/android.jar"
else
    echo "Error: Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT." >&2
    exit 1
fi

echo "Using build-tools: $BT_DIR"
echo "Using platform:    $AJAR"

# Optional: build iperf3 from source if requested or if lib/ is empty and BUILD_IPERF3=1
if [ "${BUILD_IPERF3:-0}" = "1" ]; then
    bash "$ROOT/scripts/build_iperf3.sh"
fi

if [ -d "$OUT" ]; then
    find "$OUT" -mindepth 1 -delete 2>/dev/null || true
fi
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/stage"

echo "[1/6] aapt2 compile"
"$AAPT2" compile --dir "$ROOT/res" -o "$OUT/res/res.zip"

echo "[2/6] aapt2 link ($APP_ID v$VER_NAME / $VER_CODE)"
"$AAPT2" link \
    -o "$OUT/unaligned.apk" \
    -I "$AJAR" \
    --manifest "$ROOT/AndroidManifest.xml" \
    "$OUT/res/res.zip" \
    --java "$OUT/gen" \
    --rename-manifest-package "$APP_ID" \
    --min-sdk-version "$MIN_SDK" \
    --target-sdk-version "$TARGET_SDK" \
    --version-code "$VER_CODE" \
    --version-name "$VER_NAME"

echo "[3/6] javac (Java 11 bytecode)"
find "$ROOT/src" "$OUT/gen" -name "*.java" | sort > "$OUT/sources.txt"
javac -source 11 -target 11 -encoding UTF-8 -cp "$AJAR" -d "$OUT/classes" @"$OUT/sources.txt"

echo "[4/6] d8 -> classes.dex"
CLASS_FILES=()
while IFS= read -r f; do
    CLASS_FILES+=("$f")
done < <(find "$OUT/classes" -name "*.class" | sort)
java -cp "$D8_JAR" com.android.tools.r8.D8 \
    --release \
    --min-api "$MIN_SDK" \
    --lib "$AJAR" \
    --output "$OUT/dex" \
    "${CLASS_FILES[@]}"

echo "[5/6] package dex & native libs (reproducible timestamps)"
cp "$OUT/dex/classes.dex" "$OUT/stage/classes.dex"
touch -t 202601010000 "$OUT/stage/classes.dex"
(cd "$OUT/stage" && zip -q -X -r "$OUT/unaligned.apk" classes.dex)

if [ -d "$ROOT/lib" ] && [ -n "$(find "$ROOT/lib" -name "*.so" 2>/dev/null)" ]; then
    cp -R "$ROOT/lib" "$OUT/stage/lib"
    find "$OUT/stage/lib" -exec touch -t 202601010000 {} +
    # Native libs stored uncompressed (-0) for 4KB page alignment
    (cd "$OUT/stage" && zip -q -0 -X -r "$OUT/unaligned.apk" lib)
fi

UNSIGNED_APK="$OUT/clink-v${VER_NAME}-unsigned.apk"
"$ZIPALIGN" -f -p 4 "$OUT/unaligned.apk" "$UNSIGNED_APK"

echo "[6/6] binary privacy audit & signing"
AUDIT_PATTERNS="118\.196\.99\.117|137\.131\.52\.192|diag\.122907|0d4dbfd3|0818c607|REQUEST_INSTALL_PACKAGES|A15H|甲骨文"
if strings "$OUT/dex/classes.dex" | grep -En "$AUDIT_PATTERNS"; then
    echo "FAIL: forbidden private string detected in classes.dex!" >&2
    exit 1
fi
echo "PASS: binary privacy audit clean."

FINAL_APK="$OUT/clink-v${VER_NAME}-foss.apk"
if [ "${UNSIGNED:-0}" = "1" ]; then
    echo "Unsigned APK ready: $UNSIGNED_APK"
    exit 0
fi

KS="${KEYSTORE_PATH:-$ROOT/clink-foss.keystore}"
KS_ALIAS="${KEY_ALIAS:-clink}"
KS_PASS="${KEYSTORE_PASS:-}"
if [ -f "$KS" ] && [ -n "$KS_PASS" ]; then
    "$APKSIGNER" sign \
        --ks "$KS" \
        --ks-key-alias "$KS_ALIAS" \
        --ks-pass "pass:$KS_PASS" \
        --key-pass "pass:${KEY_PASS:-$KS_PASS}" \
        --out "$FINAL_APK" \
        "$UNSIGNED_APK"
    "$APKSIGNER" verify --print-certs "$FINAL_APK"
    echo "Signed APK ready: $(ls -lh "$FINAL_APK" | awk '{print $5}') -> $FINAL_APK"
else
    echo "No signing keystore provided; unsigned APK available at: $UNSIGNED_APK"
fi

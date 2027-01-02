#!/usr/bin/env bash
# build_apk.sh - Master orchestrator for building, dexing, packaging, and signing Antigravity APK.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
export PROJECT_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
export BUILD_DIR="$PROJECT_ROOT/build"
export DIST_DIR="$PROJECT_ROOT/dist"
export APP_DIR="$PROJECT_ROOT/app"
export TOOLS_DIR="$PROJECT_ROOT/tools"

if [ -d "/data/user/0/com.agy.dev/files" ] && [ -w "/data/user/0/com.agy.dev/files" ]; then
    export HOME="/data/user/0/com.agy.dev/files"
    export PATH="/data/user/0/com.agy.dev/files/usr/bin:$PATH"
elif [ -d "/data/user/0/com.agy/files" ] && [ -w "/data/user/0/com.agy/files" ]; then
    export HOME="/data/user/0/com.agy/files"
    export PATH="/data/user/0/com.agy/files/usr/bin:$PATH"
fi
export LANG=C.UTF-8
export LC_ALL=C.UTF-8

export FAST_BUILD=0
export DEV_MODE=0
export NO_BYPASS="${NO_BYPASS:-1}"
if [ "${REGION_BYPASS:-0}" = "1" ] || [ "${BYPASS:-0}" = "1" ]; then export NO_BYPASS=0; fi
if [ "${SKIP_GATES:-0}" = "1" ]; then export NO_BYPASS=1; fi
export CUSTOM_PREFIX=""
export CUSTOM_OUT=""

while [ $# -gt 0 ]; do
    case "$1" in
        --fast)
            export FAST_BUILD=1
            shift
            ;;
        --dev|-d)
            export DEV_MODE=1
            shift
            ;;
        --bypass|--region-bypass)
            export NO_BYPASS=0
            shift
            ;;
        --no-bypass|--nobypass|--no-region-bypass|--skip-gates|--no-gates|--standard)
            export NO_BYPASS=1
            shift
            ;;
        --prefix)
            export CUSTOM_PREFIX="$2"
            shift 2
            ;;
        --out|-o)
            export CUSTOM_OUT="$2"
            shift 2
            ;;
        *)
            echo "[WARNING] Unknown argument: $1" >&2
            shift
            ;;
    esac
done

BASE_PREFIX="${CUSTOM_PREFIX:-antigravity}"

if [ -n "$CUSTOM_OUT" ]; then
    OUT_APK="$CUSTOM_OUT"
    EDITION_LABEL="CUSTOM OUTPUT ($OUT_APK)"
elif [ "$DEV_MODE" = "1" ]; then
    if [ "$NO_BYPASS" = "0" ]; then
        OUT_APK="$DIST_DIR/${BASE_PREFIX}-dev-region-bypass.apk"
        EDITION_LABEL="DEV EDITION WITH REGION BYPASS (com.agy.dev, port 45158, debuggable)"
    else
        OUT_APK="$DIST_DIR/${BASE_PREFIX}-dev.apk"
        EDITION_LABEL="DEV EDITION STANDARD (com.agy.dev, port 45158, debuggable, standard gates)"
    fi
else
    if [ "$NO_BYPASS" = "0" ]; then
        OUT_APK="$DIST_DIR/${BASE_PREFIX}-region-bypass.apk"
        EDITION_LABEL="RELEASE EDITION WITH REGION BYPASS (com.agy, port 45157, with account eligibility bypass)"
    else
        OUT_APK="$DIST_DIR/${BASE_PREFIX}.apk"
        EDITION_LABEL="RELEASE EDITION STANDARD (com.agy, port 45157, original gates)"
    fi
fi


echo "============================================================"
echo "  ANTIGRAVITY V2 APK BUILD PIPELINE"
echo "  $EDITION_LABEL"
if [ "$FAST_BUILD" = "1" ]; then
    echo "  [MODE: FAST ITERATION (UNCOMPRESSED ASSETS & CACHE)]"
fi
echo "============================================================"

# Locate JDK 17 if java/javac are not already on PATH (e.g., Android userspace).
if ! command -v javac >/dev/null 2>&1 && [ -n "${PREFIX:-}" ] && [ -x "$PREFIX/lib/jvm/java-17-openjdk/bin/javac" ]; then
    export JAVA_HOME="$PREFIX/lib/jvm/java-17-openjdk"
    export PATH="$JAVA_HOME/bin:$PATH"
fi

# Check host tools
for tool in python3 aapt javac java apksigner; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "[ERROR] Missing required build tool: $tool" >&2
        exit 1
    fi
done
if [ -n "$(find "$APP_DIR/src/main/java" -name '*.kt' -print -quit 2>/dev/null || true)" ] && ! command -v kotlinc >/dev/null 2>&1; then
    echo "[ERROR] Missing required build tool: kotlinc" >&2
    exit 1
fi

# Clean previous build artifacts
echo "[*] Cleaning build directories..."
rm -rf "$BUILD_DIR/gen" "$BUILD_DIR/res" "$BUILD_DIR/obj" "$BUILD_DIR/dex" "$BUILD_DIR/staging" \
       "$BUILD_DIR/unaligned.apk" "$BUILD_DIR/aligned.apk"
mkdir -p "$BUILD_DIR/gen" "$BUILD_DIR/res" "$BUILD_DIR/obj" "$BUILD_DIR/dex" "$BUILD_DIR/staging" "$DIST_DIR"

# Compile liblse_compat.so for ARMv8.0 GNU/Linux if a glibc compiler is available (never Bionic Android clang)
if command -v aarch64-linux-gnu-gcc >/dev/null 2>&1; then
    echo "[*] Compiling liblse_compat.so targeting ARMv8.0-A GNU/Linux..."
    CC="aarch64-linux-gnu-gcc" bash "$PROJECT_ROOT/env/liblse_compat/build.sh"
elif command -v clang >/dev/null 2>&1 && [ "$(uname -m)" = "aarch64" ] \
    && [ "$(uname -o 2>/dev/null || true)" != "Android" ] \
    && ! clang -dumpmachine 2>/dev/null | grep -qi android; then
    echo "[*] Compiling liblse_compat.so targeting ARMv8.0-A GNU/Linux..."
    bash "$PROJECT_ROOT/env/liblse_compat/build.sh"
fi

# Ensure official Firebase Crashlytics deps are cached when google-services.json is present
if [ -f "$APP_DIR/google-services.json" ]; then
    echo -e "\n>>> [0/8] Ensuring Firebase Crashlytics SDK dependencies..."
    python3 "$SCRIPT_DIR/fetch_firebase_deps.py"
fi

# Phase 01: Config Generation (creates BuildConfig.java, gen.xml, and build/AndroidManifest.xml)
echo -e "\n>>> [1/8] Generating Configs..."
python3 "$SCRIPT_DIR/01_gen_config.py" "$BUILD_DIR"

TARGET_MANIFEST="$BUILD_DIR/AndroidManifest.xml"

# Phase 02: Generate R.java
echo -e "\n>>> [2/8] Generating R.java..."
bash "$SCRIPT_DIR/02_r_java.sh" "$BUILD_DIR/gen" "$TARGET_MANIFEST" "$APP_DIR/src/main/res" "$TOOLS_DIR/android.jar" "$BUILD_DIR/res"

# Phase 03: Compile Java Sources
echo -e "\n>>> [3/8] Compiling Java Sources..."
bash "$SCRIPT_DIR/03_compile_java.sh" "$BUILD_DIR/obj" "$BUILD_DIR/gen" "$APP_DIR/src/main/java" "$TOOLS_DIR/android.jar"

# Phase 04: D8 Dexing
echo -e "\n>>> [4/8] Converting Bytecode to classes.dex (D8)..."
bash "$SCRIPT_DIR/04_dex.sh" "$BUILD_DIR/dex" "$BUILD_DIR/obj" "$TOOLS_DIR/r8.jar" "$TOOLS_DIR/android.jar" 24

# Phase 05: Stage Assets
echo -e "\n>>> [5/8] Staging Runtime and Web Assets..."
STAGE_FLAGS=()
if [ "$NO_BYPASS" = "1" ]; then
    STAGE_FLAGS+=(--no-bypass)
else
    STAGE_FLAGS+=(--region-bypass)
fi
python3 "$SCRIPT_DIR/05_stage_assets.py" "$BUILD_DIR/staging" "${STAGE_FLAGS[@]}"

# Phase 06: Package Unaligned APK
echo -e "\n>>> [6/8] Packaging Unaligned APK..."
bash "$SCRIPT_DIR/06_package.sh" "$BUILD_DIR/unaligned.apk" "$TARGET_MANIFEST" "$APP_DIR/src/main/res" "$TOOLS_DIR/android.jar" "$BUILD_DIR/staging/assets" "$BUILD_DIR/dex/classes.dex" "$BUILD_DIR/res"

# Phase 07: ZipAlign
echo -e "\n>>> [7/8] ZipAligning APK..."
python3 "$SCRIPT_DIR/align.py" "$BUILD_DIR/unaligned.apk" "$BUILD_DIR/aligned.apk" 4

# Phase 08: Sign and Verify APK
echo -e "\n>>> [8/8] Signing and Verifying APK..."
bash "$SCRIPT_DIR/08_sign.sh" "$BUILD_DIR/aligned.apk" "$OUT_APK" "$TOOLS_DIR/debug.keystore"
bash "$SCRIPT_DIR/09_verify.sh" "$OUT_APK"

echo "============================================================"
echo "  BUILD SUCCESSFUL! APK CREATED:"
echo "  $OUT_APK ($(stat -c%s "$OUT_APK") bytes)"
echo "============================================================"

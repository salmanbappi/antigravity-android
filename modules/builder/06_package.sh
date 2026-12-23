#!/usr/bin/env bash
# 06_package.sh - Packages Android resources, assets, and classes.dex into unaligned.apk.
set -euo pipefail

export ANDROID_DATA="${ANDROID_DATA:-/data}"

UNALIGNED_APK="${1:-$BUILD_DIR/unaligned.apk}"
MANIFEST="${2:-$APP_DIR/src/main/AndroidManifest.xml}"
RES_DIR="${3:-$APP_DIR/src/main/res}"
ANDROID_JAR="${4:-$TOOLS_DIR/android.jar}"
STAGE_ASSETS="${5:-$BUILD_DIR/staging/assets}"
DEX_FILE="${6:-$BUILD_DIR/dex/classes.dex}"
BUILD_RES_DIR="${7:-${BUILD_DIR:-}/res}"

RES_ARGS=()
if [ -n "${BUILD_RES_DIR:-}" ] && [ -d "$BUILD_RES_DIR" ]; then
    RES_ARGS+=(-S "$BUILD_RES_DIR")
fi
RES_ARGS+=(-S "$RES_DIR" --auto-add-overlay)

echo "[*] [06_package] Packaging base resources into unaligned APK..."
aapt package -f \
    -M "$MANIFEST" \
    "${RES_ARGS[@]}" \
    -I "$ANDROID_JAR" \
    -F "$UNALIGNED_APK"

echo "[*] [06_package] Injecting classes*.dex, native libs, and assets into APK..."
PROJECT_ROOT="${PROJECT_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
FIREBASE_JNI_DIR="${FIREBASE_JNI_DIR:-$PROJECT_ROOT/cache/firebase_deps/jni}"
python3 - "$UNALIGNED_APK" "$DEX_FILE" "$STAGE_ASSETS" "$FIREBASE_JNI_DIR" <<'PY'
import sys, zipfile, os, re

apk_path = sys.argv[1]
dex_path = sys.argv[2]
assets_dir = sys.argv[3]
jni_dir = sys.argv[4]

dex_dir = os.path.dirname(dex_path) or "."
dex_files = sorted(
    [f for f in os.listdir(dex_dir) if re.match(r"^classes\d*\.dex$", f)],
    key=lambda n: (0 if n == "classes.dex" else int(n[7:-4])),
)

with zipfile.ZipFile(apk_path, "a", compression=zipfile.ZIP_DEFLATED) as z:
    for df in dex_files:
        z.write(os.path.join(dex_dir, df), df)
    if os.path.isdir(jni_dir):
        for root, dirs, files in os.walk(jni_dir):
            for f in files:
                if f.endswith(".so"):
                    full = os.path.join(root, f)
                    rel = os.path.join("lib", os.path.relpath(full, jni_dir))
                    z.write(full, rel, compress_type=zipfile.ZIP_DEFLATED)
    if os.path.isdir(assets_dir):
        staging_parent = os.path.dirname(assets_dir)
        for root, dirs, files in os.walk(assets_dir):
            for f in files:
                full = os.path.join(root, f)
                rel = os.path.relpath(full, staging_parent)
                # Avoid recompressing already-compressed archives
                comp = zipfile.ZIP_STORED if f.endswith(('.gz', '.tgz', '.zip', '.png', '.jpg')) else zipfile.ZIP_DEFLATED
                z.write(full, rel, compress_type=comp)
PY

echo "[OK] [06_package] Created $(stat -c%s "$UNALIGNED_APK") bytes unaligned.apk"

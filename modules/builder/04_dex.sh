#!/usr/bin/env bash
# 04_dex.sh - Converts compiled Java/Kotlin bytecode into classes.dex via D8/R8.
set -euo pipefail

if ! command -v java >/dev/null 2>&1 && [ -n "${PREFIX:-}" ] && [ -x "$PREFIX/lib/jvm/java-17-openjdk/bin/java" ]; then
    export JAVA_HOME="$PREFIX/lib/jvm/java-17-openjdk"
    export PATH="$JAVA_HOME/bin:$PATH"
fi

DEX_DIR="${1:-$BUILD_DIR/dex}"
OBJ_DIR="${2:-$BUILD_DIR/obj}"
R8_JAR="${3:-$TOOLS_DIR/r8.jar}"
ANDROID_JAR="${4:-$TOOLS_DIR/android.jar}"
MIN_API="${5:-24}"

BUILD_DIR="${BUILD_DIR:-$(dirname "$OBJ_DIR")}"
CLASS_LIST="$BUILD_DIR/class_files.txt"

echo "[*] [04_dex] Running D8 dexer..."
mkdir -p "$DEX_DIR" "$BUILD_DIR"

find "$OBJ_DIR" -name '*.class' > "$CLASS_LIST"
[ -s "$CLASS_LIST" ] || { echo "Error: no class files found under $OBJ_DIR" >&2; exit 1; }

# D8 CLI does not accept raw directories directly (throws 'Unsupported source file type').
# We pass classes via @argfile to eliminate ARG_MAX command line overflow.
D8_MODE_FLAG="--release"
if [ "${DEV_MODE:-0}" = "1" ]; then
    D8_MODE_FLAG="--debug"
fi

PROJECT_ROOT="${PROJECT_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
FIREBASE_JARS_DIR="${FIREBASE_JARS_DIR:-$PROJECT_ROOT/cache/firebase_deps/jars}"
EXTRA_JARS=()
if [ -d "$FIREBASE_JARS_DIR" ]; then
    for jar in "$FIREBASE_JARS_DIR"/*.jar; do
        [ -f "$jar" ] && EXTRA_JARS+=("$jar")
    done
fi

# Include kotlin-stdlib only when Kotlin sources are present and firebase_deps didn't already supply it.
HAS_FIREBASE_STDLIB="$(find "$FIREBASE_JARS_DIR" -maxdepth 1 -name '*kotlin-stdlib*.jar' -print -quit 2>/dev/null || true)"
if [ -z "$HAS_FIREBASE_STDLIB" ] && [ -n "$(find "$PROJECT_ROOT/app/src/main/java" -name '*.kt' -print -quit 2>/dev/null || true)" ]; then
    KOTLIN_STDLIB=""
    if [ -n "${KOTLIN_HOME:-}" ] && [ -f "$KOTLIN_HOME/lib/kotlin-stdlib.jar" ]; then
        KOTLIN_STDLIB="$KOTLIN_HOME/lib/kotlin-stdlib.jar"
    elif [ -n "${PREFIX:-}" ] && [ -f "$PREFIX/opt/kotlin/lib/kotlin-stdlib.jar" ]; then
        KOTLIN_STDLIB="$PREFIX/opt/kotlin/lib/kotlin-stdlib.jar"
    elif command -v kotlinc >/dev/null 2>&1; then
        KOTLINC_BIN="$(command -v kotlinc)"
        KOTLINC_ROOT="$(cd "$(dirname "$(readlink -f "$KOTLINC_BIN" 2>/dev/null || echo "$KOTLINC_BIN")")/.." && pwd)"
        [ -f "$KOTLINC_ROOT/lib/kotlin-stdlib.jar" ] && KOTLIN_STDLIB="$KOTLINC_ROOT/lib/kotlin-stdlib.jar"
    fi
    if [ -n "$KOTLIN_STDLIB" ]; then
        EXTRA_JARS+=("$KOTLIN_STDLIB")
    fi
fi

java -cp "$R8_JAR" com.android.tools.r8.D8 \
    "$D8_MODE_FLAG" \
    --output "$DEX_DIR" \
    --lib "$ANDROID_JAR" \
    --min-api "$MIN_API" \
    "@$CLASS_LIST" \
    "${EXTRA_JARS[@]}"

[ -f "$DEX_DIR/classes.dex" ] || { echo "Error: D8 did not produce classes.dex" >&2; exit 1; }
DEX_COUNT=$(find "$DEX_DIR" -maxdepth 1 -name 'classes*.dex' | wc -l)
TOTAL_DEX_BYTES=$(find "$DEX_DIR" -maxdepth 1 -name 'classes*.dex' -exec stat -c%s {} + | awk '{s+=$1} END {print s}')
echo "[OK] [04_dex] Produced $DEX_COUNT dex file(s) ($TOTAL_DEX_BYTES bytes total) in $DEX_DIR"

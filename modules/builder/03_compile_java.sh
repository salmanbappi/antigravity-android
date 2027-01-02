#!/usr/bin/env bash
# 03_compile_java.sh - Compiles Kotlin and Java sources (plus generated R/BuildConfig).
set -euo pipefail

OBJ_DIR="${1:-${BUILD_DIR:-}/obj}"
GEN_DIR="${2:-${BUILD_DIR:-}/gen}"
SRC_DIR="${3:-${APP_DIR:-}/src/main/java}"
ANDROID_JAR="${4:-${TOOLS_DIR:-}/android.jar}"

# Locate JDK 17 if java/javac are not already on PATH (e.g., Android userspace).
if ! command -v javac >/dev/null 2>&1 && [ -n "${PREFIX:-}" ] && [ -x "$PREFIX/lib/jvm/java-17-openjdk/bin/javac" ]; then
    export JAVA_HOME="$PREFIX/lib/jvm/java-17-openjdk"
    export PATH="$JAVA_HOME/bin:$PATH"
fi

echo "[*] [03_compile_java] Compiling Kotlin/Java sources..."
mkdir -p "$OBJ_DIR"

BUILD_DIR="${BUILD_DIR:-$(dirname "$OBJ_DIR")}"
JAVA_ARG_FILE="$BUILD_DIR/java_sources.txt"
KT_ARG_FILE="$BUILD_DIR/kotlin_sources.txt"

JAVA_COUNT=$(find "$SRC_DIR" -name '*.java' | wc -l)
KT_COUNT=$(find "$SRC_DIR" -name '*.kt' | wc -l)
GEN_COUNT=$(find "$GEN_DIR" -name '*.java' | wc -l)

[ $((JAVA_COUNT + KT_COUNT)) -gt 0 ] || { echo "Error: no java/kotlin sources found under $SRC_DIR" >&2; exit 1; }
[ "$GEN_COUNT" -gt 0 ] || { echo "Error: no generated sources found under $GEN_DIR" >&2; exit 1; }

mkdir -p "$BUILD_DIR"

PROJECT_ROOT="${PROJECT_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
FIREBASE_JARS_DIR="${FIREBASE_JARS_DIR:-$PROJECT_ROOT/cache/firebase_deps/jars}"
CP="$ANDROID_JAR"
if [ -d "$FIREBASE_JARS_DIR" ]; then
    for jar in "$FIREBASE_JARS_DIR"/*.jar; do
        [ -f "$jar" ] && CP="$CP:$jar"
    done
fi

KOTLIN_STDLIB=""
KOTLIN_NO_STDLIB_FLAG=()
if [ "$KT_COUNT" -gt 0 ]; then
    command -v kotlinc >/dev/null 2>&1 || { echo "Error: kotlinc is required to compile $KT_COUNT Kotlin source(s)" >&2; exit 1; }
    EXISTING_STDLIB="$(find "$FIREBASE_JARS_DIR" -maxdepth 1 -name '*kotlin-stdlib*.jar' -print -quit 2>/dev/null || true)"
    if [ -n "$EXISTING_STDLIB" ]; then
        # Reuse the stdlib already provided by firebase_deps to avoid duplicate classes during dexing.
        KOTLIN_STDLIB="$EXISTING_STDLIB"
        KOTLIN_NO_STDLIB_FLAG=(-no-stdlib)
    elif [ -n "${KOTLIN_HOME:-}" ] && [ -f "$KOTLIN_HOME/lib/kotlin-stdlib.jar" ]; then
        KOTLIN_STDLIB="$KOTLIN_HOME/lib/kotlin-stdlib.jar"
    elif [ -n "${PREFIX:-}" ] && [ -f "$PREFIX/opt/kotlin/lib/kotlin-stdlib.jar" ]; then
        KOTLIN_STDLIB="$PREFIX/opt/kotlin/lib/kotlin-stdlib.jar"
    else
        KOTLINC_BIN="$(command -v kotlinc)"
        KOTLINC_ROOT="$(cd "$(dirname "$(readlink -f "$KOTLINC_BIN" 2>/dev/null || echo "$KOTLINC_BIN")")/.." && pwd)"
        [ -f "$KOTLINC_ROOT/lib/kotlin-stdlib.jar" ] && KOTLIN_STDLIB="$KOTLINC_ROOT/lib/kotlin-stdlib.jar"
    fi
    [ -n "$KOTLIN_STDLIB" ] || { echo "Error: kotlin-stdlib.jar not found" >&2; exit 1; }

    # Compile Kotlin first; pass Java & generated source roots so Kotlin resolves Java symbols.
    find "$SRC_DIR" -name '*.kt' | sort > "$KT_ARG_FILE"
    {
        cat "$KT_ARG_FILE"
        find "$SRC_DIR" "$GEN_DIR" -name '*.java' | sort
    } > "$BUILD_DIR/kotlin_all_inputs.txt"
    # Quote paths for kotlinc @argfile safely.
    sed -i 's/.*/"&"/' "$BUILD_DIR/kotlin_all_inputs.txt"

    echo "[*] [03_compile_java] Compiling $KT_COUNT Kotlin file(s) with kotlinc (-jvm-target 1.8)..."
    kotlinc \
        -jvm-target 1.8 \
        -Xno-call-assertions \
        -Xno-param-assertions \
        -nowarn \
        "${KOTLIN_NO_STDLIB_FLAG[@]}" \
        -cp "$CP:$KOTLIN_STDLIB" \
        -d "$OBJ_DIR" \
        "@$BUILD_DIR/kotlin_all_inputs.txt"

    CP="$CP:$OBJ_DIR:$KOTLIN_STDLIB"
fi

# Compile remaining Java sources plus generated R/BuildConfig.
find "$SRC_DIR" "$GEN_DIR" -name '*.java' | sort | sed 's/.*/"&"/' > "$JAVA_ARG_FILE"
if [ -s "$JAVA_ARG_FILE" ]; then
    echo "[*] [03_compile_java] Compiling $((JAVA_COUNT + GEN_COUNT)) Java file(s) with javac..."
    javac -encoding UTF-8 -J-Dfile.encoding=UTF-8 \
        -source 1.8 -target 1.8 \
        -d "$OBJ_DIR" \
        -cp "$CP" \
        "@$JAVA_ARG_FILE"
fi

echo "[OK] [03_compile_java] Compiled $(find "$OBJ_DIR" -name '*.class' | wc -l) classes into $OBJ_DIR ($KT_COUNT kt, $JAVA_COUNT java, $GEN_COUNT gen)"

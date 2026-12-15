#!/usr/bin/env bash
# decaf4j: an IDE on Swing, painting through Java2D's OpenGL pipeline.
#
#   ./run.sh [folder-or-file ...]    e.g. ./run.sh ~/projects/foo
#   ./run.sh --diff LEFT RIGHT
#   ./run.sh --merge BASE OURS THEIRS [--output FILE]
#
# Runs on the JDK 28 early-access build pinned in jdk.txt (downloaded on first use); BENCH_JDK overrides it.
# Extra JVM flags go in JAVA_OPTS, e.g. JAVA_OPTS="-Dsun.java2d.opengl=false" to compare with the default pipeline.
set -euo pipefail

# Make paths absolute before changing directory, so relative paths keep working; options such as --diff pass through.
# (Not realpath -m, which macOS's realpath lacks; a path may name a file not written yet, such as --output's.)
ARGS=()
for arg in "$@"; do
    if [[ "$arg" == --* ]] || [[ "$arg" == /* ]]; then
        ARGS+=("$arg")
    else
        ARGS+=("$PWD/$arg")
    fi
done
cd "$(dirname "$0")"
source ./build.sh

exec "$JDK/bin/java" "${JAVA_FLAGS[@]}" -Dsun.java2d.opengl=true ${JAVA_OPTS:-} -cp "$CLASSPATH" decaf4j.Main ${ARGS[@]+"${ARGS[@]}"}

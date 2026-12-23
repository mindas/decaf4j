#!/usr/bin/env bash
# decaf4j: an IDE on Swing, painting through Java2D's OpenGL pipeline.
#
#   ./run.sh [folder-or-file ...]    e.g. ./run.sh ~/projects/foo
#   ./run.sh --diff LEFT RIGHT
#   ./run.sh --changes FOLDER REVISION   the project, and a window of what differs between REVISION and its files
#   ./run.sh --merge BASE OURS THEIRS [--output FILE]
#
# Runs on the JDK 28 early-access build pinned in jdk.txt (downloaded on first use); BENCH_JDK overrides it.
# Extra JVM flags go in JAVA_OPTS, e.g. JAVA_OPTS="-Dsun.java2d.opengl=false" to compare with the default pipeline.
set -euo pipefail

# The middle of the window this is run from, for decaf4j to open on the same monitor. On X11 that is the active window,
# asked for before anything is built, while it still is. Elsewhere, or without xprop and xwininfo, it stays empty, and
# decaf4j opens on the monitor the mouse pointer is on.
STARTED_AT=""
if [[ -n "${DISPLAY:-}" ]] && command -v xprop >/dev/null && command -v xwininfo >/dev/null; then
    window="$(xprop -root _NET_ACTIVE_WINDOW 2>/dev/null | grep -oE '0x[0-9a-f]+' | head -1 || true)"
    if [[ -n "$window" ]] && [[ "$window" != 0x0 ]]; then
        STARTED_AT="$(LC_ALL=C xwininfo -id "$window" 2>/dev/null | awk '
            /Absolute upper-left X:/ { x = $NF }
            /Absolute upper-left Y:/ { y = $NF }
            /^  Width:/ { width = $NF }
            /^  Height:/ { height = $NF }
            END { if (width) { printf "%d,%d", x + width / 2, y + height / 2 } }' || true)"
    fi
fi

# Make paths absolute before changing directory, so relative paths keep working; options such as --diff pass through,
# and so does --changes' REVISION, which is not a path.
# (Not realpath -m, which macOS's realpath lacks; a path may name a file not written yet, such as --output's.)
ARGS=()
for arg in "$@"; do
    if [[ "$arg" == --* ]] || [[ "$arg" == /* ]] || { [[ "${1:-}" == --changes ]] && (( ${#ARGS[@]} == 2 )); }; then
        ARGS+=("$arg")
    else
        ARGS+=("$PWD/$arg")
    fi
done
cd "$(dirname "$0")"
source ./build.sh

# On macOS, the name and icon the Dock and the app switcher show from the start, which are java's otherwise. (Main sets
# them too, for the menu bar and for launches without this script; only macOS's java accepts -Xdock.)
DOCK_FLAGS=()
if [[ "$(uname -s)" == Darwin ]]; then
    DOCK_FLAGS=(-Xdock:name=decaf4j "-Xdock:icon=$PWD/resources/decaf4j/icon-256.png")
fi

exec "$JDK/bin/java" "${JAVA_FLAGS[@]}" ${DOCK_FLAGS[@]+"${DOCK_FLAGS[@]}"} -Dsun.java2d.opengl=true \
    "-Ddecaf4j.startedAt=$STARTED_AT" ${JAVA_OPTS:-} \
    -cp "$CLASSPATH" decaf4j.Main ${ARGS[@]+"${ARGS[@]}"}

#!/usr/bin/env bash
# Fetches the JDK and dependencies and compiles src/ into out/. Sourced by run.sh and test.sh; sets JDK, CLASSPATH and
# JAVA_FLAGS.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

# Java encodes file names in the locale's charset; under a non-UTF-8 locale (such as POSIX, as cron and some launchers
# start programs) a name like "naïve.txt" cannot even be opened. C.UTF-8 changes only the charset, not the language.
if [[ "$(locale charmap 2>/dev/null)" != "UTF-8" ]]; then
    export LC_ALL=C.UTF-8
fi

# Checks the "<sum>  <file>" line on stdin with SHA-$1. shasum comes first: newer macOS also has BSD sha256sum and
# sha1sum, which take neither --quiet nor a check list on stdin; minimal Linux images may have only GNU coreutils.
check_sha() {
    if command -v shasum >/dev/null; then
        shasum -a "$1" -c --quiet
    else
        "sha$1sum" -c --quiet
    fi
}

# The platform, as jdk.txt names it and as OpenJFX's jars name it in their classifier.
case "$(uname -s)-$(uname -m)" in
    Linux-x86_64) platform=linux-x64 javafx_platform=linux ;;
    Linux-aarch64 | Linux-arm64) platform=linux-aarch64 javafx_platform=linux-aarch64 ;;
    Darwin-arm64) platform=macos-aarch64 javafx_platform=mac-aarch64 ;;
    Darwin-x86_64) platform=macos-x64 javafx_platform=mac ;;
    MINGW*-* | MSYS*-* | CYGWIN*-*) platform=windows-x64 javafx_platform=win ;;
    *) platform=unknown javafx_platform=unknown ;;
esac

# The JDK: BENCH_JDK if set, else the JDK 28 early-access build pinned in jdk.txt for this platform, downloaded once
# (checking its SHA-256) into ~/.cache/decaf4j/jdk. ./update-jdk.sh moves the pin to the newest build.
if [[ -n "${BENCH_JDK:-}" ]]; then
    JDK="$BENCH_JDK"
else
    read -r _ jdk_url jdk_sha256 < <(grep "^$platform " jdk.txt || true) || true
    if [[ -z "${jdk_url:-}" ]]; then
        echo "jdk.txt has no JDK for $platform: set BENCH_JDK to a JDK 28 home" >&2
        exit 1
    fi
    jdk_cache="${XDG_CACHE_HOME:-$HOME/.cache}/decaf4j/jdk"
    JDK="$jdk_cache/$(basename "$jdk_url" .tar.gz)"
    if [[ ! -x "$JDK/bin/javac" ]]; then
        echo "fetching $(basename "$jdk_url")"
        mkdir -p "$jdk_cache"
        curl -sfLo "$JDK.tar.gz.part" "$jdk_url"
        echo "$jdk_sha256  $JDK.tar.gz.part" | check_sha 256
        rm -rf "$JDK.part"
        mkdir -p "$JDK.part"
        tar -xzf "$JDK.tar.gz.part" -C "$JDK.part"
        # The archive holds jdk-28/ on Linux and jdk-28.jdk/Contents/Home/ on macOS.
        home="$(dirname "$(dirname "$(find "$JDK.part" -path '*/bin/javac' | head -1)")")"
        mv "$home" "$JDK"
        rm -rf "$JDK.part" "$JDK.tar.gz.part"
    fi
fi
if [[ ! -x "$JDK/bin/javac" ]]; then
    echo "No JDK at $JDK" >&2
    exit 1
fi

# Fetch the jars listed in deps.txt from Maven Central, checking each one's SHA-1. A classifier of {platform} is this
# platform's, as OpenJFX names it. OpenJFX's jars go in lib/javafx, for the module path (JavaFX is only supported as
# modules), and jars there that deps.txt no longer lists are taken away, so two versions are never on it at once.
mkdir -p lib/javafx
wanted=()
while IFS=: read -r group artifact version classifier; do
    classifier="${classifier//\{platform\}/$javafx_platform}"
    dir=lib
    [[ "$group" == org.openjfx ]] && dir=lib/javafx
    file="$artifact-$version${classifier:+-$classifier}.jar"
    wanted+=("$dir/$file")
    [[ -f "$dir/$file" ]] && continue
    url="https://repo1.maven.org/maven2/${group//.//}/$artifact/$version/$file"
    echo "fetching $file"
    curl -sfo "$dir/$file.part" "$url"
    echo "$(curl -sf "$url.sha1")  $dir/$file.part" | check_sha 1
    mv "$dir/$file.part" "$dir/$file"
done < <(grep -v '^#' deps.txt)
for jar in lib/javafx/*.jar; do
    [[ -e "$jar" ]] || continue
    [[ " ${wanted[*]} " == *" $jar "* ]] || rm -f "$jar"
done
LIBS="$(ls lib/*.jar | tr '\n' ':')"
CLASSPATH="$PWD/out:$LIBS"
# JavaFX, for the HTML and Markdown previews' WebView, embedded in Swing by javafx.swing; its native libraries load
# from its jars, which needs native access.
JAVAFX_JARS="$(ls lib/javafx/*.jar | tr '\n' ':')"
JAVAFX_FLAGS=(--module-path "$PWD/lib/javafx" --add-modules javafx.web,javafx.swing)

# Java 28 with its preview features enabled, so classes run only on JDK 28 with --enable-preview (run.sh and test.sh
# pass it as JAVA_FLAGS), and with the JDK's JSON API, which is still an incubator module: java warns that it is used
# each time it starts, until the API leaves incubation.
JAVAC_FLAGS=(--release 28 --enable-preview --add-modules jdk.incubator.json "${JAVAFX_FLAGS[@]}" -Xlint:all,-serial,-preview)
# javac's own task class is opened to decaf4j, so it can have javac analyse the file being edited and not every file
# that file needs, which in a large project takes seconds (decaf4j.analysis.JavaAnalyzer). The terminal calls the C
# library through the JDK's foreign function API to make a pseudo-terminal (decaf4j.terminal.Pty), which needs native
# access, as do JavaFX's native libraries. The attach API's internals are opened so the profiler can run jcmd's commands in
# another JVM without starting jcmd each second (decaf4j.profile.JavaProcess).
JAVA_FLAGS=(--enable-preview --add-modules jdk.incubator.json --add-exports jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED
    --add-exports jdk.attach/sun.tools.attach=ALL-UNNAMED "${JAVAFX_FLAGS[@]}"
    --enable-native-access=ALL-UNNAMED,javafx.graphics,javafx.media,javafx.web)

# Compiling takes seconds, so out/ is rebuilt only when what it is built from changed: every file in src/,
# runner/ and resources/ (by content, so a file put back with an old time still counts), the jars, the JDK, the flags and this
# script. Any change rebuilds it from nothing, so a class whose source was deleted or renamed never lingers.
# The fingerprint is written last, so a build that fails or is interrupted is redone on the next run.
if command -v sha256sum >/dev/null; then
    sha256=(sha256sum)
else
    sha256=(shasum -a 256)
fi
fingerprint="$(
    {
        echo "$JDK" "${JAVAC_FLAGS[*]}" "$LIBS" "$JAVAFX_JARS"
        find build.sh src runner resources -type f -print0 | LC_ALL=C sort -z | xargs -0 "${sha256[@]}"
    } | "${sha256[@]}"
)"
if [[ "$(cat out/.fingerprint 2>/dev/null)" != "$fingerprint" ]]; then
    rm -rf out
    "$JDK/bin/javac" -d out -cp "$LIBS" "${JAVAC_FLAGS[@]}" $(find src -name "*.java")
    # The test runner runs in the JVMs of projects' tests, which may be as old as Java 8, and is given to them as a folder of
    # its own. It is compiled against stubs of the JUnit classes it calls, which are not kept (see runner/README.md).
    stubs="$(mktemp -d)"
    "$JDK/bin/javac" -d "$stubs" --release 8 -Xlint:-options $(find runner/stubs -name "*.java")
    "$JDK/bin/javac" -d out/testrunner --release 8 -Xlint:all,-options,-serial -cp "$stubs" $(find runner/decaf4j -name "*.java")
    rm -rf "$stubs"
    # Images such as the logo, generated by assets/logo/generate.py, are loaded from the classpath.
    cp -r resources/. out/
    echo "$fingerprint" > out/.fingerprint
fi

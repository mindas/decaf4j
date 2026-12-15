#!/usr/bin/env bash
# Pins the newest JDK 28 early-access build from https://jdk.java.net/28 in jdk.txt, with the checksums the site
# publishes. build.sh downloads the pinned build on its next run. Early-access builds come out about weekly.
set -euo pipefail
cd "$(dirname "$0")"

page="$(curl -sfL https://jdk.java.net/28/)"
urls="$(grep -oE 'https://download.java.net/java/early_access/jdk28/[0-9]+/GPL/openjdk-[^"]*_(linux-x64|linux-aarch64|macos-aarch64|macos-x64)_bin\.tar\.gz' <<< "$page" | sort -u)"
if [[ -z "$urls" ]]; then
    echo "No JDK 28 builds found on https://jdk.java.net/28" >&2
    exit 1
fi
{
    echo "# The JDK that build.sh downloads and uses: a JDK 28 early-access build from https://jdk.java.net/28."
    echo "# One line per platform: platform, URL, SHA-256. Run ./update-jdk.sh to move to the newest build."
    while read -r url; do
        platform="$(sed -E 's/.*_(linux-x64|linux-aarch64|macos-aarch64|macos-x64)_bin\.tar\.gz/\1/' <<< "$url")"
        echo "$platform $url $(curl -sfL "$url.sha256")"
    done <<< "$urls"
} > jdk.txt.new
mv jdk.txt.new jdk.txt
echo "Pinned $(grep -oE 'openjdk-[^_]+' jdk.txt | head -1):"
grep -v '^#' jdk.txt | cut -d' ' -f1,2

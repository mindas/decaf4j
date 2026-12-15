#!/usr/bin/env bash
# Builds decaf4j.app, a macOS app that starts decaf4j from this checkout with ./run.sh, so it opens from Finder,
# Spotlight or Launchpad and can be kept in the Dock (the java process run.sh starts cannot: kept in the Dock, it is
# only java, which opens nothing).
#
#   ./mac-app.sh [folder]    puts decaf4j.app in folder, ~/Applications by default
#
# The app runs this checkout as it is when opened, building it as run.sh does, so it need not be made again after a
# change; only after moving the checkout. Its icon is made from the PNGs assets/logo/generate.py renders. What decaf4j
# prints goes to ~/Library/Logs/decaf4j.log.
set -euo pipefail
if [[ "$(uname -s)" != Darwin ]]; then
    echo "decaf4j.app is for macOS" >&2
    exit 1
fi
cd "$(dirname "$0")"
checkout="$PWD"
target="${1:-$HOME/Applications}"
mkdir -p "$target"
app="$(cd "$target" && pwd)/decaf4j.app"
part="$app.part"
rm -rf "$part"
mkdir -p "$part/Contents/MacOS" "$part/Contents/Resources"

# The icon, from the logo's PNGs: each size as itself and as the double-density copy of the size half as big.
scratch="$(mktemp -d)"
iconset="$scratch/decaf4j.iconset"
mkdir -p "$iconset"
for pair in 16:16x16 32:16x16@2x 32:32x32 64:32x32@2x 128:128x128 256:128x128@2x 256:256x256; do
    cp "resources/decaf4j/icon-${pair%%:*}.png" "$iconset/icon_${pair#*:}.png"
done
iconutil -c icns -o "$part/Contents/Resources/decaf4j.icns" "$iconset"
rm -rf "$scratch"

cat > "$part/Contents/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>en</string>
    <key>CFBundleDisplayName</key>
    <string>decaf4j</string>
    <key>CFBundleExecutable</key>
    <string>decaf4j</string>
    <key>CFBundleIconFile</key>
    <string>decaf4j</string>
    <key>CFBundleIdentifier</key>
    <string>local.decaf4j</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundleName</key>
    <string>decaf4j</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>1.0</string>
    <key>CFBundleVersion</key>
    <string>1</string>
    <key>LSMinimumSystemVersion</key>
    <string>11.0</string>
    <key>NSHighResolutionCapable</key>
    <true/>
</dict>
</plist>
PLIST

# The app's program. Opened from Finder or the Dock, a program gets none of the environment a terminal sets up (PATH,
# JAVA_HOME and the like), which decaf4j needs to find git, gh, mvn, gradle, sbt and JDKs as it does from a terminal;
# so run.sh starts in the user's login shell, interactive so that what .zshrc or .bashrc sets up counts too. Each step
# execs, so decaf4j runs as this process and the Dock shows it as this app rather than as java.
{
    echo '#!/bin/bash'
    echo "# Made by $checkout/mac-app.sh: starts decaf4j from that checkout."
    echo 'mkdir -p "$HOME/Library/Logs"'
    printf 'exec "${SHELL:-/bin/zsh}" -l -i -c '"'"'exec "$0" "$@"'"'"' %q "$@" </dev/null >>"$HOME/Library/Logs/decaf4j.log" 2>&1\n' \
        "$checkout/run.sh"
} > "$part/Contents/MacOS/decaf4j"
chmod +x "$part/Contents/MacOS/decaf4j"

rm -rf "$app"
mv "$part" "$app"
# So Finder and the Dock show the new icon rather than one they kept.
lsregister=/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister
if [[ -x "$lsregister" ]]; then
    "$lsregister" -f "$app"
fi
echo "made $app: open it, then Options › Keep in Dock"

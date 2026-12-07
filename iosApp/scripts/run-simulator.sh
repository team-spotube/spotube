#!/bin/bash
# Builds the Debug app with xcodebuild, installs it on a booted iOS simulator and launches
# it, streaming the app's stdout/stderr (Kotlin println, NSLog) to this terminal.
#
# Used by the "iosApp (Simulator)" Android Studio run configuration (.run/), because
# Android Studio's own Xcode run configuration crashes with Xcode 27.2
# ("-[ActiveRunContextStoring storedRunContextContainerPath]: unrecognized selector").
# It has no debugger attached; use Xcode for breakpoints in Swift.
#
# Usage: iosApp/scripts/run-simulator.sh [simulator name or UDID]
#   Defaults to the first booted simulator, else boots "iPhone 17". SIMULATOR=... works too.
set -euo pipefail
cd "$(dirname "$0")/.."

export PATH="/opt/homebrew/bin:/usr/local/bin:$PATH"
export LANG=en_US.UTF-8 LC_ALL=en_US.UTF-8

TARGET="${1:-${SIMULATOR:-}}"
if [ -z "$TARGET" ]; then
  TARGET=$(xcrun simctl list devices booted | grep -m1 -oE '\([0-9A-F-]{36}\)' | tr -d '()' || true)
  TARGET="${TARGET:-iPhone 17}"
fi
echo "▶ Simulator: $TARGET"
xcrun simctl boot "$TARGET" 2>/dev/null || true   # no-op when already booted
open -a Simulator 2>/dev/null || true   # show its window when Simulator.app is installed
UDID=$(xcrun simctl list devices | grep -F "$TARGET" | grep -m1 -oE '\([0-9A-F-]{36}\)' | tr -d '()' || true)
UDID="${UDID:-$TARGET}"

# Outside the project, or Android Studio indexes Xcode's build output.
DERIVED="$HOME/Library/Developer/Xcode/DerivedData/Spotube-run-simulator"
echo "▶ Building (Debug)…"
# The scheme's pre-action runs scripts/ensure-pods.sh, so pods are installed as needed.
LOG="$PWD/build/run-simulator-build.log"
mkdir -p build
if ! xcodebuild -workspace iosApp.xcworkspace -scheme iosApp -configuration Debug \
     -destination "id=$UDID" -derivedDataPath "$DERIVED" build >"$LOG" 2>&1; then
  grep -E "error:|\*\* BUILD" "$LOG" | sort -u >&2
  echo "✖ Build failed. Full log: $LOG (pod install log: build/ensure-pods.log)" >&2
  exit 1
fi
echo "✔ Build succeeded."
APP="$DERIVED/Build/Products/Debug-iphonesimulator/Spotube.app"

BUNDLE_ID=$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$APP/Info.plist")
echo "▶ Installing ${BUNDLE_ID}…"
xcrun simctl install "$UDID" "$APP"
echo "▶ Launching (Ctrl-C / Stop quits the app)…"
# --console-pty needs a terminal; Android Studio's run window isn't one.
if [ -t 0 ] && [ -t 1 ]; then CONSOLE=--console-pty; else CONSOLE=--console; fi
exec xcrun simctl launch "$CONSOLE" --terminate-running-process "$UDID" "$BUNDLE_ID"

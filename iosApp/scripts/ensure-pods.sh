#!/bin/bash
# Runs `pod install` when iosApp/Pods is missing or out of date with the Podfile.
# Called by the shared iosApp scheme's build pre-action, so Xcode and Android Studio's
# iOS run configuration install pods by themselves. Pre-action output never shows in
# Xcode's build log, so it is written to iosApp/build/ensure-pods.log, and a failure
# raises a macOS notification.
set -u
cd "$(dirname "$0")/.." || exit 1

mkdir -p build
LOG="$PWD/build/ensure-pods.log"
exec >"$LOG" 2>&1
echo "ensure-pods: $(date)"
# Touched after each successful install: pod install leaves Podfile.lock alone when only
# the Podfile's hooks change, so its timestamp can't tell whether the Podfile was applied.
STAMP=Pods/.ensure-pods-stamp

if [ -f Pods/Manifest.lock ] && [ -f Podfile.lock ] \
   && diff -q Podfile.lock Pods/Manifest.lock >/dev/null \
   && [ -f "$STAMP" ] && [ ! Podfile -nt "$STAMP" ]; then
  echo "Pods are up to date."
  exit 0
fi

# Xcode runs scripts with a bare PATH and no locale; CocoaPods needs both.
export PATH="/opt/homebrew/bin:/usr/local/bin:$HOME/.rbenv/shims:$HOME/.rvm/bin:$HOME/.gem/bin:$PATH"
export LANG=en_US.UTF-8 LC_ALL=en_US.UTF-8

notify_failure() {
  echo "error: $1"
  osascript -e "display notification \"$1 See iosApp/build/ensure-pods.log\" with title \"Spotube: pod install failed\"" >/dev/null 2>&1
  exit 1
}

command -v pod >/dev/null || notify_failure "CocoaPods is not installed (brew install cocoapods)."
echo "Running pod install..."
pod install || notify_failure "pod install exited with an error."
touch "$STAMP"
echo "pod install finished."

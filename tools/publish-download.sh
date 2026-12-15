#!/usr/bin/env bash
# Publish a built release APK to the download repo that the in-app updater reads.
#   GH_TOKEN=<github token> tools/publish-download.sh <apk> <version> ["one change" ["another change" ...]]
# spotube.apk is always the latest; spotube_<version>.apk is kept for every release.
# version.json always points at spotube.apk; each notes argument becomes one line of its "notes" list
# (an argument with line breaks becomes several lines). LEGACY_NOTES=1 writes one markdown string instead, for
# the releases that older apps (before 6.2.4) must still be able to read.
set -euo pipefail

APK=${1:?usage: publish-download.sh <apk> <version> [note...]}
VERSION=${2:?usage: publish-download.sh <apk> <version> [note...]}
shift 2
NOTES=$(printf '%s\n' "$@")
: "${GH_TOKEN:?set GH_TOKEN to a GitHub token with push access}"
REPO_URL=https://github.com/ejjat0909/spotube-download.git
DIR=${DOWNLOAD_REPO_DIR:-/workspace/spotube-download}
RAW=https://raw.githubusercontent.com/ejjat0909/spotube-download/main

[ -f "$APK" ] || { echo "no such apk: $APK" >&2; exit 1; }
APK=$(cd "$(dirname "$APK")" && pwd)/$(basename "$APK") # absolute: the script changes directory below

# The token only travels as a header of the git commands below; it is never written to a remote or config.
git_auth() { git -c http.extraheader="Authorization: Basic $(printf 'ejjat0909:%s' "$GH_TOKEN" | base64 | tr -d '\n')" "$@"; }
git_commit() { git -c user.name=ejjat0909 -c user.email=ejjat0909@users.noreply.github.com "$@"; }

[ -d "$DIR/.git" ] || git_auth clone -q "$REPO_URL" "$DIR"
cd "$DIR"
git_auth pull -q --ff-only origin main || true

# Refuse to move spotube.apk backwards.
if [ -f version.json ]; then
  current=$(python3 -c 'import json; print(json.load(open("version.json"))["version"])')
  newest=$(printf '%s\n%s\n' "$current" "$VERSION" | sort -V | tail -1)
  if [ "$VERSION" = "$current" ] || [ "$newest" != "$VERSION" ]; then
    echo "version $VERSION is not newer than the published $current" >&2
    exit 1
  fi
fi

cp "$APK" "spotube_${VERSION}.apk"
cp "$APK" spotube.apk
VERSION="$VERSION" NOTES="$NOTES" RAW="$RAW" LEGACY_NOTES="${LEGACY_NOTES:-}" python3 - <<'PY'
import json, os
doc = {"version": os.environ["VERSION"], "url": os.environ["RAW"] + "/spotube.apk"}
notes = [line.strip() for line in os.environ["NOTES"].splitlines() if line.strip()]
if notes:
    # Apps older than 6.2.4 only parse "notes" as one markdown string: LEGACY_NOTES=1 writes that form.
    doc["notes"] = "\n".join("- " + n for n in notes) if os.environ.get("LEGACY_NOTES") else notes
with open("version.json", "w") as f:
    json.dump(doc, f, indent=4)
    f.write("\n")
PY

git add -A
git_commit commit -q -m "version $VERSION"
git_auth -c http.postBuffer=524288000 push -q origin main
echo "published $VERSION: $RAW/version.json"

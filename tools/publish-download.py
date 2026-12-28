#!/usr/bin/env python3
"""Publish a built release APK: a GitHub Release first, then latest.json, which the in-app updater reads.

    GH_TOKEN=<token> tools/publish-download.py [--dry-run] [--prerelease] <apk> <version> ["one change" ["another change" ...]]

--prerelease only marks the GitHub Release; the app is offered the version either way.
The app and the bundled plugin must be committed and pushed first: the release notes link to their exact source.
The plugin is looked for next to this repo, or in PLUGIN_REPO_DIR.
version.json and spotube.apk in the download repo are never touched: they stay at 6.3.3 for older apps.
"""
import base64
import hashlib
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request

REPO = "ejjat0909/spotube-download"
API = f"https://api.github.com/repos/{REPO}"
APP_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PLUGIN_DIR = os.environ.get("PLUGIN_REPO_DIR") or os.path.join(os.path.dirname(APP_DIR), "spotube-plugin-youtube-music")


def call(method, url, data=None, content_type="application/json", missing_ok=False):
    if data is not None and not isinstance(data, bytes):
        data = json.dumps(data).encode()
    headers = {"Accept": "application/vnd.github+json", "User-Agent": "release-script", "Content-Type": content_type}
    if os.environ.get("GH_TOKEN"):
        headers["Authorization"] = "Bearer " + os.environ["GH_TOKEN"]
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data=data, method=method, headers=headers), timeout=600) as r:
            body = r.read()
            return json.loads(body) if body else {}
    except urllib.error.HTTPError as e:
        if e.code == 404 and missing_ok:
            return None
        sys.exit(f"{method} {url}: {e.code} {e.read()[:300]!r}")


def git(directory, *args):
    done = subprocess.run(["git", "-C", directory, *args], capture_output=True, text=True)
    if done.returncode:
        sys.exit(f"git {' '.join(args)} in {directory}: {done.stderr.strip()}")
    return done.stdout.strip()


def pushed_source(directory, repo):
    """The public link to the checked-out commit of [directory], which must be exactly what is on GitHub."""
    if git(directory, "status", "--porcelain"):
        sys.exit(f"{directory} has uncommitted changes: commit and push them first")
    commit = git(directory, "rev-parse", "HEAD")
    heads = git(directory, "ls-remote", "--heads", "origin").splitlines()
    if commit not in [line.split()[0] for line in heads]:
        sys.exit(f"{directory}: commit {commit[:8]} is not the tip of a branch on origin, push it first")
    return f"https://github.com/{repo}/tree/{commit}"


def key(version):
    return tuple(int(part) for part in version.split("."))


def main():
    args = sys.argv[1:]
    dry_run = "--dry-run" in args
    prerelease = "--prerelease" in args
    args = [a for a in args if a not in ("--dry-run", "--prerelease")]
    if len(args) < 2 or not re.fullmatch(r"\d+\.\d+\.\d+", args[1]):
        sys.exit(__doc__)
    apk, version = args[:2]
    notes = [line.strip() for arg in args[2:] for line in arg.splitlines() if line.strip()]
    if not dry_run and not os.environ.get("GH_TOKEN"):
        sys.exit("set GH_TOKEN to a GitHub token with write access")
    with open(apk, "rb") as f:
        blob = f.read()
    sha256 = hashlib.sha256(blob).hexdigest()
    tag, name = f"v{version}", f"Spotube-{version}.apk"

    app_source = pushed_source(APP_DIR, "ejjat0909/spotube")
    plugin_source = pushed_source(PLUGIN_DIR, "ejjat0909/spotube-plugin-youtube-music")
    with open(os.path.join(APP_DIR, "composeApp", "build.gradle.kts")) as f:
        if f'val version = "{version}"' not in f.read():
            sys.exit(f"the source is not version {version}")

    old = call("GET", API + "/contents/latest.json", missing_ok=True)
    if old:
        current = json.loads(base64.b64decode(old["content"]))["version"]
        if key(version) <= key(current):
            sys.exit(f"version {version} is not newer than the published {current}")

    manifest = {
        "version": version,
        "url": f"https://github.com/{REPO}/releases/download/{tag}/{name}",
        "sha256": sha256,
        "notes": notes,
    }
    text = json.dumps(manifest, indent=4) + "\n"
    if dry_run:
        print(f"{text}app source: {app_source}\nplugin source: {plugin_source}\ndry run: nothing published")
        return

    release = next((r for r in call("GET", API + "/releases") if r["tag_name"] == tag), None)
    if release is None:
        changes = "\n".join("- " + n for n in notes)
        release = call("POST", API + "/releases", {
            "tag_name": tag, "target_commitish": "main", "name": f"Spotube {version}", "draft": True,
            "body": f"### What's new\n{changes}\n\n### Install\nDownload `{name}` and open it on your Android phone. "
                    f"It installs over an older version; no need to uninstall.\n\nSHA-256: `{sha256}`\n\n"
                    f"### Source code\n- App: {app_source}\n- Built-in YouTube Music plugin: {plugin_source}\n"})
    elif not release["draft"]:
        # Its APK may have been downloaded already: only finish latest.json, and only for the same file.
        if not any(a["name"] == name and a.get("digest") == "sha256:" + sha256 for a in release["assets"]):
            sys.exit(f"{tag} is already released with another APK")
    if release["draft"]:
        for asset in release["assets"]:
            if asset["name"] == name:
                call("DELETE", asset["url"])
        asset = call("POST", release["upload_url"].split("{")[0] + "?name=" + name, blob,
                     "application/vnd.android.package-archive")
        if asset["size"] != len(blob):
            sys.exit("the uploaded APK is incomplete; the release is still a draft")
        release = call("PATCH", release["url"], {
            "draft": False, "prerelease": prerelease, "make_latest": "false" if prerelease else "true"})

    # Last, so that the app never offers an APK that isn't there yet.
    call("PUT", API + "/contents/latest.json", {
        "message": f"version {version}", "branch": "main",
        "content": base64.b64encode(text.encode()).decode(), **({"sha": old["sha"]} if old else {})})
    print("published", release["html_url"])


if __name__ == "__main__":
    main()

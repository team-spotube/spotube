#!/usr/bin/env python3
"""Short, capped Linux native-app RSS/PSS probe in an isolated Weston session.

Run from the repository root. The optional profile copy is private and is removed
after the probe; never print its contents or the app's logs (they may contain tokens).
No Gradle build is performed. Requires systemd-run and Weston.
"""

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time


def memory_available_kib():
    return int(re.search(r"^MemAvailable:\s+(\d+)", Path("/proc/meminfo").read_text(), re.M).group(1))


def varint(number):
    result = bytearray()
    while number > 127:
        result.append((number & 127) | 128)
        number >>= 7
    result.append(number)
    return bytes(result)


def fields(data):
    """Preserve unknown fields when changing one DataStore preferences string."""
    index = 0
    while index < len(data):
        start = index
        tag = 0
        shift = 0
        while True:
            byte = data[index]
            index += 1
            tag |= (byte & 127) << shift
            shift += 7
            if not byte & 128:
                break
        wire = tag & 7
        if wire == 2:
            length = 0
            shift = 0
            while True:
                byte = data[index]
                index += 1
                length |= (byte & 127) << shift
                shift += 7
                if not byte & 128:
                    break
            value = data[index:index + length]
            index += length
        elif wire in (0, 1, 5):
            value_start = index
            if wire == 0:
                while data[index] & 128:
                    index += 1
                index += 1
            else:
                index += 8 if wire == 1 else 4
            value = data[value_start:index]
        else:
            raise ValueError("unsupported DataStore field")
        yield tag >> 3, wire, value, data[start:index]


def length_field(number, value):
    return varint(number << 3 | 2) + varint(len(value)) + value


def rewrite_preference(raw, preference_key, transform):
    changed = False
    output = bytearray()
    for number, wire, payload, encoded in fields(raw):
        if number != 1 or wire != 2:
            output += encoded
            continue
        entry = list(fields(payload))
        key = next((value.decode() for n, w, value, _ in entry if n == 1 and w == 2), "")
        if key != preference_key:
            output += encoded
            continue
        new_entry = bytearray()
        for n, w, value, original in entry:
            if n != 2 or w != 2:
                new_entry += original
                continue
            new_value = bytearray()
            for vn, vw, text, ve in fields(value):
                if vn != 5 or vw != 2:
                    new_value += ve
                    continue
                state = transform(json.loads(text))
                new_value += length_field(5, json.dumps(state, separators=(",", ":")).encode())
                changed = True
            new_entry += length_field(2, new_value)
        output += length_field(1, new_entry)
    if not changed:
        raise ValueError(f"{preference_key} not found in copied profile")
    return bytes(output)


def without_ability(raw, ability):
    def remove(state):
        if ability not in state["selectedPlugins"]:
            raise ValueError("ability is not selected in the copied profile")
        del state["selectedPlugins"][ability]
        return state

    return rewrite_preference(raw, "plugins_state", remove)


def with_setting(raw, name, value):
    def replace(state):
        if name not in state:
            raise ValueError(f"{name} not present in the copied settings")
        if type(state[name]) is not type(value):
            raise ValueError(f"{name} must keep its JSON value type")
        state[name] = value
        return state

    return rewrite_preference(raw, "user_settings", replace)


def without_current_cover(raw):
    def remove(state):
        entry = state["entries"][state["currentIndex"]]
        if entry.get("type") != "streaming":
            raise ValueError("current queue entry is not a streaming track")
        track = entry["track"]
        track["thumbnails"] = None
        if track.get("album"):
            track["album"]["thumbnails"] = None
        return state

    return rewrite_preference(raw, "audio_player_queue_state", remove)


def with_small_current_cover(raw):
    def limit(state):
        entry = state["entries"][state["currentIndex"]]
        if entry.get("type") != "streaming":
            raise ValueError("current queue entry is not a streaming track")
        track = entry["track"]
        sources = (track.get("album") or {}).get("thumbnails") or track.get("thumbnails") or []
        sized = [t for t in sources if t.get("width", 0) > 0 and t.get("height", 0) > 0]
        if not sized:
            raise ValueError("current track has no sized artwork")
        smallest = min(sized, key=lambda t: t["width"] * t["height"])
        track["thumbnails"] = [smallest]
        if track.get("album"):
            track["album"]["thumbnails"] = [smallest]
        return state

    return rewrite_preference(raw, "audio_player_queue_state", limit)


def app_pids():
    result = set()
    for path in Path("/proc").iterdir():
        if path.name.isdigit():
            try:
                if (path / "comm").read_text().strip() == "spotube":
                    result.add(int(path.name))
            except OSError:
                pass
    return result


def sample(pid, start, previous_cpu):
    rollup = Path(f"/proc/{pid}/smaps_rollup").read_text()
    values = {key: int(value) for key, value in re.findall(
        r"^(Rss|Pss|Private_Dirty|Private_Clean|Anonymous):\s+(\d+) kB", rollup, re.M
    )}
    available = memory_available_kib()
    now = time.monotonic()
    stat = Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()
    cpu_seconds = (int(stat[11]) + int(stat[12])) / os.sysconf("SC_CLK_TCK")
    cpu_percent = 0 if previous_cpu is None else 100 * (cpu_seconds - previous_cpu[1]) / (now - previous_cpu[0])
    print(
        f"t={now - start:.1f}s "
        f"rss={values.get('Rss', 0) // 1024}MiB "
        f"pss={values.get('Pss', 0) // 1024}MiB "
        f"private={(values.get('Private_Dirty', 0) + values.get('Private_Clean', 0)) // 1024}MiB "
        f"anon={values.get('Anonymous', 0) // 1024}MiB "
        f"host_available={available // 1024}MiB cpu={cpu_percent:.1f}%",
        flush=True,
    )
    return available, (now, cpu_seconds)


def mapping_summary(pid):
    groups = {}
    for line in Path(f"/proc/{pid}/smaps").open():
        if re.match(r"^[0-9a-f]+-[0-9a-f]+ ", line):
            parts = line.split(maxsplit=5)
            path = parts[5].strip() if len(parts) > 5 else ""
            perms = parts[1]
            if path.endswith("/spotube"):
                category = "native-image-writable" if "w" in perms else "native-image-code/ro"
            elif path == "[heap]":
                category = "glibc-heap"
            elif path.startswith("[stack"):
                category = "stacks"
            elif "libskiko" in path:
                category = "skiko-library"
            elif "libvlc" in path or "/vlc/" in path:
                category = "vlc-library"
            elif path.startswith("/dev/dri"):
                category = "gpu-device"
            elif path.startswith("/"):
                category = "other-files/libraries"
            else:
                category = "anonymous-mappings"
        elif line.startswith("Pss:"):
            groups[category] = groups.get(category, 0) + int(line.split()[1])
    print("mapping_pss_MiB=" + str({key: value // 1024 for key, value in sorted(groups.items())}), flush=True)


def run(profile, duration, setting, omit_data_file, omit_current_cover, small_current_cover,
        play_at, width, height, screenshot_path, native_arg, malloc_arenas, maps_at):
    if memory_available_kib() < 8 * 1024 * 1024:
        raise RuntimeError("host memory guard: less than 8 GiB available")
    binary = Path("composeApp/build/compose/binaries/main/graalvm-app/org.spotube.spotube/spotube").resolve()
    if not binary.is_file():
        raise RuntimeError("no existing native distributable; refusing to build one")

    with tempfile.TemporaryDirectory(prefix="spotube-memory-", dir="/tmp/opencode") as directory:
        root = Path(directory)
        root.chmod(0o700)
        data_dir = root / "data/Spotube"
        if profile == "fresh":
            data_dir.mkdir(parents=True)
        elif profile == "home":
            data_dir.mkdir(parents=True)
            (data_dir / "spotube_matched_tracks.preferences_pb").touch()
        else:
            shutil.copytree(Path.home() / ".local/share/Spotube", data_dir)
            if omit_data_file:
                # Only this exact filename in the disposable copy; never touch live app data.
                (data_dir / omit_data_file).unlink(missing_ok=True)
            if omit_current_cover:
                queue = data_dir / "spotube_audio_player_queue.preferences_pb"
                queue.write_bytes(without_current_cover(queue.read_bytes()))
            if small_current_cover:
                queue = data_dir / "spotube_audio_player_queue.preferences_pb"
                queue.write_bytes(with_small_current_cover(queue.read_bytes()))
            settings = data_dir / "spotube.preferences_pb"
            if profile.startswith("without-"):
                ability = profile.removeprefix("without-")
                settings.write_bytes(without_ability(settings.read_bytes(), ability))
            if setting:
                name, separator, raw_value = setting.partition("=")
                if not separator:
                    raise ValueError("--setting expects NAME=JSON_VALUE")
                settings.write_bytes(with_setting(settings.read_bytes(), name, json.loads(raw_value)))
        for name in ("cache", "config", "home"):
            (root / name).mkdir()

        ident = os.getpid()
        socket = f"spotube-memory-{ident}"
        weston_unit = f"spotube-memory-weston-{ident}.scope"
        app_unit = f"spotube-memory-app-{ident}.scope"
        weston = app = None
        before = app_pids()
        start = time.monotonic()
        with (root / "weston.log").open("w") as weston_log, (root / "app.log").open("w") as app_log:
            try:
                weston = subprocess.Popen([
                    "systemd-run", "--user", "--scope", "--unit=" + weston_unit,
                    "-p", "MemoryMax=256M", "weston", "--backend=headless", "--renderer=gl",
                    f"--width={width}", f"--height={height}", "--fake-seat", "--no-config", "--socket=" + socket,
                ], stdout=weston_log, stderr=subprocess.STDOUT)
                socket_path = Path(os.environ["XDG_RUNTIME_DIR"]) / socket
                for _ in range(50):
                    if socket_path.exists() or weston.poll() is not None:
                        break
                    time.sleep(0.1)
                if not socket_path.exists():
                    raise RuntimeError("Weston did not start; app not launched")

                env = os.environ.copy()
                env.update(WAYLAND_DISPLAY=socket, XDG_DATA_HOME=str(root / "data"),
                           XDG_CACHE_HOME=str(root / "cache"), XDG_CONFIG_HOME=str(root / "config"),
                           HOME=str(root / "home"), MALLOC_ARENA_MAX=str(malloc_arenas),
                           GDK_BACKEND="wayland", WINIT_UNIX_BACKEND="wayland")
                app_command = [
                    "systemd-run", "--user", "--scope", "--unit=" + app_unit,
                    "-p", "MemoryMax=650M", str(binary),
                ]
                if native_arg:
                    app_command.append(native_arg)
                app = subprocess.Popen(app_command, cwd=binary.parent, env=env,
                                       stdout=app_log, stderr=subprocess.STDOUT)
                last_sample = 0
                previous_cpu = None
                checked_isolation = False
                play_sent = False
                play_bus = None
                play_status_checked = False
                screenshot_taken = False
                maps_taken = False
                while time.monotonic() - start < duration:
                    if screenshot_path and not screenshot_taken and time.monotonic() - start >= 8:
                        screenshot_taken = True
                        shot = subprocess.run(["weston-screenshooter"], cwd=root, env=env,
                                              capture_output=True, timeout=8)
                        images = list(root.glob("wayland-screenshot-*.png"))
                        if shot.returncode == 0 and images:
                            shutil.copyfile(images[0], screenshot_path)
                            screenshot_path.chmod(0o600)
                            print("screenshot_saved=yes", flush=True)
                        else:
                            print("screenshot_saved=no", flush=True)
                    if play_at is not None and not play_sent and time.monotonic() - start >= play_at:
                        play_sent = True
                        listing = subprocess.run(["busctl", "--user", "--no-pager", "list", "--no-legend"],
                                                 capture_output=True, text=True, timeout=5)
                        names = [line.split()[0] for line in listing.stdout.splitlines()
                                 if line.split() and line.split()[0].startswith("org.mpris.MediaPlayer2.")
                                 and "spotube" in line.split()[0].lower()]
                        if len(names) == 1:
                            play_bus = names[0]
                            result = subprocess.run(["busctl", "--user", "call", names[0],
                                                     "/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player", "Play"],
                                                    capture_output=True, timeout=5)
                            print(f"mpris_play_exit={result.returncode} t={time.monotonic()-start:.1f}s", flush=True)
                        else:
                            print("mpris_play_unavailable", flush=True)
                    if play_bus and not play_status_checked and time.monotonic() - start >= play_at + 4:
                        play_status_checked = True
                        status = subprocess.run(["busctl", "--user", "get-property", play_bus,
                                                 "/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player",
                                                 "PlaybackStatus"], capture_output=True, text=True, timeout=5)
                        state = next((name for name in ("Playing", "Paused", "Stopped")
                                      if name in status.stdout), "unavailable")
                        print(f"mpris_status={state} t={time.monotonic()-start:.1f}s", flush=True)
                    active = app_pids() - before
                    if active and not checked_isolation:
                        child_env = Path(f"/proc/{next(iter(active))}/environ").read_bytes().split(b"\0")
                        if b"WAYLAND_DISPLAY=" + socket.encode() not in child_env or \
                                b"XDG_DATA_HOME=" + str(root / "data").encode() not in child_env or \
                                b"GDK_BACKEND=wayland" not in child_env:
                            raise RuntimeError("app did not inherit isolated Wayland/data environment")
                        checked_isolation = True
                        print("app_environment_isolated=yes", flush=True)
                    if active and maps_at is not None and not maps_taken and time.monotonic() - start >= maps_at:
                        maps_taken = True
                        mapping_summary(next(iter(active)))
                    if active and time.monotonic() - last_sample >= 4:
                        available, previous_cpu = sample(next(iter(active)), start, previous_cpu)
                        last_sample = time.monotonic()
                        if available < 5 * 1024 * 1024:
                            print("host pressure guard stopped probe", flush=True)
                            break
                    if app.poll() is not None:
                        break
                    time.sleep(0.2)
            finally:
                for unit in (app_unit, weston_unit):
                    subprocess.run(["systemctl", "--user", "stop", unit],
                                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5)
                for process in (app, weston):
                    if process and process.poll() is None:
                        try:
                            process.wait(timeout=3)
                        except subprocess.TimeoutExpired:
                            process.terminate()
        # Report route and error count only: copied profiles may put credentials in the logs.
        lines = (root / "app.log").read_text(errors="replace").splitlines()
        routes = [line.split("Current entries:", 1)[-1].split(":class", 1)[0].strip()
                  for line in lines if "(NavigationState) Current entries:" in line]
        print(f"route={routes[-1] if routes else 'not rendered'} "
              f"error_lines={sum('Exception' in line or 'Error' in line for line in lines)}", flush=True)
    print("temporary_profile_removed=yes", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", choices=("fresh", "home", "copy", "without-metadata", "without-scrobble"),
                        default="home")
    parser.add_argument("--seconds", type=int, default=25)
    parser.add_argument("--long", action="store_true", help="Allow a guarded probe up to 180 seconds (default cap: 30)")
    parser.add_argument("--setting", help="Override one JSON field in the copied user_settings preference")
    parser.add_argument("--omit-data-file", choices=("spotube_audio_player_queue.preferences_pb",
                                                     "spotube_local_media.preferences_pb",
                                                     "spotube_github_cache.preferences_pb"),
                        help="Omit one preference file from the disposable profile copy")
    parser.add_argument("--play-at", type=int, help="Send MPRIS Play after this many seconds (copied profile only)")
    parser.add_argument("--omit-current-cover", action="store_true", help="Remove only the current track's cover from a profile copy")
    parser.add_argument("--small-current-cover", action="store_true", help="Keep only the smallest current-track cover in a profile copy")
    parser.add_argument("--width", type=int, default=1280)
    parser.add_argument("--height", type=int, default=800)
    parser.add_argument("--screenshot-path", type=Path, help="Save an offscreen screenshot outside the temporary profile")
    parser.add_argument("--native-arg", help="One safe GraalVM GC runtime option for a controlled comparison")
    parser.add_argument("--malloc-arenas", type=int, choices=(1, 2), default=2)
    parser.add_argument("--maps-at", type=int, help="Print aggregate PSS mapping categories once at this second")
    args = parser.parse_args()
    if args.play_at is not None and args.profile != "copy":
        parser.error("--play-at requires --profile copy")
    if args.omit_current_cover and args.small_current_cover:
        parser.error("choose either --omit-current-cover or --small-current-cover")
    if not (800 <= args.width <= 4096 and 500 <= args.height <= 2160):
        parser.error("resolution outside safe bounds")
    if args.screenshot_path and (args.screenshot_path.parent != Path("/tmp/opencode") or args.screenshot_path.exists()):
        parser.error("screenshot path must be a new file directly under /tmp/opencode")
    if args.native_arg and not re.fullmatch(r"(?:-XX:MaxHeapFree=(?:4|8|16|32|64)m|-Xmn(?:16|32|64)m)", args.native_arg):
        parser.error("only bounded MaxHeapFree and -Xmn16m|32m|64m are allowed")
    run(args.profile, min(max(args.seconds, 1), 180 if args.long else 30), args.setting, args.omit_data_file,
        args.omit_current_cover, args.small_current_cover,
        args.play_at, args.width, args.height, args.screenshot_path, args.native_arg, args.malloc_arenas,
        args.maps_at)

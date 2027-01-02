#!/usr/bin/env python3
"""Fails when a Linux distributable needs a newer glibc than we promise to support, or has a broken library.

Checks every ELF file in the given directory, and the libraries native-image embeds in the `spotube`
binary as resources (the Rust library, JNA, ...), which ldd and objdump don't see. Broken means segments the
loader refuses as "not page-aligned", which old binutils' strip can produce.

Usage: packaging/check-glibc.py <app-dir> <max-version, e.g. 2.35>
"""
import re
import struct
import sys
from pathlib import Path

MAGIC = b"\x7fELF\x02\x01"  # 64-bit little-endian: x86_64 and aarch64
SHT_GNU_VERNEED = 0x6FFFFFFE
PT_LOAD = 1


def misaligned(data, base):
    """True if the loader would refuse the ELF at `base` because a segment isn't page-aligned."""
    phoff = struct.unpack_from("<Q", data, base + 32)[0]
    entry_size, count = struct.unpack_from("<HH", data, base + 54)
    for i in range(count):
        kind, _, offset, address, _, _, _, align = struct.unpack_from("<IIQQQQQQ", data, base + phoff + i * entry_size)
        if kind == PT_LOAD and align > 1 and (offset - address) % align:
            return True
    return False


def needed_glibc(data, base):
    """(highest GLIBC_x.y the ELF at `base` requires, its size), or None if it isn't a whole ELF file."""
    try:
        shoff = struct.unpack_from("<Q", data, base + 40)[0]
        entry_size, count = struct.unpack_from("<HH", data, base + 58)
        size = shoff + entry_size * count
        if entry_size != 64 or count == 0 or base + size > len(data):
            return None
        sections = [struct.unpack_from("<IIQQQQIIQQ", data, base + shoff + i * 64) for i in range(count)]
        highest = (0, 0)
        for section in sections:
            if section[1] != SHT_GNU_VERNEED:
                continue
            strings = base + sections[section[6]][4]
            need = base + section[4]
            while True:
                _, aux_count, _, aux_offset, next_need = struct.unpack_from("<HHIII", data, need)
                aux = need + aux_offset
                for _ in range(aux_count):
                    _, _, _, name, next_aux = struct.unpack_from("<IHHII", data, aux)
                    end = data.index(b"\0", strings + name)
                    match = re.fullmatch(rb"GLIBC_(\d+)\.(\d+)(?:\.\d+)?", data[strings + name : end])
                    if match:
                        highest = max(highest, (int(match[1]), int(match[2])))
                    aux += next_aux
                if next_need == 0:
                    break
                need += next_need
        return highest, size
    except (struct.error, IndexError, ValueError):
        return None


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    root = Path(sys.argv[1])
    limit = tuple(int(part) for part in sys.argv[2].split("."))
    checked = embedded = 0
    failed = False
    for path in sorted(root.rglob("*")):
        if path.is_symlink() or not path.is_file():
            continue
        data = path.read_bytes()
        if not data.startswith(MAGIC):
            continue
        offset = 0
        while offset != -1:
            result = needed_glibc(data, offset)
            if result:
                version, size = result
                checked += 1
                embedded += offset > 0
                where = str(path.relative_to(root)) + (f" (embedded at {offset:#x}, {size} bytes)" if offset else "")
                if misaligned(data, offset):
                    failed = True
                    print(f"::error::{where} has misaligned segments and won't load")
                elif version > limit:
                    failed = True
                    print(f"::error::{where} needs glibc {version[0]}.{version[1]}, the limit is {sys.argv[2]}")
                else:
                    print(f"ok {version[0]}.{version[1]:<3} {where}")
            offset = data.find(MAGIC, offset + 1)
    if embedded == 0:
        sys.exit(f"No embedded libraries found under {root}: wrong directory, or the check needs updating")
    print(f"{checked} ELF files checked ({embedded} embedded)")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()

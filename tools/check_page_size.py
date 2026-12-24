#!/usr/bin/env python3
"""Fails when a 64-bit native library cannot load on a phone with 16 KB memory pages.

Google Play asks this of every app that targets Android 15 or later
(https://developer.android.com/guide/practices/page-sizes). Every LOAD segment of an arm64-v8a or
x86_64 library must be aligned to at least 16 KB, and the GNU_RELRO segment must not share its last
16 KB page with writable data, which the linker would make read-only. An APK must also store such a library uncompressed
at a 16 KB offset, or compressed. An app bundle holds no offsets, so its config must tell bundletool to
align the APKs that Play builds from it. Usage, python3 tools/check_page_size.py <app.apk | app.aab>...
"""

import struct
import sys
import zipfile

PAGE = 16 * 1024
ABIS_64 = {"arm64-v8a", "x86_64"}
PT_LOAD = 1
PT_GNU_RELRO = 0x6474E552
# BundleConfig.optimizations.uncompress_native_libraries.alignment, and its PAGE_ALIGNMENT_16K, from
# https://github.com/google/bundletool/blob/master/src/main/proto/config.proto
ALIGNMENT_PATH = (2, 2, 2)
PAGE_ALIGNMENT_16K = 2


def elf_problems(elf):
    if elf[:4] != b"\x7fELF" or elf[4] != 2 or elf[5] != 1:
        return ["is not a 64-bit little endian ELF file"]
    table = struct.unpack_from("<Q", elf, 32)[0]
    entry_size, count = struct.unpack_from("<HH", elf, 54)
    loads, relro_ends = [], []
    for index in range(count):
        # p_type, p_flags, p_offset, p_vaddr, p_paddr, p_filesz, p_memsz, p_align
        kind, _, _, start, _, _, size, align = struct.unpack_from("<IIQQQQQQ", elf, table + index * entry_size)
        if kind == PT_LOAD:
            loads.append((start, start + size, align))
        elif kind == PT_GNU_RELRO:
            relro_ends.append(start + size)
    if not loads:
        return ["has no LOAD segment"]
    problems = []
    smallest = min(align for _, _, align in loads)
    if smallest < PAGE:
        problems.append(f"has a LOAD segment aligned to {smallest} bytes, needs {PAGE}")
    for end in relro_ends:
        if end % PAGE and any(start < end < stop for start, stop, _ in loads):
            problems.append(f"has writable data in the {PAGE} byte page where GNU_RELRO ends")
    return problems


def data_offset(archive, info):
    archive.fp.seek(info.header_offset + 26)
    name_length, extra_length = struct.unpack("<HH", archive.fp.read(4))
    return info.header_offset + 30 + name_length + extra_length


def proto_field(message, path):
    """The last value at `path` of field numbers in a protobuf message, or None."""

    def varint(at):
        value = shift = 0
        while True:
            byte = message[at]
            value |= (byte & 0x7F) << shift
            at, shift = at + 1, shift + 7
            if byte < 0x80:
                return value, at

    at, found = 0, None
    while at < len(message):
        key, at = varint(at)
        wire = key & 7
        if wire == 0:
            value, at = varint(at)
        elif wire == 2:
            size, at = varint(at)
            value, at = message[at : at + size], at + size
        else:
            size = {1: 8, 5: 4}[wire]
            value, at = message[at : at + size], at + size
        if key >> 3 == path[0]:
            if len(path) == 1:
                found = value
            else:
                found = proto_field(value, path[1:]) if wire == 2 else None
    return found


def check(path):
    problems = []
    count = 0
    with zipfile.ZipFile(path) as archive:
        bundle = "BundleConfig.pb" in archive.namelist()
        for info in archive.infolist():
            parts = info.filename.split("/")
            # lib/<abi>/x.so in an APK, <module>/lib/<abi>/x.so in a bundle.
            if len(parts) < 3 or parts[-3] != "lib" or parts[-2] not in ABIS_64 or not parts[-1].endswith(".so"):
                continue
            count += 1
            problems += [f"{info.filename} {problem}" for problem in elf_problems(archive.read(info))]
            if not bundle and info.compress_type == zipfile.ZIP_STORED and data_offset(archive, info) % PAGE:
                problems.append(f"{info.filename} is stored at an offset that is not a multiple of {PAGE}")
        if bundle and proto_field(archive.read("BundleConfig.pb"), ALIGNMENT_PATH) != PAGE_ALIGNMENT_16K:
            problems.append("BundleConfig.pb does not ask for native libraries aligned to 16 KB")
    if not count:
        problems.append("has no 64-bit native library, so this check sees nothing")
    print(f"{path} checked {count} 64-bit native libraries for {PAGE} byte pages, {len(problems)} problems")
    return problems


def main(paths):
    if not paths:
        print(__doc__.strip(), file=sys.stderr)
        return 2
    failed = False
    for path in paths:
        for problem in check(path):
            print(f"::error::{path} {problem}")
            failed = True
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

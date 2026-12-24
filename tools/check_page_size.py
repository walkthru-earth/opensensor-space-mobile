#!/usr/bin/env python3
"""Fails when a 64-bit native library cannot load on a phone with 16 KB memory pages.

Google Play asks this of every app that targets Android 15 or later
(https://developer.android.com/guide/practices/page-sizes). Every LOAD segment of an arm64-v8a or
x86_64 library must be aligned to at least 16 KB, and the GNU_RELRO segment must not share its last
16 KB page with writable data, which the linker would make read-only. An APK must also store such a library uncompressed
at a 16 KB offset, or compressed. An app bundle holds no offsets, so its config must tell bundletool to
align the APKs that Play builds from it.

Usage: check_page_size.py <app.apk | app.aab>...
       check_page_size.py --self-test
"""

import pathlib
import struct
import sys
import tempfile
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
        configured = "BundleConfig.pb" in archive.namelist()
        bundle = configured or str(path).endswith(".aab")
        for info in archive.infolist():
            parts = info.filename.split("/")
            # lib/<abi>/x.so in an APK, <module>/lib/<abi>/x.so in a bundle.
            if len(parts) < 3 or parts[-3] != "lib" or parts[-2] not in ABIS_64 or not parts[-1].endswith(".so"):
                continue
            count += 1
            problems += [f"{info.filename} {problem}" for problem in elf_problems(archive.read(info))]
            if not bundle and info.compress_type == zipfile.ZIP_STORED and data_offset(archive, info) % PAGE:
                problems.append(f"{info.filename} is stored at an offset that is not a multiple of {PAGE}")
        if bundle and not configured:
            problems.append("has no BundleConfig.pb, so it is not a whole app bundle")
        elif bundle and proto_field(archive.read("BundleConfig.pb"), ALIGNMENT_PATH) != PAGE_ALIGNMENT_16K:
            problems.append("BundleConfig.pb does not ask for native libraries aligned to 16 KB")
    if not count:
        problems.append("has no 64-bit native library, so this check sees nothing")
    return count, problems


def self_test():
    def elf(*segments):
        header = bytearray(64)
        header[:6] = b"\x7fELF\x02\x01"
        struct.pack_into("<Q", header, 32, 64)
        struct.pack_into("<HH", header, 54, 56, len(segments))
        body = [struct.pack("<IIQQQQQQ", kind, 6, 0, start, start, size, size, align) for kind, start, size, align in segments]
        return bytes(header) + b"".join(body)

    code, small_code = (PT_LOAD, 0, 0xCFAF0, PAGE), (PT_LOAD, 0, 0x680, PAGE)
    good = elf(code)
    config_16k, config_4k = (bytes([0x12, 6, 0x12, 4, 8, 1, 16, value]) for value in (PAGE_ALIGNMENT_16K, 1))
    lib, module = "lib/arm64-v8a/a.so", "base/lib/arm64-v8a/a.so"
    stored, deflated = zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED
    # The name, the file, its compression, its entries, and what the one problem says, or None. The RELRO
    # cases are the four examples of the Android page.
    cases = [
        ("compressed library", "a.apk", deflated, {lib: good}, None),
        ("library at an unaligned offset", "a.apk", stored, {lib: good}, "offset"),
        # The local header is 30 bytes and the name of each entry, so this filler ends on a page.
        ("library at an aligned offset", "a.apk", stored, {"x": bytes(PAGE - 61 - len(lib)), lib: good}, None),
        ("4 KB segment", "a.apk", deflated, {lib: elf((PT_LOAD, 0, 0x680, 4096))}, "aligned to 4096"),
        ("4 KB segment after a 16 KB one", "a.apk", deflated, {lib: elf(small_code, (PT_LOAD, 0x4680, 0x1D8, 4096))}, "aligned to 4096"),
        ("no LOAD segment", "a.apk", deflated, {lib: elf((PT_GNU_RELRO, 0, PAGE, 1))}, "no LOAD segment"),
        ("x86_64 is checked too", "a.apk", deflated, {"lib/x86_64/a.so": elf((PT_LOAD, 0, 0x680, 4096))}, "aligned to 4096"),
        ("32-bit is left out", "a.apk", deflated, {lib: good, "lib/armeabi-v7a/a.so": b"32"}, None),
        ("RELRO shares its page", "a.apk", deflated, {lib: elf(code, (PT_LOAD, 0xDFAF0, 0x4510, PAGE), (PT_GNU_RELRO, 0xDFAF0, 0x1510, 1))}, "GNU_RELRO"),
        ("RELRO ends on a page", "a.apk", deflated, {lib: elf(code, (PT_LOAD, 0xDFAF0, 0x3510, PAGE), (PT_GNU_RELRO, 0xDFAF0, 0x510, 1))}, None),
        ("no RELRO", "a.apk", deflated, {lib: elf(small_code, (PT_LOAD, 0x4680, 0x1D8, PAGE))}, None),
        ("RELRO fills its segment", "a.apk", deflated, {lib: elf(small_code, (PT_LOAD, 0x4680, 0x980, PAGE), (PT_GNU_RELRO, 0x4680, 0x980, 1))}, None),
        ("not an ELF file", "a.apk", deflated, {lib: b"text"}, "not a 64-bit"),
        ("no library", "a.apk", deflated, {"x": b""}, "sees nothing"),
        ("bundle for 16 KB", "a.aab", stored, {module: good, "BundleConfig.pb": config_16k}, None),
        ("bundle for 4 KB", "a.aab", stored, {module: good, "BundleConfig.pb": config_4k}, "does not ask"),
        ("bundle without a config", "a.aab", deflated, {module: good}, "no BundleConfig.pb"),
    ]
    failed = []
    with tempfile.TemporaryDirectory() as folder:
        for name, file, compression, entries, want in cases:
            path = pathlib.Path(folder) / file
            with zipfile.ZipFile(path, "w", compression) as archive:
                for entry, content in entries.items():
                    archive.writestr(entry, content)
            problems = check(path)[1]
            if problems if want is None else len(problems) != 1 or want not in problems[0]:
                failed.append(f"{name}, {problems}")
    for name in failed:
        print(f"self test case failed: {name}", file=sys.stderr)
    print(f"{len(cases)} self test cases, {len(failed)} failed")
    return 1 if failed else 0


def main(paths):
    if paths == ["--self-test"]:
        return self_test()
    if not paths:
        print(__doc__.strip(), file=sys.stderr)
        return 2
    failed = False
    for path in paths:
        count, problems = check(path)
        print(f"{path} checked {count} 64-bit native libraries for {PAGE} byte pages, {len(problems)} problems")
        for problem in problems:
            print(f"::error::{path} {problem}")
            failed = True
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

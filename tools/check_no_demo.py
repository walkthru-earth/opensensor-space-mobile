#!/usr/bin/env python3
"""Fails when a release build carries the debug demo sensor (#310).

The demo sensor lives in `:core:demo` and only debug builds link it. For an Android APK or
app bundle this reads every `classes*.dex`, and the R8 mapping when given. For an iOS `.app` bundle it reads every file in
the bundle, the app binary and the Kotlin framework included. It fails on any demo marker. With
`--expect-present` it instead fails when the markers are missing, which proves on a debug build
that the scan still finds the demo.

Usage, python3 tools/check_no_demo.py <app.apk | app.aab | App.app> [--mapping mapping.txt] [--expect-present]
"""

import argparse
import os
import re
import sys
import zipfile

# Class descriptors in dex, class names in the R8 mapping and in Kotlin Native type info, and the
# demo addresses as literals (the Android MAC and the iOS peripheral id).
MARKERS = (
    b"space/opensensor/demo/",
    b"space.opensensor.demo.",
    b"DemoSensor",
    b"FakeTransport",
    b"FA:KE:",
    b"FA4E0000-0000-0000-0000-",
)
DEX = re.compile(r"^(\w+/dex/)?classes\d*\.dex$")


def found_in(blob):
    return {marker.decode() for marker in MARKERS if marker in blob}


def scan_apk(apk_path, hits):
    with zipfile.ZipFile(apk_path) as apk:
        dexes = [name for name in apk.namelist() if DEX.match(name)]
        if not dexes:
            raise SystemExit(f"::error::{apk_path} has no classes.dex")
        for name in dexes:
            markers = found_in(apk.read(name))
            if markers:
                hits[f"{apk_path}!{name}"] = markers
        print(f"{apk_path} scanned {' '.join(sorted(dexes))}")


def scan_bundle(app_path, hits):
    count = 0
    for root, _dirs, files in os.walk(app_path):
        for name in files:
            path = os.path.join(root, name)
            if os.path.islink(path):
                continue
            with open(path, "rb") as file:
                markers = found_in(file.read())
            count += 1
            if markers:
                hits[path] = markers
    if not count:
        raise SystemExit(f"::error::{app_path} has no files")
    print(f"{app_path} scanned {count} files")


def scan(build_path, mapping_path):
    hits = {}
    if not os.path.exists(build_path):
        raise SystemExit(f"::error::{build_path} does not exist")
    if os.path.isdir(build_path):
        scan_bundle(build_path, hits)
    else:
        scan_apk(build_path, hits)
    if mapping_path:
        with open(mapping_path, "rb") as mapping:
            markers = found_in(mapping.read())
        if markers:
            hits[mapping_path] = markers
        print(f"{mapping_path} scanned")
    return hits


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.strip().splitlines()[0])
    parser.add_argument("build", help="an Android APK or app bundle, or an iOS .app bundle")
    parser.add_argument("--mapping", help="the R8 mapping.txt of the same Android build")
    parser.add_argument("--expect-present", action="store_true", help="fail when the demo is missing, for a debug build")
    args = parser.parse_args(argv)
    hits = scan(args.build, args.mapping)
    if args.expect_present:
        if not hits:
            print(f"::error::{args.build} has no demo marker, so this check no longer sees the demo sensor")
            return 1
        print(f"{args.build} carries the demo sensor, as a debug build should")
        return 0
    for where, markers in sorted(hits.items()):
        print(f"::error::{where} carries the demo sensor ({', '.join(sorted(markers))})")
    return 1 if hits else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

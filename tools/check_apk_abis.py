#!/usr/bin/env python3
"""Fails when an APK or app bundle ships native code for other ABIs than the app supports (#61).

The app supports arm64-v8a and armeabi-v7a. Every supported ABI must carry the MapLibre and H3
libraries, so a phone never loads a partial set. Usage, python3 tools/check_apk_abis.py <app.apk | app.aab>...
"""

import re
import sys
import zipfile

SUPPORTED = {"arm64-v8a", "armeabi-v7a"}
REQUIRED = {
    "maplibre": re.compile(r"^libmaplibre-native-c\.so$"),
    "location puck": re.compile(r"^libmln_location_puck\.so$"),
    "h3": re.compile(r"^libh3-java\.so$"),
}


def check(path):
    libs = {}
    with zipfile.ZipFile(path) as apk:
        for name in apk.namelist():
            parts = name.split("/")
            # lib/<abi>/x.so in an APK, <module>/lib/<abi>/x.so in a bundle.
            if len(parts) in (3, 4) and parts[-3] == "lib" and parts[-1].endswith(".so"):
                libs.setdefault(parts[-2], set()).add(parts[-1])
    problems = []
    found = set(libs)
    if found != SUPPORTED:
        problems.append(f"ABIs {sorted(found)}, expected {sorted(SUPPORTED)}")
    for abi in sorted(found & SUPPORTED):
        for lib, pattern in REQUIRED.items():
            if not any(pattern.match(so) for so in libs[abi]):
                problems.append(f"{abi} has no {lib} library")
    for abi in sorted(found):
        print(f"{path} lib/{abi}/ {' '.join(sorted(libs[abi]))}")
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

#!/usr/bin/env python3
"""Fails when a built app carries readings for the Discover map.

Discover shows live public readings only, so no build may bundle a cells file, real or made up. This
reads every entry of an Android APK or app bundle, or every file of an iOS `.app` bundle, and fails on a Parquet
file with an `h3_index` column. The country outlines of `:ui:map` are Parquet without that column.

Usage, python3 tools/check_no_cells_feed.py <app.apk | app.aab | App.app>
"""

import os
import sys
import zipfile

MAGIC = b"PAR1"
COLUMN = b"h3_index"


def files_of(build_path):
    if os.path.isdir(build_path):
        for root, _dirs, names in os.walk(build_path):
            for name in names:
                path = os.path.join(root, name)
                if not os.path.islink(path):
                    with open(path, "rb") as file:
                        yield path, file.read()
    else:
        with zipfile.ZipFile(build_path) as apk:
            for name in apk.namelist():
                yield f"{build_path}!{name}", apk.read(name)


def main(argv):
    if len(argv) != 1:
        raise SystemExit(__doc__)
    if not os.path.exists(argv[0]):
        raise SystemExit(f"::error::{argv[0]} does not exist")
    count = parquet = 0
    hits = []
    for name, blob in files_of(argv[0]):
        count += 1
        if blob[:4] == MAGIC and blob[-4:] == MAGIC:
            parquet += 1
            if COLUMN in blob:
                hits.append(name)
    # The country outlines always ship. Without them this scan no longer sees the bundled files.
    if not parquet:
        print(f"::error::{argv[0]} has no Parquet file at all, so this check no longer sees the bundled files")
        return 1
    for name in hits:
        print(f"::error::{name} is a cells file of the public feed")
    print(f"{argv[0]} scanned {count} files, {parquet} Parquet, {len(hits)} cells files")
    return 1 if hits else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

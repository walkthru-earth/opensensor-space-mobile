#!/usr/bin/env python3
"""Fails when the production bundle of the web app is not fit to publish.

Runs check_no_demo.py and check_no_cells_feed.py on the folder. The class names of the app must be readable in a
wasm file, or the demo scan would pass on nothing. The page may name no file that is missing, carry no source map
and leave no build placeholder.

Usage, python3 tools/check_web_bundle.py <folder> [--report file]
"""

import argparse
import gzip
import os
import re
import sys

import check_no_cells_feed
import check_no_demo

CANARY = b"space.opensensor.web."
PAGE = "index.html"
LINKED = re.compile(r'(?:src|href)="([^"#?:]+)')


def problems_of(folder):
    names = [os.path.relpath(os.path.join(root, name), folder) for root, _dirs, files in os.walk(folder) for name in files]
    if PAGE not in names:
        yield f"{folder} has no {PAGE}"
        return
    with open(os.path.join(folder, PAGE), encoding="utf-8") as file:
        page = file.read()
    if "@VERSION@" in page:
        yield f"{PAGE} has no version"
    for name in [*LINKED.findall(page), "opensensor.js", "start.js"]:
        if name not in names:
            yield f"{PAGE} needs {name}, which is missing"
    for name in names:
        if name.endswith(".map"):
            yield f"{name} is a source map"
    if not any(name.endswith(".wasm") and CANARY in read(folder, name) for name in names):
        yield f"no wasm file names {CANARY.decode()}, so the demo scan sees nothing"


def read(folder, name):
    with open(os.path.join(folder, name), "rb") as file:
        return file.read()


def sizes_of(folder):
    """Bytes, raw and gzip, of the files the first page loads, largest first."""
    top = [name for name in os.listdir(folder) if os.path.isfile(os.path.join(folder, name))]
    rows = [(len(read(folder, name)), len(gzip.compress(read(folder, name), 9)), name) for name in top]
    return "\n".join(f"{raw:>10} {packed:>10} {name}" for raw, packed, name in sorted(rows, reverse=True))


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.strip().splitlines()[0])
    parser.add_argument("folder")
    parser.add_argument("--report")
    args = parser.parse_args(argv)
    problems = list(problems_of(args.folder)) if os.path.isdir(args.folder) else [f"{args.folder} is no folder"]
    for problem in problems:
        print(f"::error::{problem}")
    if problems:
        return 1
    if check_no_demo.main([args.folder]) or check_no_cells_feed.main([args.folder]):
        return 1
    sizes = sizes_of(args.folder)
    print(sizes)
    if args.report:
        with open(args.report, "w", encoding="utf-8") as file:
            file.write(f"raw and gzip bytes\n{sizes}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

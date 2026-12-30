#!/usr/bin/env python3
"""Fails when the site of the web app, as web_site.py lays it out, is not fit to publish.

Runs check_no_demo.py and check_no_cells_feed.py on it. A class of the app must be readable in a wasm file, or the
demo scan would pass on nothing. The site holds index.html, 404.html and one folder for each build, and index.html
opens one of them. That build holds only the kinds of file listed in ALLOWED, so no reading can ship in any format, and no
source map. Every build holds exactly the files it was made of. The build before is only compared with its checksums and
scanned by the two scripts, since it was made under the rules of its day and a new rule must not stop every publish.

No build holds a path of the computer that made it, except that a wasm file of one without a version keeps the path of a source
file in the names of the private functions it imports (WebConventions.kt). With --publish the build also needs a version of its own, and
those names count too.

Usage, python3 tools/check_web_bundle.py <site> [--publish] [--report file]
"""

import argparse
import base64
import gzip
import hashlib
import os
import re
import sys
from html.parser import HTMLParser

import check_no_cells_feed
import check_no_demo
from web_site import ADDRESS, BUILDS, LIST, MISSING, PAGE, build_of, digest_of, files_under, list_of, read_text

# A class of :web. Compiled code holds its name apart from its package, as it would hold DemoSensor, and no resource
# path contains it.
CANARY = b"WebDiscoverPrefs"
# The app, Skia, the map, its text shaper and SQLite. Webpack drops one without an error when it cannot resolve its address.
WASM_FILES = 5
NEEDED = ("start.js", "start.css", "icon.png", "opensensor.js", "map-worker.js", "opfs-worker.js")
SETTINGS = r"composeResources/space\.opensensor\.settings\.resources/files/"
ALLOWED = re.compile(
    "|".join(
        (
            r"files\.sha256|start\.(js|css)|(opfs|map)-worker\.js|icon\.png|opensensor\.js(\.LICENSE\.txt)?|\d+\.js(\.LICENSE\.txt)?|[0-9a-f]{20}\.(wasm|js(\.LICENSE\.txt)?)",
            r"composeResources/[\w.]+/values[\w+-]*/strings\.\w+\.cvr",
            r"composeResources/[\w.]+/font/\w+\.ttf",
            r"composeResources/[\w.]+/drawable[\w-]*/\w+\.(xml|webp|png)",
            r"composeResources/space\.opensensor\.web\.resources/files/aboutlibraries\.json",
            r"composeResources/space\.opensensor\.map\.resources/files/basemap/(light|dark)\.json",
            r"composeResources/space\.opensensor\.map\.resources/files/places/(cities15000\.tsv\.gzip|countries\.parquet)",
            r"composeResources/space\.opensensor\.designsystem\.resources/files/licenses/[\w-]+\.txt",
            SETTINGS + r"privacy/privacy-policy(-web)?\.md",
            SETTINGS + r"notices/([\w.-]+/)*([\w.-]+\.(txt|md|html)|[\w-]*(LICENSE|NOTICE|COPYING|COPYRIGHT|PATENTS)|libjpeg-turbo-README\.ijg)",
        )
    )
)
AT_ROOT = {PAGE, MISSING, ".nojekyll", "CNAME"}
# Homes in third party files, the build machines of Skia and MapLibre and the home Emscripten makes up.
LOCAL = re.compile(rb"(?:/Users|/home)/(?!runner/|web_user\b)[\w.-]+/[\w./-]*|[A-Z]:\\+Users\\+[\w.-]+")
OWN = [os.path.dirname(os.path.dirname(os.path.abspath(__file__))).encode(), os.path.expanduser("~/.gradle").encode()]
# How the compiler names a private function, by its module and file. The finished file has such names only in its import section.
PRIVATE_NAME = re.compile(rb"<[\w.:-]+>/[\w./-]*")
# The number of that section in a wasm file.
IMPORTS = 2
SCREEN_WORDS = re.compile(r"composeResources/([\w.]+)/values(?:-ar)?/(strings\.\w+\.cvr)")


class Scripts(HTMLParser):
    """The scripts of a page as a browser reads them, in any case and with any attribute."""

    def __init__(self, page):
        super().__init__(convert_charrefs=False)
        self.inline, self.linked, self.inside = [], [], False
        self.feed(page)
        self.close()

    def handle_starttag(self, tag, attrs):
        if tag == "script":
            address = dict(attrs).get("src")
            self.inside = address is None
            if self.inside:
                self.inline.append("")
            else:
                self.linked.append(address or "")

    def handle_endtag(self, tag):
        if tag == "script":
            self.inside = False

    def handle_data(self, data):
        if self.inside:
            self.inline[-1] += data


def problems_of(site, publish):
    for name in files_under(site):
        if name not in AT_ROOT and not name.startswith(f"{BUILDS}/"):
            yield f"{name} is outside {BUILDS}/, so a browser could mix it with another build"
    for name in (PAGE, MISSING):
        if not os.path.isfile(os.path.join(site, name)):
            yield f"{site} has no {name}"
            return
    build = build_of(site)
    page = read_text(site, PAGE)
    for address in ADDRESS.findall(page):
        if address != "./" and not (address.startswith(f"{BUILDS}/{build}/") and os.path.isfile(os.path.join(site, address))):
            yield f"{PAGE} needs {address}, which is not a file of its build"
    missing = read_text(site, MISSING)
    scripts = Scripts(missing)
    if scripts.linked:
        yield f"{MISSING} loads a script, which its own rule refuses"
    if Scripts(page).inline:
        yield f"{PAGE} has a script in the page, which its own rule refuses"
    for script in scripts.inline:
        proof = base64.b64encode(hashlib.sha256(script.encode()).digest()).decode()
        if f"'sha256-{proof}'" not in missing:
            yield f"{MISSING} has a script its own rule refuses, the hash is sha256-{proof}"
    yield from (f"{BUILDS}/{build} {problem}" for problem in problems_of_build(os.path.join(site, BUILDS, build)))
    for name in os.listdir(os.path.join(site, BUILDS)):
        if changed(os.path.join(site, BUILDS, name), name):
            yield f"{BUILDS}/{name} is not the build it was, its files changed"
    yield from paths_in(os.path.join(site, BUILDS, build), publish)
    if publish:
        yield from version_problems_of(build)


def changed(folder, build):
    names = files_under(folder)
    return not build.endswith(f"-{digest_of(folder)}") or LIST not in names or read(folder, LIST) != list_of(folder).encode()


def problems_of_build(folder):
    names = files_under(folder)
    for name in NEEDED:
        if name not in names:
            yield f"has no {name}"
    for name in names:
        if name.endswith(".map"):
            yield f"has the source map {name}"
        elif not ALLOWED.fullmatch(name):
            yield f"has {name}, which no web app file is called. Add it to ALLOWED if it belongs there"
    start = read(folder, "start.js").decode() if "start.js" in names else ""
    for package, file in {found.groups() for name in names if (found := SCREEN_WORDS.fullmatch(name))}:
        if f"'{package}/{file}'" not in start:
            yield f"has the strings {package}/{file}, which start.js does not load. Add them to WORDS"
    wasm = [name for name in names if name.endswith(".wasm")]
    if len(wasm) != WASM_FILES:
        yield f"has {len(wasm)} wasm files, not {WASM_FILES}"
    if not any(CANARY in read(folder, name) for name in wasm):
        yield f"names {CANARY.decode()} in no wasm file, so the demo scan sees nothing"


def version_problems_of(build):
    version = build.rpartition("-")[0]
    if version == "dev" or not any(letter.isdigit() for letter in version):
        yield f"version {version} does not tell this build from another, set OPENSENSOR_VERSION_NAME"


def paths_in(folder, publish):
    for name in files_under(folder):
        blob = read(folder, name)
        if name.endswith(".wasm") and not publish:
            start, end = imports_of(blob)
            blob = blob[:start] + PRIVATE_NAME.sub(b"", blob[start:end]) + blob[end:]
        found = [path for path in OWN if path in blob] or LOCAL.findall(blob)
        if found:
            yield f"{name} holds {len(found)} paths of the computer that built it, such as {found[0].decode(errors='replace')}"


def imports_of(blob):
    """Where the import section of a wasm file starts and ends, and nowhere in a file without one. Text of the app lies elsewhere."""
    at = 8 if blob.startswith(b"\0asm") else len(blob)
    while at < len(blob):
        kind, size, shift = blob[at], 0, 0
        while True:
            at += 1
            size |= (blob[at] & 127) << shift
            shift += 7
            if blob[at] < 128:
                break
        start, at = at + 1, at + 1 + size
        if kind == IMPORTS:
            return start, at
    return 0, 0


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
    parser.add_argument("site")
    parser.add_argument("--publish", action="store_true", help="also ask for a version, and refuse paths in the names of private functions")
    parser.add_argument("--report")
    args = parser.parse_args(argv)
    problems = list(problems_of(args.site, args.publish)) if os.path.isdir(args.site) else [f"{args.site} is no folder"]
    for problem in problems:
        print(f"::error::{problem}")
    if problems:
        return 1
    if check_no_demo.main([args.site]) or check_no_cells_feed.main([args.site]):
        return 1
    sizes = sizes_of(os.path.join(args.site, BUILDS, build_of(args.site)))
    print(sizes)
    if args.report:
        with open(args.report, "w", encoding="utf-8") as file:
            file.write(f"raw and gzip bytes\n{sizes}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

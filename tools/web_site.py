#!/usr/bin/env python3
"""Lays the production files of the web app out for a static server.

Each build gets a folder of its own, builds/<version>-<hash of its content>. Only index.html and 404.html stay at a
fixed address, so index.html is the one file a browser can hold from before. It names a single folder, and that folder
never changes. With --previous the folder the last site opened stays too, for pages that are still open.

Usage, python3 tools/web_site.py <production files> <site> [--previous <last site>]
"""

import argparse
import hashlib
import os
import re
import shutil
import sys

PAGE = "index.html"
MISSING = "404.html"
BUILDS = "builds"
# In each build, the SHA-256 of its files as `sha256sum -c` reads them. The name of the folder is the hash of this file.
LIST = "files.sha256"
# Finder on a Mac puts it into any folder it shows.
FINDER = ".DS_Store"
VERSION = re.compile(r'<meta name="app-version" content="([^"]*)">')
MADE = re.compile(r"[0-9A-Za-z][0-9A-Za-z._-]*-[0-9a-f]{12}")
SAFE = re.compile(r"[0-9A-Za-z][0-9A-Za-z._-]*")
ADDRESS = re.compile(r'(?<= src=")[^"#?:]+(?=")|(?<= href=")[^"#?:]+(?=")')
OPENS = re.compile(rf'"{BUILDS}/([^/"]+)/')


def files_under(folder):
    return sorted(os.path.relpath(os.path.join(root, name), folder).replace(os.sep, "/") for root, _dirs, names in os.walk(folder) for name in names)


def list_of(folder, leave_out=()):
    lines = []
    for name in files_under(folder):
        if name != LIST and name not in leave_out:
            with open(os.path.join(folder, name), "rb") as file:
                lines.append(f"{hashlib.sha256(file.read()).hexdigest()}  {name}\n")
    return "".join(lines)


def digest_of(folder, leave_out=()):
    """A hash of the names and the content of every file in folder."""
    return hash_of(list_of(folder, leave_out).encode())


def hash_of(listing):
    return hashlib.sha256(listing).hexdigest()[:12]


def read_text(*path):
    with open(os.path.join(*path), encoding="utf-8") as file:
        return file.read()


def build_of(site):
    """The build folder the page of site opens."""
    names = set(OPENS.findall(read_text(site, PAGE)))
    if len(names) != 1:
        raise SystemExit(f"::error::{site}/{PAGE} opens {len(names)} builds")
    return names.pop()


def clear(site):
    """Makes room for the new site. It removes only what an earlier run made, and refuses a folder with anything else."""
    if os.path.islink(site) or (os.path.exists(site) and not os.path.isdir(site)):
        raise SystemExit(f"::error::{site} is no folder")
    if not os.path.isdir(site) or not os.listdir(site):
        return
    builds = os.path.join(site, BUILDS)
    other = set(os.listdir(site)) - {PAGE, MISSING, BUILDS, FINDER}
    if os.path.isdir(builds) and not os.path.islink(builds):
        other |= {f"{BUILDS}/{name}" for name in os.listdir(builds) if name != FINDER and not MADE.fullmatch(name)}
    else:
        other.add(f"no {BUILDS}/")
    if other:
        raise SystemExit(f"::error::{site} is not a site this script made ({', '.join(sorted(other))}), give an empty folder")
    shutil.rmtree(site)


def keep_previous(previous, site, build):
    """Copies the build the last site opened. The same build again keeps what the last site kept."""
    last = build_of(previous)
    names = [last] if last != build else [name for name in os.listdir(os.path.join(previous, BUILDS)) if name != build]
    version = build.rpartition("-")[0]
    for name in names:
        if name.rpartition("-")[0] == version:
            raise SystemExit(f"::error::version {version} is online with other files, give this build a new version")
        shutil.copytree(os.path.join(previous, BUILDS, name), os.path.join(site, BUILDS, name))


def lay_out(files, site, previous=None):
    page = read_text(files, PAGE)
    version = VERSION.search(page)
    if not version or not SAFE.fullmatch(version[1]):
        raise SystemExit(f"::error::{files}/{PAGE} has no version that can name a folder")
    if previous and os.path.realpath(previous) == os.path.realpath(site):
        raise SystemExit("::error::the new site needs a folder of its own, not the one of the last site")
    fixed = (PAGE, MISSING)
    build = f"{version[1]}-{digest_of(files, fixed)}"
    clear(site)
    shutil.copytree(files, os.path.join(site, BUILDS, build), ignore=lambda folder, _names: fixed if os.path.samefile(folder, files) else ())
    with open(os.path.join(site, BUILDS, build, LIST), "w", encoding="utf-8", newline="\n") as file:
        file.write(list_of(files, fixed))
    shutil.copyfile(os.path.join(files, MISSING), os.path.join(site, MISSING))
    own = set(files_under(files))
    with open(os.path.join(site, PAGE), "w", encoding="utf-8") as file:
        file.write(ADDRESS.sub(lambda it: f"{BUILDS}/{build}/{it[0]}" if it[0] in own else it[0], page))
    if previous:
        keep_previous(previous, site, build)
    return build


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.strip().splitlines()[0])
    parser.add_argument("files")
    parser.add_argument("site")
    parser.add_argument("--previous", help="the site that is online now, whose build stays for pages still open")
    args = parser.parse_args(argv)
    print(f"{args.site} opens {BUILDS}/{lay_out(args.files, args.site, args.previous)}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

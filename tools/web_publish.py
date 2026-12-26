#!/usr/bin/env python3
"""The decisions of web-publish.yml, which puts the web app online (docs/web.md, Publish).

gate      Refuses unless this is main, verifyWeb of verify.yml passed for this very commit and the privacy policy, with
          the copy that ships, has its effective date. Prints `version=`, which no other run or attempt has.
previous  Copies the build that is online, for pages that are still open. The live site is the one copy that never
          expires. Every file is compared with the list of the build, and that list with the name of its folder.
          Without such a build it refuses, unless ALLOW_NO_PREVIOUS is true, as for the first publish.
live      Asks the live address for the page, its list, its script, a wasm file and an unknown address, until they are
          those of the given version or the time is over.

Usage, python3 tools/web_publish.py gate [policy ...]   (reads the GITHUB_ variables of the run and calls gh)
       python3 tools/web_publish.py previous <new folder> [--address https://host/]
       python3 tools/web_publish.py live <version> [--address https://host/] [--wait seconds]
"""

import argparse
import datetime
import hashlib
import http.client
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

from web_site import BUILDS, LIST, MADE, MISSING, OPENS, PAGE

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ADDRESS = "https://app.opensensor.space/"
GATE = "./gradlew verifyWeb"
# The document and the copy the app shows. Only verify compares the two, and this gate reads verifyWeb.
POLICIES = [os.path.join(ROOT, name) for name in ("docs/privacy-policy-web.md", "feature/settings/src/wasmJsMain/composeResources/files/privacy/privacy-policy-web.md")]
DATE = re.compile(r"^- Effective date (.*)\.$", re.MULTILINE)
# A detail nobody has set yet. A link has its address behind the bracket.
PLACEHOLDER = re.compile(r"\[[^\]]+\](?!\()")
LISTED = re.compile(r"([0-9a-f]{64})  (.+)")


class Refused(Exception):
    pass


# gate


def ask_github(path):
    ran = subprocess.run(["gh", "api", path], capture_output=True, text=True)
    if ran.returncode:
        raise Refused(f"GitHub did not answer for {path}. {ran.stderr.strip()}")
    return json.loads(ran.stdout)


def need_green(repository, sha):
    """The newest run of verify.yml on main for this commit decides, a pull request tests another commit."""
    runs = ask_github(f"repos/{repository}/actions/workflows/verify.yml/runs?head_sha={sha}&branch=main&per_page=100")["workflow_runs"]
    runs = [it for it in runs if it["head_sha"] == sha and it["head_branch"] == "main" and it["event"] in ("push", "workflow_dispatch")]
    if not runs:
        raise Refused(f"verify.yml has no run on main for {sha}. A change of documents starts none, so run it by hand on main")
    run = max(runs, key=lambda it: it["run_number"])
    jobs = ask_github(f"repos/{repository}/actions/runs/{run['id']}/jobs?filter=latest&per_page=100")["jobs"]
    found = [it["conclusion"] or it["status"] for it in jobs if it["name"] == GATE]
    if found != ["success"]:
        raise Refused(f"verifyWeb is {', '.join(found) or 'missing'} for {sha}, see {run['html_url']}")


def need_date(policy, today):
    dates = DATE.findall(policy)
    if len(dates) != 1 or PLACEHOLDER.search(policy):
        raise Refused("the privacy policy of the web app has no effective date, or another detail is still a placeholder")
    for form in ("%Y-%m-%d", "%d %B %Y", "%B %d, %Y"):
        try:
            date = datetime.datetime.strptime(dates[0], form).date()
        except ValueError:
            continue
        # The owner's day can be one ahead of UTC.
        if date > today + datetime.timedelta(days=1):
            raise Refused(f"the privacy policy of the web app is effective from {date}, which is still to come")
        return
    raise Refused(f"the effective date {dates[0]} is no date, write it like 31 January 2027")


def gate(policies):
    env = os.environ
    if env["GITHUB_REF"] != "refs/heads/main":
        raise Refused(f"only main is published, not {env['GITHUB_REF']}")
    for policy in policies:
        with open(policy, encoding="utf-8") as file:
            need_date(file.read(), datetime.datetime.now(datetime.timezone.utc).date())
    sha = env["GITHUB_SHA"]
    need_green(env["GITHUB_REPOSITORY"], sha)
    print(f"version=0.0.{env['GITHUB_RUN_NUMBER']}-{env['GITHUB_RUN_ATTEMPT']}-{sha[:8]}")


# The live site


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *_):
        return None


BROWSER = urllib.request.build_opener(NoRedirect)


def fetch(url):
    """Status, type and bytes. A server that fails for a moment is asked again."""
    for pause in (1, 3, None):
        try:
            with BROWSER.open(url, timeout=30) as answer:
                return answer.status, answer.headers.get_content_type(), answer.read()
        except urllib.error.HTTPError as error:
            if pause is None or (error.code < 500 and error.code != 429):
                return error.code, error.headers.get_content_type(), error.read()
        except (OSError, http.client.HTTPException) as error:
            if pause is None:
                raise Refused(f"{url} does not answer, {error}") from error
        time.sleep(pause)


def get(url):
    status, kind, body = fetch(url)
    if status != 200:
        raise Refused(f"{url} answers {status}")
    return kind, body


def online(address):
    """The page of the live site, the build it opens and the checksum of each file of it."""
    page = get(address)[1]
    builds = set(OPENS.findall(page.decode(errors="replace")))
    if len(builds) != 1 or not MADE.fullmatch(build := builds.pop()):
        raise Refused(f"{address} opens no build of the web app")
    listing = get(f"{address}{BUILDS}/{build}/{LIST}")[1]
    if hashlib.sha256(listing).hexdigest()[:12] != build.rpartition("-")[2]:
        raise Refused(f"the list of {build} is not the one its folder is named after")
    files = {}
    for line in listing.decode().splitlines():
        listed = LISTED.fullmatch(line)
        if not listed or "\\" in line or {"", ".", ".."} & set(listed[2].split("/")):
            raise Refused(f"the list of {build} has the line {line!r}")
        files[listed[2]] = listed[1]
    return page, build, files


def get_file(address, build, name, checksum):
    kind, body = get(f"{address}{BUILDS}/{build}/{urllib.parse.quote(name)}")
    if hashlib.sha256(body).hexdigest() != checksum:
        raise Refused(f"{name} of {build} is damaged, its checksum differs")
    return kind, body


def previous(address, folder, allow_none):
    if os.path.lexists(folder):
        raise SystemExit(f"::error::{folder} exists, give a new folder")
    try:
        page, build, files = online(address)
        bodies = {name: get_file(address, build, name, checksum)[1] for name, checksum in files.items()}
    except Refused as why:
        if not allow_none:
            raise Refused(f"No build to keep for open pages. {why}. Allow a publish without one only for the first, or when the site is broken") from why
        print(f"::warning::Goes on without a build before this one. {why}", file=sys.stderr)
        print("folder=")
        return
    bodies[LIST] = "".join(f"{checksum}  {name}\n" for name, checksum in files.items()).encode()
    try:
        for name, body in {PAGE: page, **{f"{BUILDS}/{build}/{name}": body for name, body in bodies.items()}}.items():
            path = os.path.join(folder, name)
            os.makedirs(os.path.dirname(path), exist_ok=True)
            with open(path, "wb") as file:
                file.write(body)
    except BaseException:
        shutil.rmtree(folder, ignore_errors=True)
        raise
    print(f"keeps {build}, {len(files)} files", file=sys.stderr)
    print(f"folder={os.path.abspath(folder)}")


def look(address, version):
    _page, build, files = online(address)
    if build.rpartition("-")[0] != version:
        raise Refused(f"{address} opens {build}, not version {version}")
    get_file(address, build, "start.js", files.get("start.js"))
    wasm = next((name for name in sorted(files) if name.endswith(".wasm")), None)
    if not wasm or get_file(address, build, wasm, files[wasm])[0] != "application/wasm":
        raise Refused(f"{wasm} of {build} is not served as application/wasm")
    status, _kind, body = fetch(f"{address}no/such/page")
    with open(os.path.join(ROOT, "web/src/wasmJsMain/resources", MISSING), "rb") as file:
        if status != 404 or body != file.read():
            raise Refused(f"an unknown address answers {status} and not with {MISSING}")
    return build


def live(address, version, wait):
    end = time.monotonic() + wait
    while True:
        try:
            print(f"{address} opens {look(address, version)}")
            return
        except Refused as why:
            if time.monotonic() >= end:
                raise
            print(f"not yet, {why}", flush=True)
        time.sleep(15)


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.strip().splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("gate").add_argument("policies", nargs="*", default=POLICIES)
    commands.add_parser("previous").add_argument("folder")
    commands.add_parser("live").add_argument("version")
    for name in ("previous", "live"):
        commands.choices[name].add_argument("--address", default=ADDRESS)
    commands.choices["live"].add_argument("--wait", type=float, default=0)
    args = parser.parse_args(argv)
    try:
        if args.command == "gate":
            gate(args.policies)
        elif args.command == "previous":
            previous(args.address, args.folder, os.environ.get("ALLOW_NO_PREVIOUS") == "true")
        else:
            live(args.address, args.version, args.wait)
    except Refused as why:
        print(f"::error::{why}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

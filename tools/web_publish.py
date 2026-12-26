#!/usr/bin/env python3
"""The decisions of web-publish.yml, which puts the web app online (docs/web.md, Publish).

gate      Refuses unless this is main, verifyWeb of verify.yml passed for this very commit and the privacy policy is no
          draft, has its effective date and is the one that ships. Prints `version=`, which no other run or attempt has.
previous  Copies the build that is online, for pages that are still open. The live site is the one copy that never
          expires. Every file is compared with the list of the build, and that list with the name of its folder.
          Without such a build it refuses. PREVIOUS_BUILD is `keep` or `leave out`, which asks for none.
page      Prints `page=`, the SHA-256 of the page of a checked site, for live.
live      Asks the live address for the page, every file of its build and an unknown address, until they are those of the
          given version or the time is over. With --page the page must be that one.

Usage, python3 tools/web_publish.py gate [--policies document copy]   (reads the GITHUB_ variables of the run and calls gh)
       python3 tools/web_publish.py previous <new folder> [--address https://host/] [--limit seconds]
       python3 tools/web_publish.py page <site>
       python3 tools/web_publish.py live <version> [--page sha256] [--address https://host/] [--limit seconds] [--wait seconds]
"""

import argparse
import contextlib
import datetime
import hashlib
import http.client
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

from web_site import BUILDS, LIST, MADE, MISSING, OPENS, PAGE, hash_of

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ADDRESS = "https://app.opensensor.space/"
GATE = "./gradlew verifyWeb"
LEAVE_OUT = "leave out"
CHOICES = ("keep", LEAVE_OUT)
# The document and the copy the app shows. Only verify compares the two otherwise, and this gate reads verifyWeb.
POLICIES = [os.path.join(ROOT, name) for name in ("docs/privacy-policy-web.md", "feature/settings/src/wasmJsMain/composeResources/files/privacy/privacy-policy-web.md")]
DATE = re.compile(r"^- Effective date (.*)\.$", re.MULTILINE)
# A detail nobody has set yet. A link has its address behind the bracket.
PLACEHOLDER = re.compile(r"\[[^\]]+\](?!\()")
# In the title or the introduction. Further down the policy speaks of the draft of an email.
UNAPPROVED = re.compile(r"\bdraft\b|\bapprov", re.IGNORECASE)
LISTED = re.compile(r"([0-9a-f]{64})  (.+)")

# A build has about 220 files and 33 MB, the largest 8 MB.
MAX_FILES = 2000
MAX_FILE = 32 << 20
MAX_ALL = 128 << 20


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


def need_date(policy, now):
    if UNAPPROVED.search(policy.partition("\n## ")[0]):
        raise Refused("the privacy policy of the web app is still a draft or waits for approval, see its title and introduction")
    dates = DATE.findall(policy)
    if len(dates) != 1 or PLACEHOLDER.search(policy):
        raise Refused("the privacy policy of the web app has no effective date, or another detail is still a placeholder")
    for form in ("%Y-%m-%d", "%d %B %Y", "%B %d, %Y"):
        try:
            date = datetime.datetime.strptime(dates[0], form).date()
        except ValueError:
            continue
        # A day begins first at UTC+14.
        if date > (now + datetime.timedelta(hours=14)).date():
            raise Refused(f"the privacy policy of the web app is effective from {date}, which is still to come")
        return
    raise Refused(f"the effective date {dates[0]} is no date, write it like 31 January 2027")


def gate(policies, now):
    env = os.environ
    if env["GITHUB_REF"] != "refs/heads/main":
        raise Refused(f"only main is published, not {env['GITHUB_REF']}")
    texts = []
    for policy in policies:
        with open(policy, "rb") as file:
            texts.append(file.read())
    need_date(texts[0].decode(), now)
    if texts[0] != texts[1]:
        raise Refused(f"the privacy policy is not the one that ships, copy {policies[0]} to {policies[1]}")
    sha = env["GITHUB_SHA"]
    need_green(env["GITHUB_REPOSITORY"], sha)
    print(f"version=0.0.{env['GITHUB_RUN_NUMBER']}-{env['GITHUB_RUN_ATTEMPT']}-{sha[:8]}")


# The live site


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *_):
        return None


BROWSER = urllib.request.build_opener(NoRedirect)


@contextlib.contextmanager
def time_limit(seconds):
    """Ends everything inside, also a server that sends a byte now and then, which no timeout of a socket does."""

    def over(*_):
        raise Refused(f"the site took over {seconds:.3g} seconds")

    signal.signal(signal.SIGALRM, over)
    signal.setitimer(signal.ITIMER_REAL, seconds)
    try:
        yield
    finally:
        signal.setitimer(signal.ITIMER_REAL, 0)


class Site:
    """What an address serves, up to a size in all."""

    def __init__(self, address):
        self.address = address
        self.left = MAX_ALL

    def read(self, url, answer):
        body = answer.read(min(MAX_FILE, self.left) + 1)
        if len(body) > MAX_FILE:
            raise Refused(f"{url} is larger than {MAX_FILE >> 20} MB")
        if len(body) > self.left:
            raise Refused(f"the build is larger than {MAX_ALL >> 20} MB in all")
        # A read up to a size does not say that the connection broke before the end.
        if len(body) < int(answer.headers.get("Content-Length") or 0):
            raise http.client.IncompleteRead(body)
        self.left -= len(body)
        return answer.status, answer.headers.get_content_type(), body

    def fetch(self, name):
        """Status, type and bytes. A server that fails for a moment is asked again."""
        url = self.address + urllib.parse.quote(name)
        for pause in (1, 3, None):
            try:
                try:
                    with BROWSER.open(url, timeout=30) as answer:
                        return self.read(url, answer)
                except urllib.error.HTTPError as error:
                    with error:
                        if pause is None or (error.code < 500 and error.code != 429):
                            return self.read(url, error)
            except (OSError, ValueError, http.client.HTTPException) as error:
                if pause is None:
                    raise Refused(f"{url} does not answer, {error!r}") from error
            time.sleep(pause)

    def get(self, name):
        status, kind, body = self.fetch(name)
        if status != 200:
            raise Refused(f"{self.address}{name} answers {status}")
        return kind, body

    def online(self):
        """The page, the build it opens and the checksum of each file of it."""
        page = self.get("")[1]
        builds = set(OPENS.findall(page.decode(errors="replace")))
        if len(builds) != 1 or not MADE.fullmatch(build := builds.pop()):
            raise Refused(f"{self.address} opens no build of the web app")
        listing = self.get(f"{BUILDS}/{build}/{LIST}")[1]
        if hash_of(listing) != build.rpartition("-")[2]:
            raise Refused(f"the list of {build} is not the one its folder is named after")
        try:
            lines = listing.decode().splitlines()
        except UnicodeDecodeError as error:
            raise Refused(f"the list of {build} is no text") from error
        if len(lines) > MAX_FILES:
            raise Refused(f"the list of {build} lists over {MAX_FILES} files")
        files = {}
        for line in lines:
            listed = LISTED.fullmatch(line)
            if not listed or "\\" in line or {"", ".", ".."} & set(listed[2].split("/")):
                raise Refused(f"the list of {build} has the line {line!r}")
            files[listed[2]] = listed[1]
        return page, build, files

    def get_file(self, build, name, checksum):
        kind, body = self.get(f"{BUILDS}/{build}/{name}")
        if hashlib.sha256(body).hexdigest() != checksum:
            raise Refused(f"{name} of {build} is damaged, its checksum differs")
        return kind, body


def previous(address, folder, choice, limit):
    if choice not in CHOICES:
        raise Refused(f"PREVIOUS_BUILD is {choice!r}, say keep or leave out")
    if choice == LEAVE_OUT:
        print("::warning::Leaves out the build that is online, as asked. A page still open on it can miss a file", file=sys.stderr)
        print("folder=")
        return
    if os.path.lexists(folder):
        raise Refused(f"{folder} exists, give a new folder")
    try:
        with time_limit(limit):
            site = Site(address)
            page, build, files = site.online()
            bodies = {name: site.get_file(build, name, checksum)[1] for name, checksum in files.items()}
    except Refused as why:
        raise Refused(f"No build to keep for open pages. {why}. Choose to leave it out for the first publish, or when the site is broken") from why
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


def look(address, version, page_hash):
    site = Site(address)
    page, build, files = site.online()
    if build.rpartition("-")[0] != version:
        raise Refused(f"{address} opens {build}, not version {version}")
    if page_hash is not None and hashlib.sha256(page).hexdigest() != page_hash:
        raise Refused(f"the page of {address} is not the one that was checked")
    for name, checksum in files.items():
        kind, _body = site.get_file(build, name, checksum)
        if name.endswith(".wasm") and kind != "application/wasm":
            raise Refused(f"{name} of {build} is served as {kind} and not as application/wasm")
    # The 404.html of the site itself, which after a rollback is not the one of this checkout.
    status, _kind, body = site.fetch("no/such/page")
    if status != 404 or body != site.get(MISSING)[1]:
        raise Refused(f"an unknown address answers {status} and not with {MISSING}")
    return build


def live(address, version, page_hash, wait, limit):
    end = time.monotonic() + wait
    left = wait
    while True:
        try:
            with time_limit(min(limit, left) if wait > 0 else limit):
                build = look(address, version, page_hash)
            print(f"{address} opens {build}")
            return
        except Refused as why:
            left = end - time.monotonic()
            if left > 0:
                print(f"not yet, {why}", flush=True)
                time.sleep(min(15, left))
                left = end - time.monotonic()
            if left <= 0:
                raise


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.strip().splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("gate").add_argument("--policies", nargs=2, default=POLICIES)
    now = datetime.datetime.now(datetime.timezone.utc)
    commands.choices["gate"].add_argument("--now", type=datetime.datetime.fromisoformat, default=now, help="another time than now, for the tests")
    commands.add_parser("previous").add_argument("folder")
    commands.add_parser("page").add_argument("site")
    commands.add_parser("live").add_argument("version")
    for name in ("previous", "live"):
        commands.choices[name].add_argument("--address", default=ADDRESS)
        commands.choices[name].add_argument("--limit", type=float, default=180, help="seconds for one look at the whole site")
    commands.choices["live"].add_argument("--wait", type=float, default=0, help="seconds to go on asking, one look without it")
    commands.choices["live"].add_argument("--page", help="the SHA-256 of the page, as page prints it")
    args = parser.parse_args(argv)
    try:
        if args.command == "gate":
            gate(args.policies, args.now.astimezone(datetime.timezone.utc))
        elif args.command == "previous":
            previous(args.address, args.folder, os.environ.get("PREVIOUS_BUILD", ""), args.limit)
        elif args.command == "page":
            with open(os.path.join(args.site, PAGE), "rb") as file:
                print(f"page={hashlib.sha256(file.read()).hexdigest()}")
        else:
            live(args.address, args.version, args.page, args.wait, args.limit)
    except Refused as why:
        print(f"::error::{why}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

#!/usr/bin/env python3
"""Decide whether a push changes only files that verify.yml skips, so the pre-push gate can skip too.

The one list is `paths` in .github/workflows/verify.yml, read from the pushed commit. Exits 0 to skip and
1 to run the gate, with the reason. Every doubt runs it, such as a merge, a force push, a tag, a missing
origin/main or a range git cannot read. tools/hooks/verify.sh runs it with the PRE_COMMIT_* variables of the
push. The self test builds small repositories and also fails when a test reads a skipped document.

Usage: docs_only_push.py
       docs_only_push.py --self-test
"""

import json
import os
import pathlib
import re
import subprocess
import sys
import tempfile

WORKFLOW = ".github/workflows/verify.yml"
MAIN = "refs/remotes/origin/main"


class RunGate(Exception):
    """Why the gate has to run."""


def git(root, *args):
    return subprocess.run(["git", *args], cwd=root, check=True, capture_output=True, text=True).stdout.strip()


def matcher(pattern):
    """A GitHub path filter as a regular expression. Only `*` and `**` are known here."""
    if not re.fullmatch(r"[\w./*-]+", pattern):
        raise RunGate(f"the path filter {pattern} is not understood")
    parts = {"**/": "(?:.*/)?", "**": ".*", "*": "[^/]*"}
    return re.compile("".join(parts.get(part) or re.escape(part) for part in re.split(r"(\*\*/|\*\*|\*)", pattern)))


def read_filters(workflow):
    """The filters of the push and the pull request trigger, which have to be the same."""
    lists = [json.loads(found) for found in re.findall(r"^    paths: (\[.*\])$", workflow, re.M)]
    if len(lists) != 2 or lists[0] != lists[1] or "paths-ignore:" in workflow:
        raise RunGate(f"{WORKFLOW} has no two equal path filters")
    return [(not entry.startswith("!"), matcher(entry.lstrip("!"))) for entry in lists[0]]


def needs_gate(path, filters):
    """As GitHub reads `paths`, the last filter that matches decides."""
    return next((wanted for wanted, regex in reversed(filters) if regex.fullmatch(path)), False)


def skip_reason(root, env):
    """Why this push needs no gate. Raises RunGate, or whatever went wrong, when it does."""
    start, end = env.get("PRE_COMMIT_FROM_REF"), env.get("PRE_COMMIT_TO_REF")
    if not start or not end:
        raise RunGate("this is no push of one range")
    remote, target = env["PRE_COMMIT_REMOTE_NAME"], env["PRE_COMMIT_REMOTE_BRANCH"]
    if not target.startswith("refs/heads/"):
        raise RunGate(f"{target} is not a branch")
    # Gradle would test the checkout, so only its own commit can be judged. pre-commit also names just
    # the first ref of a push of several.
    if git(root, "rev-parse", "HEAD") != end:
        raise RunGate("the pushed commit is not the one checked out")
    # A new branch has no remote copy here. All of its files since origin/main are judged below, and an
    # outdated origin/main only adds files.
    known = git(root, "for-each-ref", "--format=%(objectname)", f"refs/remotes/{remote}/{target[len('refs/heads/'):]}")
    if known and known != start:
        raise RunGate("the remote branch has commits this clone does not know")
    if git(root, "merge-base", start, end) != start:
        raise RunGate("the push replaces commits")
    base = git(root, "merge-base", MAIN, end)
    if git(root, "rev-list", "--merges", f"{base}..{end}"):
        raise RunGate("the range has a merge")
    files = [path for path in git(root, "diff", "--name-only", "--no-renames", "-z", base, end).split("\0") if path]
    if not files:
        raise RunGate("there is no changed file to judge")
    filters = read_filters(git(root, "show", f"{end}:{WORKFLOW}"))
    for path in files:
        if needs_gate(path, filters):
            raise RunGate(f"{path} needs it")
    return f"all {len(files)} changed files since origin/main are documents without a test"


def tested_documents(root, filters):
    """Skipped files whose path a test or a build file names outside a comment."""
    files = git(root, "ls-files").splitlines()
    skipped = [path for path in files if "/" in path and not needs_gate(path, filters)]
    readers = [path for path in files if path.endswith(".gradle.kts") or re.search(r"/src/\w*[tT]est/.*\.kt$", path)]
    code = "\n".join(
        line
        for path in readers
        for line in (pathlib.Path(root) / path).read_text(encoding="utf-8").splitlines()
        if not line.lstrip().startswith(("//", "*", "/*"))
    )
    return [path for path in skipped if path in code]


def self_test():
    root = pathlib.Path(__file__).resolve().parent.parent
    workflow = (root / WORKFLOW).read_text(encoding="utf-8")
    failed = []
    count = 0

    def check(name, right):
        nonlocal count
        count += 1
        if not right:
            failed.append(name)

    try:
        filters = read_filters(workflow)
    except RunGate as error:
        print(f"self test case failed: {error}", file=sys.stderr)
        return 1
    for path, wanted in [
        ("README.md", False),
        ("docs/status.md", False),
        ("docs/design/peacock/expressions-review.png", False),
        ("core/AGENTS.md", False),
        ("docs/privacy-policy.md", True),
        ("feature/settings/src/commonMain/composeResources/files/privacy/privacy-policy.md", True),
        ("feature/settings/src/commonMain/composeResources/files/notices/libraries/protomaps-basemaps/LICENSE.md", True),
        ("app/build.gradle.kts", True),
        ("core/docs/Reader.kt", True),
        ("NOTICE", True),
        (".github/workflows/verify.yml", True),
    ]:
        check(f"{path} needs the gate {wanted}", needs_gate(path, filters) == wanted)
    check(f"no test reads a skipped document, {tested_documents(root, filters)}", not tested_documents(root, filters))

    clean = {key: value for key, value in os.environ.items() if not key.startswith(("GIT_", "PRE_COMMIT_"))}
    os.environ.clear()
    os.environ.update(clean)

    def push(change, remote_ref="refs/heads/work", **changed_env):
        """The answer for a branch that was pushed once with a document, after `change`."""
        with tempfile.TemporaryDirectory() as folder:
            repo = pathlib.Path(folder)

            def commit(*paths, text="new"):
                for path in paths:
                    (repo / path).parent.mkdir(parents=True, exist_ok=True)
                    (repo / path).write_text(text, encoding="utf-8")
                git(repo, "add", "-A")
                git(repo, "-c", "user.name=t", "-c", "user.email=t@localhost", "commit", "-qm", "x", "--allow-empty")
                return git(repo, "rev-parse", "HEAD")

            git(repo, "init", "-q", "-b", "work")
            git(repo, "config", "core.hooksPath", "/dev/null")
            commit(WORKFLOW, text=workflow)
            git(repo, "update-ref", MAIN, commit("App.kt", "docs/a.md", text="old\n" * 9))
            pushed = commit("docs/b.md")
            git(repo, "update-ref", "refs/remotes/origin/work", pushed)
            change(repo, commit)
            tracking = git(repo, "for-each-ref", "--format=%(objectname)", remote_ref.replace("refs/heads/", "refs/remotes/origin/"))
            env = {
                "PRE_COMMIT_FROM_REF": tracking or pushed,
                "PRE_COMMIT_TO_REF": git(repo, "rev-parse", "work"),
                "PRE_COMMIT_REMOTE_NAME": "origin",
                "PRE_COMMIT_REMOTE_BRANCH": remote_ref,
            }
            env.update(changed_env)
            skip, reason = may_skip(repo, {key: value for key, value in env.items() if value})
            return "skip" if skip else reason

    def merge(repo, commit):
        git(repo, "checkout", "-qb", "side", "HEAD^")
        commit("docs/side.md")
        git(repo, "checkout", "-q", "work")
        git(repo, "-c", "user.name=t", "-c", "user.email=t@localhost", "merge", "-q", "--no-edit", "side")

    def move_code(repo, commit):
        git(repo, "mv", "App.kt", "docs/App.md")
        commit()

    def force(repo, commit):
        git(repo, "reset", "-q", "--hard", MAIN)
        commit("docs/c.md")

    def documents(repo, commit):
        commit("docs/a.md", "README.md", "docs/ü n.md")

    def documents_on_main(repo, commit):
        # A clone of main with one new document commit on top.
        git(repo, "update-ref", MAIN, "HEAD")
        documents(repo, commit)

    def code_before(repo, commit):
        commit("App.kt")
        git(repo, "update-ref", "refs/remotes/origin/work", "HEAD")
        commit("docs/c.md")

    def other_checkout(repo, commit):
        documents(repo, commit)
        git(repo, "checkout", "-q", "--detach", "HEAD^")

    def with_ref(ref, *more):
        def change(repo, commit):
            documents(repo, commit)
            git(repo, "update-ref", *more, ref)

        return change

    def new_branch(change):
        def changed(repo, commit):
            change(repo, commit)
            git(repo, "update-ref", "-d", "refs/remotes/origin/work")

        return changed

    def main_moved_on(repo, commit):
        documents(repo, commit)
        git(repo, "checkout", "-q", "--detach", MAIN)
        git(repo, "update-ref", MAIN, commit("App.kt"))
        git(repo, "checkout", "-q", "work")

    def outdated_main(repo, commit):
        # The branch starts at a newer main with code that this clone has not fetched as origin/main.
        commit("App.kt")
        documents(repo, commit)

    def unrelated_main(repo, commit):
        documents(repo, commit)
        git(repo, "checkout", "-q", "--orphan", "other")
        git(repo, "update-ref", MAIN, commit("Other.kt"))
        git(repo, "checkout", "-q", "work")

    def broken_list(repo, commit):
        commit(WORKFLOW, text="on: push")
        git(repo, "update-ref", MAIN, "HEAD")
        commit("docs/c.md")

    def unknown_filter(repo, commit):
        commit(WORKFLOW, text=workflow.replace('"!docs/**"', '"!docs/[a-z]**"'))
        git(repo, "update-ref", MAIN, "HEAD")
        commit("docs/c.md")

    # The name, the answer or a part of the reason, the change since the last push and what else differs.
    cases = [
        ("only documents", "skip", documents, {}),
        ("documents pushed to main", "skip", documents_on_main, {"remote_ref": "refs/heads/main"}),
        ("code", "App.kt", lambda repo, commit: commit("docs/a.md", "App.kt"), {}),
        ("a document with a test", "docs/privacy-policy.md", lambda repo, commit: commit("docs/privacy-policy.md"), {}),
        ("code moved into a document", "App.kt", move_code, {}),
        ("code in the push before", "App.kt", code_before, {}),
        ("a merge", "merge", merge, {}),
        ("a force push", "replaces", force, {}),
        ("a new branch with documents", "skip", new_branch(documents), {}),
        ("a new branch with one code file", "App.kt", new_branch(lambda repo, commit: commit("docs/c.md", "App.kt")), {}),
        ("a new branch behind origin/main", "skip", new_branch(main_moved_on), {}),
        ("a new branch, outdated origin/main before code", "App.kt", new_branch(outdated_main), {}),
        ("a new branch without origin/main", "could not be read", new_branch(with_ref(MAIN, "-d")), {}),
        ("a new branch without a merge base", "could not be read", new_branch(unrelated_main), {}),
        ("a remote branch this clone has not fetched", "does not know", documents, {"PRE_COMMIT_FROM_REF": MAIN}),
        ("a tag", "not a branch", documents, {"remote_ref": "refs/tags/v1.2.0"}),
        ("no origin/main", "could not be read", with_ref(MAIN, "-d"), {}),
        ("another commit than the checkout", "checked out", other_checkout, {}),
        ("a commit git does not have", "checked out", documents, {"PRE_COMMIT_TO_REF": "1" * 40}),
        ("no push at all", "no push", documents, {"PRE_COMMIT_FROM_REF": "", "PRE_COMMIT_TO_REF": ""}),
        ("nothing changed", "no changed file", lambda repo, commit: git(repo, "update-ref", MAIN, "HEAD"), {}),
        ("no list in the workflow", "path filters", broken_list, {}),
        ("a filter this script does not know", "not understood", unknown_filter, {}),
    ]
    for name, want, change, more in cases:
        answer = push(change, **more)
        check(f"{name}, {answer}", answer == want if want == "skip" else want in answer)
    for name in failed:
        print(f"self test case failed: {name}", file=sys.stderr)
    print(f"{count} self test cases, {len(failed)} failed")
    return 1 if failed else 0


def may_skip(root, env):
    try:
        return True, skip_reason(root, env)
    except RunGate as error:
        return False, str(error)
    except (OSError, ValueError, KeyError, subprocess.CalledProcessError) as error:
        return False, f"the push could not be read, {type(error).__name__}"


def main(argv):
    if argv == ["--self-test"]:
        return self_test()
    if argv:
        print(__doc__.strip(), file=sys.stderr)
        return 2
    skip, reason = may_skip(pathlib.Path.cwd(), os.environ)
    print(f"{'Skipping' if skip else 'Running'} the Gradle gate, {reason}")
    return 0 if skip else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

#!/usr/bin/env python3
"""Decide whether a failed workflow run only lacked a macOS runner, so its iOS jobs can run again (#411).

GitHub cancels a job that gets no runner after about 15 minutes. Such a job has no steps and its run
concludes as failure. A job that ran a step and did not pass is a real result and is never rerun.
Prints `retry=true` or `retry=false` for GITHUB_OUTPUT, and the reason on stderr.
retry-ios-runner.yml runs it. The self test reads runs recorded in tools/fixtures/ios_retry.json.

Usage: retry_unstarted_ios.py <workflow_run event.json> <jobs.json> <open pulls.json>
       retry_unstarted_ios.py --self-test
"""

import copy
import json
import pathlib
import sys

MAX_ATTEMPTS = 3
CASES = pathlib.Path(__file__).parent / "fixtures" / "ios_retry.json"


def ios_never_started(job: dict) -> bool:
    return job["name"].startswith("iOS ") and job["conclusion"] == "cancelled" and not job["steps"]


def decide(run: dict, jobs: list[dict], open_heads: list[str]) -> tuple[bool, str]:
    """Answer for one completed run attempt. `open_heads` are the head commits of the open pull requests of its branch."""
    if run["conclusion"] != "failure":
        return False, f"the run concluded as {run['conclusion']}"
    if run["run_attempt"] >= MAX_ATTEMPTS:
        return False, f"attempt {run['run_attempt']} is the last one"
    others = [j["name"] for j in jobs if j["conclusion"] not in ("success", "skipped") and not ios_never_started(j)]
    if others:
        return False, f"did not pass: {', '.join(others)}"
    waiting = [j["name"] for j in jobs if ios_never_started(j)]
    if not waiting:
        return False, "no iOS job waited for a runner"
    if run["event"] == "pull_request" and run["head_sha"] not in open_heads:
        return False, "the pull request moved on or closed"
    return True, f"never got a runner: {', '.join(waiting)}"


def self_test() -> int:
    cases = json.loads(CASES.read_text(encoding="utf-8"))
    checks = [(c["name"], c["retry"], c["run"], c["jobs"], [c["run"]["head_sha"]]) for c in cases]
    # Variations of a recorded run that should retry, one change each.
    base = next(c for c in cases if c["retry"] and c["run"]["event"] == "pull_request")
    run, jobs = base["run"], base["jobs"]
    checks.append(("second attempt", True, {**run, "run_attempt": 2}, jobs, [run["head_sha"]]))
    checks.append(("third attempt", False, {**run, "run_attempt": 3}, jobs, [run["head_sha"]]))
    checks.append(("newer head", False, run, jobs, ["0" * 40]))
    checks.append(("closed pull request", False, run, jobs, []))
    for conclusion in ("failure", "timed_out", "cancelled"):
        changed = copy.deepcopy(jobs)
        other = next(j for j in changed if j["conclusion"] == "success")
        other["conclusion"] = conclusion
        checks.append((f"another job ran and ended as {conclusion}", False, run, changed, [run["head_sha"]]))
    linux = [{**j, "name": "Linux job"} if ios_never_started(j) else j for j in jobs]
    checks.append(("only a Linux job never started", False, run, linux, [run["head_sha"]]))
    mixed = [{**j, "conclusion": "cancelled", "steps": []} if j["name"] == "./gradlew verify" else j for j in jobs]
    checks.append(("a Linux job never started either", False, run, mixed, [run["head_sha"]]))

    failed = [name for name, want, *args in checks if decide(*args)[0] != want]
    for name in failed:
        print(f"self test case failed: {name}", file=sys.stderr)
    print(f"{len(checks)} self test cases, {len(failed)} failed")
    return 1 if failed else 0


def main() -> int:
    if sys.argv[1:] == ["--self-test"]:
        return self_test()
    if len(sys.argv) != 4:
        print(__doc__.strip(), file=sys.stderr)
        return 2
    event, jobs, pulls = (json.loads(pathlib.Path(p).read_text(encoding="utf-8")) for p in sys.argv[1:])
    retry, reason = decide(event["workflow_run"], jobs["jobs"], [p["head"]["sha"] for p in pulls])
    print(reason, file=sys.stderr)
    print(f"retry={'true' if retry else 'false'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

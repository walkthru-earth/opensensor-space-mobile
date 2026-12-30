#!/usr/bin/env python3
"""Decide whether a workflow run only lacked a macOS runner, so its iOS jobs can run again (#411).

GitHub cancels a job that gets no runner after about 15 minutes. Such a job has no steps and its run
concludes as failure. When another job of the run is rerun, the new attempt carries the iOS job over and
concludes as cancelled. So does a run that a newer push or a person cancelled. GitHub tells them apart by
the annotation it writes on the job, so a cancelled run counts only with NOT_ACQUIRED.
A job that ran a step and did not pass is a real result and is never rerun.
Prints `retry=true` or `retry=false` for GITHUB_OUTPUT, for a cancelled run also `job=<id>`, and the reason on stderr.
retry-ios-runner.yml runs it. The self test reads runs recorded in tools/fixtures/ios_retry.json.

Usage: retry_unstarted_ios.py <workflow_run event.json> <jobs.json> <open pulls.json> <annotations.json>
       retry_unstarted_ios.py --self-test
jobs.json lists the jobs of every attempt, annotations.json the messages by job id.
"""

import copy
import json
import pathlib
import sys

MAX_ATTEMPTS = 3
NOT_ACQUIRED = "The job was not acquired by Runner"
CASES = pathlib.Path(__file__).parent / "fixtures" / "ios_retry.json"


def ios_never_started(job: dict) -> bool:
    return job["name"].startswith("iOS ") and job["conclusion"] == "cancelled" and not job["steps"]


def not_acquired(job: dict, every: list[dict], annotations: dict[str, list[str]]) -> bool:
    """Whether GitHub says that no runner took the job. A job carried over has the end time of the first one, and only that one has the annotation."""
    same = [j for j in every if (j["name"], j.get("completed_at")) == (job["name"], job.get("completed_at")) and ios_never_started(j)]
    return any(m.startswith(NOT_ACQUIRED) for j in same for m in annotations.get(str(j.get("id")), []))


def decide(run: dict, every: list[dict], open_heads: list[str], annotations: dict[str, list[str]]) -> tuple[bool, str]:
    """Answer for one completed run attempt. `every` holds the jobs of all attempts, `open_heads` the head commits of the open pull requests of its branch."""
    jobs = [j for j in every if j.get("run_attempt", run["run_attempt"]) == run["run_attempt"]]
    if run["conclusion"] not in ("failure", "cancelled"):
        return False, f"the run concluded as {run['conclusion']}"
    if run["run_attempt"] >= MAX_ATTEMPTS:
        return False, f"attempt {run['run_attempt']} is the last one"
    others = [j["name"] for j in jobs if j["conclusion"] not in ("success", "skipped") and not ios_never_started(j)]
    if others:
        return False, f"did not pass: {', '.join(others)}"
    waiting = [j["name"] for j in jobs if ios_never_started(j)]
    if not waiting:
        return False, "no iOS job waited for a runner"
    if run["conclusion"] == "cancelled" and not all(not_acquired(j, every, annotations) for j in jobs if ios_never_started(j)):
        return False, "the run was cancelled, and not for want of a runner"
    if run["event"] == "pull_request" and run["head_sha"] not in open_heads:
        return False, "the pull request moved on or closed"
    return True, f"never got a runner: {', '.join(waiting)}"


def self_test() -> int:
    cases = json.loads(CASES.read_text(encoding="utf-8"))
    checks = [(c["name"], c["retry"], c["run"], c["jobs"], [c["run"]["head_sha"]], c.get("annotations", {})) for c in cases]
    # Variations of a recorded run that should retry, one change each.
    base = next(c for c in cases if c["retry"] and c["run"]["conclusion"] == "failure" and c["run"]["event"] == "pull_request")
    run, jobs = base["run"], base["jobs"]
    checks.append(("second attempt", True, {**run, "run_attempt": 2}, jobs, [run["head_sha"]], {}))
    checks.append(("third attempt", False, {**run, "run_attempt": 3}, jobs, [run["head_sha"]], {}))
    checks.append(("newer head", False, run, jobs, ["0" * 40], {}))
    checks.append(("closed pull request", False, run, jobs, [], {}))
    for conclusion in ("failure", "timed_out", "cancelled"):
        changed = copy.deepcopy(jobs)
        other = next(j for j in changed if j["conclusion"] == "success")
        other["conclusion"] = conclusion
        checks.append((f"another job ran and ended as {conclusion}", False, run, changed, [run["head_sha"]], {}))
    linux = [{**j, "name": "Linux job"} if ios_never_started(j) else j for j in jobs]
    checks.append(("only a Linux job never started", False, run, linux, [run["head_sha"]], {}))
    mixed = [{**j, "conclusion": "cancelled", "steps": []} if j["name"] == "./gradlew verify" else j for j in jobs]
    checks.append(("a Linux job never started either", False, run, mixed, [run["head_sha"]], {}))

    # The same for the recorded run that concluded as cancelled.
    base = next(c for c in cases if c["retry"] and c["run"]["conclusion"] == "cancelled")
    run, jobs, said = base["run"], base["jobs"], base["annotations"]
    heads = [run["head_sha"]]
    checks.append(("cancelled, third attempt", False, {**run, "run_attempt": 3}, [{**j, "run_attempt": 3} for j in jobs], heads, said))
    checks.append(("cancelled, newer head", False, run, jobs, ["0" * 40], said))
    checks.append(("cancelled, closed pull request", False, run, jobs, [], said))
    checks.append(("cancelled, no annotation", False, run, jobs, heads, {}))
    person = {i: ["The run was canceled by @someone."] for i in said}
    checks.append(("cancelled by a person", False, run, jobs, heads, person))
    again = [{**j, "completed_at": "2026-12-27T13:30:00Z"} if j["run_attempt"] == 2 else j for j in jobs]
    checks.append(("the iOS job was started again and cancelled", False, run, again, heads, said))
    stopped = [{**j, "conclusion": "cancelled"} if j["run_attempt"] == 2 and j["name"] == "./gradlew verifyWeb" else j for j in jobs]
    checks.append(("cancelled while another job ran", False, run, stopped, heads, said))
    stepped = [{**j, "steps": [{"name": "Set up job", "conclusion": "success"}]} if ios_never_started(j) else j for j in jobs]
    checks.append(("cancelled, the iOS job ran a step", False, run, stepped, heads, said))

    failed = [name for name, want, *args in checks if decide(*args)[0] != want]
    for name in failed:
        print(f"self test case failed: {name}", file=sys.stderr)
    print(f"{len(checks)} self test cases, {len(failed)} failed")
    return 1 if failed else 0


def main() -> int:
    if sys.argv[1:] == ["--self-test"]:
        return self_test()
    if len(sys.argv) != 5:
        print(__doc__.strip(), file=sys.stderr)
        return 2
    event, jobs, pulls, annotations = (json.loads(pathlib.Path(p).read_text(encoding="utf-8")) for p in sys.argv[1:])
    retry, reason = decide(event["workflow_run"], jobs, [p["head"]["sha"] for p in pulls], annotations)
    print(reason, file=sys.stderr)
    print(f"retry={'true' if retry else 'false'}")
    run = event["workflow_run"]
    if retry and run["conclusion"] == "cancelled":
        print(f"job={next(j['id'] for j in jobs if j['run_attempt'] == run['run_attempt'] and ios_never_started(j))}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""Boot an iOS simulator with a time limit, and once more on a fresh device when that fails (#411).

A simulator that never boots otherwise fails deep inside `xcodebuild test`, where it reads like a code
failure. Prints `udid=<device>` for GITHUB_OUTPUT, and the progress on stderr. The Kotlin simulator
tests do not need it, since Gradle runs them with `simctl spawn --standalone`, which boots no device.
ios-swift-tests.yml runs it.

On a GitHub hosted runner a fresh device stays for the steps after this one, and goes with the runner.
Anywhere else it is deleted before the script ends, so such a run prints no `udid`.

Usage: boot_simulator.py <device name> <iOS version> [seconds per attempt, default 240]
       boot_simulator.py --self-test
"""

import json
import os
import subprocess
import sys
import time

# For the simctl calls that only read or change the device list.
SHORT_LIMIT = 60


def simctl(*args, limit=SHORT_LIMIT):
    return subprocess.run(
        ["xcrun", "simctl", *args], check=True, capture_output=True, text=True, timeout=limit
    ).stdout


def reason(error):
    if isinstance(error, subprocess.TimeoutExpired):
        return f"no answer after {error.timeout:g} seconds"
    return f"exit code {error.returncode}, {(error.stderr or '').strip()[-300:]}"


def boot(name, version, limit, keep, run=simctl):
    """The booted device, or None, and a line for each thing that failed. LookupError when no device has the name.

    Failures beside a booted device mean that it is the fresh one. Without `keep` that one is deleted again.
    """
    runtime = f"com.apple.CoreSimulator.SimRuntime.iOS-{version.replace('.', '-')}"
    failures = []
    created = None

    def attempt(*args):
        try:
            run(*args)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            pass  # Cleaning up must not hide the result, and a device that never booted may refuse it.

    try:
        devices = json.loads(run("list", "devices", "available", "-j"))["devices"].get(runtime, [])
        device = next((d for d in devices if d["name"] == name), None)
        if device is None:
            raise LookupError(f"There is no {name} with iOS {version} on this runner, so check the pinned Xcode")
        for fresh in (False, True):
            if fresh:
                created = run("create", f"{name} retry", device["deviceTypeIdentifier"], runtime).strip()
            udid = created or device["udid"]
            try:
                # Boots the device if needed and returns once it finished booting.
                run("bootstatus", udid, "-b", limit=limit)
                return udid, failures
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
                failures.append(f"{'fresh ' if fresh else ''}device {udid} did not boot, {reason(error)}")
            attempt("shutdown", udid)
    except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
        failures.append(f"simctl {error.cmd[2]} failed, {reason(error)}")
    finally:
        if created and not keep:
            attempt("shutdown", created)
            attempt("delete", created)
    return None, failures


def self_test():
    listing = {"com.apple.CoreSimulator.SimRuntime.iOS-27-2": [{"name": "Phone", "udid": "OLD", "deviceTypeIdentifier": "type"}]}
    hang, crash = "hang", "crash"

    def fake(faults, calls):
        def run(*args, limit=SHORT_LIMIT):
            calls.append(" ".join(args))
            fault = faults.get(" ".join(args[:2])) or faults.get(args[0])
            if fault == hang:
                raise subprocess.TimeoutExpired(["xcrun", "simctl", *args], limit)
            if fault == crash:
                raise subprocess.CalledProcessError(1, ["xcrun", "simctl", *args], "", "Unable to boot")
            return {"list": json.dumps({"devices": listing}), "create": "NEW\n"}.get(args[0], "")

        return run

    # The name, the simulator, its version, what simctl does wrong, the booted device, and what the failures say.
    cases = [
        ("boots at once", "Phone", "27.2", {}, "OLD", []),
        ("hangs, then a fresh one boots", "Phone", "27.2", {"bootstatus OLD": hang}, "NEW", ["no answer after 9 seconds"]),
        ("fails, then a fresh one boots", "Phone", "27.2", {"bootstatus OLD": crash}, "NEW", ["Unable to boot"]),
        ("a stuck shutdown does not stop the retry", "Phone", "27.2", {"bootstatus OLD": hang, "shutdown": hang}, "NEW", ["OLD"]),
        ("both hang", "Phone", "27.2", {"bootstatus": hang}, None, ["device OLD", "fresh device NEW"]),
        ("both fail", "Phone", "27.2", {"bootstatus": crash}, None, ["device OLD", "fresh device NEW"]),
        ("no fresh device", "Phone", "27.2", {"bootstatus OLD": hang, "create": crash}, None, ["device OLD", "simctl create"]),
        ("the device list hangs", "Phone", "27.2", {"list": hang}, None, ["simctl list"]),
        ("another version", "Phone", "27.1", {}, None, ["no Phone with iOS 27.1"]),
    ]
    create = "create Phone retry type com.apple.CoreSimulator.SimRuntime.iOS-27-2"
    failed = []
    for name, device, version, faults, want, says, keep in [(*case, keep) for case in cases for keep in (True, False)]:
        calls = []
        try:
            udid, failures = boot(device, version, 9, keep, fake(faults, calls))
        except LookupError as error:
            udid, failures = None, [str(error)]
        boots = [call for call in calls if call.startswith("bootstatus")]
        creates = [call for call in calls if call.startswith("create")]
        # A fresh device goes at the end, unless the steps after this one need it.
        deletes = ["delete NEW"] if creates and "create" not in faults and not keep else []
        right = (
            udid == want
            and len(failures) == len(says)
            and all(part in failure for part, failure in zip(says, failures))
            and boots == ["bootstatus OLD -b", "bootstatus NEW -b"][: len(boots)]
            and creates in ([], [create])
            and [call for call in calls if call.startswith("delete")] == deletes
        )
        if not right:
            failed.append(f"{name}, keep {keep}, {udid}, {failures}, {calls}")
    for name in failed:
        print(f"self test case failed: {name}", file=sys.stderr)
    print(f"{len(cases) * 2} self test cases, {len(failed)} failed")
    return 1 if failed else 0


def main(argv):
    if argv == ["--self-test"]:
        return self_test()
    if len(argv) not in (2, 3):
        print(__doc__.strip(), file=sys.stderr)
        return 2
    name, version = argv[:2]
    hosted = os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted"
    started = time.monotonic()
    try:
        udid, failures = boot(name, version, float(argv[2]) if len(argv) == 3 else 240, keep=hosted)
    except LookupError as error:
        print(f"::error::{error}", file=sys.stderr)
        return 1
    took = f"after {time.monotonic() - started:.0f} seconds"
    if udid is None:
        why = "; ".join(failures).replace("\n", " ")
        print(f"::error::The simulator {name} (iOS {version}) did not boot, {took}. This is a runner fault, not a code failure, so rerun the job. {why}", file=sys.stderr)
        return 1
    for failure in failures:
        print("::warning::Simulator retried, " + failure.replace("\n", " "), file=sys.stderr)
    print(f"{name} (iOS {version}) {udid} is ready {took}", file=sys.stderr)
    if failures and not hosted:
        print("The fresh device is deleted again, since this is not a hosted runner", file=sys.stderr)
    else:
        print(f"udid={udid}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

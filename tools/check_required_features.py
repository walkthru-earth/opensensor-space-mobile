#!/usr/bin/env python3
"""Fails when an APK requires another device feature than the app needs.

Google Play hides an app from every device that lacks a feature its manifest requires, declared or
implied by a permission or a screen orientation, and a library's manifest can add one. This compares
what `aapt2 dump badging` reads from the built APK with the list below. To let a device without a new
feature have the app, declare the feature with `android:required="false"` in
app/src/main/AndroidManifest.xml. Usage, python3 tools/check_required_features.py <app.apk>
"""

import os
import re
import subprocess
import sys

REQUIRED = {
    # The sensors speak Bluetooth LE, and Wi-Fi needs a token that comes over Bluetooth.
    "android.hardware.bluetooth_le",
    # Android's default for every app, a touch screen or a pointer that imitates one.
    "android.hardware.faketouch",
}
# A feature, an OpenGL ES version, a shared library or a keyboard and pointer kind that Play filters on.
# The `-not-required` and `-implied-` lines name what is optional or repeat a feature line.
FILTER = re.compile(r"^\s*(uses-feature|uses-gl-es|uses-library|uses-static-library|uses-configuration):\s*(.*)$")


def aapt2():
    tools = os.path.join(os.environ["ANDROID_HOME"], "build-tools")
    newest = max(os.listdir(tools), key=lambda name: [int(part) for part in re.findall(r"\d+", name)])
    return os.path.join(tools, newest, "aapt2")


def main(argv):
    if len(argv) != 1:
        print(__doc__.strip(), file=sys.stderr)
        return 2
    badging = subprocess.run([aapt2(), "dump", "badging", argv[0]], check=True, capture_output=True, text=True).stdout
    found = set()
    for kind, value in (match.groups() for match in map(FILTER.match, badging.splitlines()) if match):
        name = re.match(r"(?:name=)?'([^']+)'", value)
        found.add(name.group(1) if kind == "uses-feature" and name else f"{kind} {value}")
    reasons = dict(re.findall(r"uses-implied-feature: name='([^']+)' reason='([^']+)'", badging))
    for feature in sorted(found - REQUIRED):
        print(f"::error::{argv[0]} requires {feature} ({reasons.get(feature, 'declared in a manifest')}), so Play hides the app without it")
    for feature in sorted(REQUIRED - found):
        print(f"::error::{argv[0]} no longer requires {feature}, so update the list in tools/check_required_features.py")
    print(f"{argv[0]} requires {', '.join(sorted(found))}")
    return 0 if found == REQUIRED else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

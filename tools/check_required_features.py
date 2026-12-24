#!/usr/bin/env python3
"""Fails when an APK requires another device feature than the app needs.

Google Play hides an app from every device that lacks a feature its manifest requires, declared or
implied by a permission or a screen orientation, and a library's manifest can add one. This compares
what `aapt2 dump badging` reads from the built APK with the list below. To let a device without a new
feature have the app, declare the feature with `android:required="false"` in
app/src/main/AndroidManifest.xml.

Usage: check_required_features.py <app.apk>
       check_required_features.py --self-test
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
# The badging lines of what Play filters on. The `-not-required` and `-implied-` lines name what is
# optional or repeat a feature line.
FILTER = re.compile(
    r"^\s*(uses-feature|uses-gl-es|uses-library|uses-native-library|uses-static-library|uses-configuration"
    r"|compatible-screens|supports-gl-texture):\s*(.*)$"
)


def aapt2():
    tools = os.path.join(os.environ["ANDROID_HOME"], "build-tools")
    newest = max(os.listdir(tools), key=lambda name: [int(part) for part in re.findall(r"\d+", name)])
    return os.path.join(tools, newest, "aapt2")


def problems(badging):
    """The features `badging` requires, and what is wrong with them."""
    found = set()
    for kind, value in (match.groups() for match in map(FILTER.match, badging.splitlines()) if match):
        name = re.match(r"(?:name=)?'([^']+)'", value)
        found.add(name.group(1) if kind == "uses-feature" and name else f"{kind} {value}")
    reasons = dict(re.findall(r"uses-implied-feature: name='([^']+)' reason='([^']+)'", badging))
    wrong = [
        f"requires {feature} ({reasons.get(feature, 'declared in a manifest')}), so Play hides the app without it"
        for feature in sorted(found - REQUIRED)
    ]
    wrong += [
        f"no longer requires {feature}, so update the list in tools/check_required_features.py"
        for feature in sorted(REQUIRED - found)
    ]
    return found, wrong


def self_test():
    ble = "  uses-feature: name='android.hardware.bluetooth_le'\n"
    good = (
        ble
        + "  uses-feature-not-required: name='android.hardware.location'\n"
        + "  uses-feature: name='android.hardware.faketouch'\n"
        + "  uses-implied-feature: name='android.hardware.faketouch' reason='default feature for all apps'\n"
        + "uses-library-not-required:'androidx.window.sidecar'\n"
        + "uses-native-library-not-required:'libOpenCL.so'\n"
        + "supports-screens: 'small' 'normal' 'large' 'xlarge'\n"
    )
    camera = (
        "  uses-feature: name='android.hardware.camera'\n"
        "  uses-implied-feature: name='android.hardware.camera' reason='requested android.permission.CAMERA permission'\n"
    )
    # The name, the badging, and what each problem must say, in order.
    cases = [
        ("the expected features", good, []),
        ("Bluetooth LE is gone", good.replace(ble, ""), ["no longer requires android.hardware.bluetooth_le"]),
        ("an implied feature names its reason", good + camera, ["android.permission.CAMERA"]),
        ("an OpenGL ES version", good + "  uses-gl-es: '0x30000'\n", ["uses-gl-es '0x30000'"]),
        ("a library", good + "uses-library:'org.example.maps'\n", ["uses-library 'org.example.maps'"]),
        ("a native library", good + "uses-native-library:'libOpenCL.so'\n", ["uses-native-library 'libOpenCL.so'"]),
        ("a static library", good + "uses-static-library: name='a' version='1'\n", ["uses-static-library"]),
        ("a keyboard", good + "uses-configuration: reqHardKeyboard='-1'\n", ["uses-configuration"]),
        ("a screen list", good + "compatible-screens:'400/480'\n", ["compatible-screens"]),
        ("a texture format", good + "supports-gl-texture:'GL_OES_texture'\n", ["supports-gl-texture"]),
    ]
    failed = []
    for name, badging, want in cases:
        wrong = problems(badging)[1]
        if len(wrong) != len(want) or any(part not in text for part, text in zip(want, wrong)):
            failed.append(name)
    for name in failed:
        print(f"self test case failed: {name}", file=sys.stderr)
    print(f"{len(cases)} self test cases, {len(failed)} failed")
    return 1 if failed else 0


def main(argv):
    if argv == ["--self-test"]:
        return self_test()
    if len(argv) != 1:
        print(__doc__.strip(), file=sys.stderr)
        return 2
    badging = subprocess.run([aapt2(), "dump", "badging", argv[0]], check=True, capture_output=True, text=True).stdout
    found, wrong = problems(badging)
    for problem in wrong:
        print(f"::error::{argv[0]} {problem}")
    print(f"{argv[0]} requires {', '.join(sorted(found))}")
    return 1 if wrong else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

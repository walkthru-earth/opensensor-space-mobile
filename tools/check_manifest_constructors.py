#!/usr/bin/env python3
"""Fails when R8 took away a class, or its constructor, that Android or a library makes from the manifest.

Android makes the application, its component factory, activities, services, receivers and providers by
name. Libraries do the same with the classes that `<meta-data>` names, the ComponentRegistrars of ML Kit,
the initializers of androidx.startup and the backends of datatransport. A constructor that nothing calls
in code is unused to R8, and the class then fails only at run time, often with no more than a log line. This
reads the manifest of the built APK with `aapt2` and its classes with `dexdump`.

Usage: check_manifest_constructors.py <app.apk>
       check_manifest_constructors.py --self-test
"""

import os
import re
import subprocess
import sys

COMPONENTS = {"application", "activity", "service", "receiver", "provider"}
ELEMENT = re.compile(r"^\s*E: (\S+) ")
ATTRIBUTE = re.compile(r'^\s*A: \S*?:(\w+)\(0x[0-9a-f]+\)="(.*?)"')
# A class in `<meta-data>` stands alone or behind a prefix, `backend:com.example.Factory`.
CLASS_NAME = re.compile(r"^(?:.*:)?((?:[A-Za-z_]\w*\.)+[A-Za-z_$][\w$]*)$")
# The values that mark a `<meta-data>` name as a class. Any other name that is a class of the APK counts too.
MARKERS = {"com.google.firebase.components.ComponentRegistrar", "androidx.startup"}


def tool(name):
    tools = os.path.join(os.environ["ANDROID_HOME"], "build-tools")
    newest = max(os.listdir(tools), key=lambda folder: [int(part) for part in re.findall(r"\d+", folder)])
    return os.path.join(tools, newest, name)


def manifest_classes(xmltree):
    """The class names of the manifest, those that must be in the APK and those that may be a plain key."""
    elements = []
    for line in xmltree.splitlines():
        if element := ELEMENT.match(line):
            elements.append((element.group(1), {}))
        elif elements and (attribute := ATTRIBUTE.match(line)):
            elements[-1][1][attribute.group(1)] = attribute.group(2)
    must, may = set(), set()
    for kind, values in elements:
        name = values.get("name", "")
        if kind in COMPONENTS:
            must.update(value for value in (name, values.get("appComponentFactory")) if value)
        elif kind == "meta-data" and (match := CLASS_NAME.match(name)):
            (must if values.get("value") in MARKERS else may).add(match.group(1))
    return must, may - must


def dex_classes(lines):
    """Every class of a `dexdump` listing with whether it has a constructor without arguments."""
    classes, current, method = {}, None, ""
    for line in lines:
        text = line.strip()
        if text.startswith("Class descriptor"):
            current = text.split("'")[1][1:-1].replace("/", ".")
            classes[current] = False
        elif text.startswith("name "):
            method = text.split("'")[1]
        elif text.startswith("type ") and method == "<init>" and text.endswith("'()V'"):
            classes[current] = True
    return classes


def problems(xmltree, listing):
    """The manifest classes that were checked, and what is wrong with them."""
    must, may = manifest_classes(xmltree)
    classes = dex_classes(listing)
    checked = sorted(must | {name for name in may if name in classes})
    wrong = [
        f"names {name} in its manifest but has no such class" if name not in classes
        else f"names {name} in its manifest, whose constructor without arguments R8 removed, see app/src/main/keepRules"
        for name in checked
        if not classes.get(name)
    ]
    return checked, wrong


def self_test():
    def element(kind, **values):
        return f"  E: {kind} (line=1)\n" + "".join(
            f'    A: http://schemas.android.com/apk/res/android:{key}(0x01010003)="{value}" (Raw: "{value}")\n' for key, value in values.items()
        )

    def listing(*classes):
        out = []
        for name, signature in classes:
            out += ["Class #0            -", f"  Class descriptor  : 'L{name.replace('.', '/')};'", "  Direct methods    -"]
            if signature:
                out += [f"    #0              : (in L{name};)", "      name          : '<init>'", f"      type          : '{signature}'"]
            out += ["  Virtual methods   -", "      name          : 'run'", "      type          : '()V'"]
        return out

    registrar = "com.google.firebase.components.ComponentRegistrar"
    tree = (
        element("application", name="a.App", appComponentFactory="a.Factory")
        + element("service", name="a.Discovery")
        + element("meta-data", name="com.google.firebase.components:a.Registrar", value=registrar)
        + element("meta-data", name="a.Start", value="androidx.startup")
        + element("meta-data", name="backend:a.Backend", value="cct")
        + element("meta-data", name="android.support.FILE_PROVIDER_PATHS")
        + element("action", name="android.intent.action.MAIN")
    )
    names = ["a.App", "a.Backend", "a.Discovery", "a.Factory", "a.Registrar", "a.Start"]

    def built(**changed):
        found = {name: "()V" for name in names} | {"a." + name: signature for name, signature in changed.items()}
        return listing(*((name, signature) for name, signature in found.items() if signature != "gone"))

    # The name, the class listing, and the class each problem must name, in order.
    cases = [
        ("every constructor is there", built(), []),
        ("a registrar lost its constructor", built(Registrar=None), ["a.Registrar"]),
        ("only a constructor with arguments", built(Start="(I)V"), ["a.Start"]),
        ("a backend behind a prefix", built(Backend=None), ["a.Backend"]),
        ("a component factory", built(Factory=None), ["a.Factory"]),
        ("classes that are gone", built(App="gone", Registrar="gone"), ["a.App", "a.Registrar"]),
        ("a plain key is no class", built(Backend="gone"), []),
    ]
    failed = []
    for name, dex, want in cases:
        wrong = problems(tree, dex)[1]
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
    apk = argv[0]
    xmltree = subprocess.run(
        [tool("aapt2"), "dump", "xmltree", "--file", "AndroidManifest.xml", apk], check=True, capture_output=True, text=True
    ).stdout
    with subprocess.Popen([tool("dexdump"), apk], stdout=subprocess.PIPE, text=True, errors="replace") as dump:
        checked, wrong = problems(xmltree, dump.stdout)
    if dump.returncode:
        raise SystemExit(f"::error::dexdump could not read {apk}")
    if not checked:
        raise SystemExit(f"::error::{apk} has no class in its manifest, so this check no longer reads it")
    for problem in wrong:
        print(f"::error::{apk} {problem}")
    print(f"{apk} names {len(checked)} classes in its manifest, {len(wrong)} of them cannot be made")
    return 1 if wrong else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

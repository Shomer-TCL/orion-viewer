#!/usr/bin/env bash
set -euo pipefail
mapfile -t devices < <(adb devices | awk '$2=="device" {print $1}')
if [[ ${#devices[@]} -ne 1 || ! ${devices[0]:-} =~ ^emulator-[0-9]+$ ]]; then
  printf '%s\n' 'Expected exactly one disposable emulator' >&2
  exit 1
fi
[[ "$(adb -s "${devices[0]}" shell getprop ro.build.version.sdk | tr -d '\r')" == 30 ]]
test ! -e orion-viewer/signing.gradle
# The distributed APK remains ARM-only. Enable x86_64 in this disposable
# test checkout at all three ABI selection points, failing if inputs drift.
python3 - <<'PY'
from pathlib import Path
for name, old, new in (
    ('orion-viewer/build.gradle', 'include "armeabi-v7a", "arm64-v8a"', 'include "x86_64"'),
    ('nativeLibs/mupdfModule/build.gradle', "abiFilters 'armeabi-v7a', 'arm64-v8a'", "abiFilters 'x86_64'"),
    ('nativeLibs/djvuModule/build.gradle', "abiFilters 'armeabi-v7a', 'arm64-v8a'", "abiFilters 'x86_64'"),
):
    path = Path(name)
    content = path.read_text()
    if content.count(old) != 1:
        raise SystemExit(f'Unexpected ABI selection in {name}')
    path.write_text(content.replace(old, new))
PY
test_pkg=universe.constellation.orion.viewer.test
classes="$test_pkg.RotationTest,$test_pkg.LongFileNameTest"
bash ./gradlew --no-daemon :orion-viewer:testDebugUnitTest :orion-viewer:connectedDebugAndroidTest \
  -Porion.CIBuild=true -Pandroid.injected.build.abi=x86_64 \
  "-Pandroid.testInstrumentationRunnerArguments.class=$classes"
# A successful Gradle exit without exercising both selected test classes is
# not an end-to-end pass.
python3 - <<'PY'
from pathlib import Path
from xml.etree import ElementTree
root = Path("orion-viewer/build/outputs/androidTest-results")
expected = {"RotationTest", "LongFileNameTest"}
actual = set()
for path in root.rglob("TEST-*.xml"):
    for case in ElementTree.parse(path).iter("testcase"):
        if not any(case.find(tag) is not None for tag in ("error", "failure", "skipped")):
            actual.add(case.get("classname", "").split(".")[-1])
if not expected <= actual:
    raise SystemExit(f"Missing passing emulator tests: {sorted(expected - actual)}")
print("Orion emulator: verified document open, rotation and long-name persistence")
PY

#!/usr/bin/env bash
set -euo pipefail
mapfile -t devices < <(adb devices | awk '$2=="device" {print $1}')
if [[ ${#devices[@]} -ne 1 || ! ${devices[0]:-} =~ ^emulator-[0-9]+$ ]]; then
  printf '%s\n' 'Expected exactly one disposable emulator' >&2
  exit 1
fi
[[ "$(adb -s "${devices[0]}" shell getprop ro.build.version.sdk | tr -d '\r')" == 30 ]]
test ! -e orion-viewer/signing.gradle
if [[ $# == 1 ]]; then
  # Both groups run on independent clean emulators using the same verified app, test APK and PDF fixtures.
  case "$1" in
    rotation) class=RotationTest; expected=1 ;;
    long-name) class=LongFileNameTest; expected=2 ;;
    *) echo "Unknown Orion test group: $1" >&2; exit 2 ;;
  esac
  shopt -s nullglob
  app=(orion-viewer/build/outputs/apk/debug/*.apk)
  tests=(orion-viewer/build/outputs/apk/androidTest/debug/*.apk)
  (( ${#app[@]} == 1 && ${#tests[@]} == 1 ))
  adb_cmd=(adb -s "${devices[0]}")
  "${adb_cmd[@]}" install -t "${app[0]}"
  "${adb_cmd[@]}" install -t "${tests[0]}"
  "${adb_cmd[@]}" shell mkdir -p /sdcard/Download/orion/failures
  "${adb_cmd[@]}" push --sync orion-viewer/src/androidTest/assets/. /sdcard/Download/orion
  mkdir -p orion-ci-out
  trap '"${adb_cmd[@]}" pull /sdcard/Download/orion/failures/. orion-ci-out/ >/dev/null 2>&1 || true' EXIT
  timeout 420 "${adb_cmd[@]}" shell am instrument -w -r -e class "universe.constellation.orion.viewer.test.$class" \
    com.shomer.pdfreader.test/universe.constellation.orion.viewer.test.framework.Runner | tee orion-ci-out/instrumentation.txt
  grep -Eq "^OK \($expected tests?\)[[:space:]]*$" orion-ci-out/instrumentation.txt
  grep -Eq '^INSTRUMENTATION_CODE: -1[[:space:]]*$' orion-ci-out/instrumentation.txt
  if grep -Eq '^INSTRUMENTATION_STATUS_CODE: -[1-4][[:space:]]*$' orion-ci-out/instrumentation.txt; then
    echo "Failed, ignored or skipped instrumented test" >&2
    exit 1
  fi
  [[ "$(grep -Ec '^INSTRUMENTATION_STATUS_CODE: 0[[:space:]]*$' orion-ci-out/instrumentation.txt)" == "$expected" ]]
  case "$1" in
    rotation) grep -Fq 'INSTRUMENTATION_STATUS: test=testRotation' orion-ci-out/instrumentation.txt ;;
    long-name)
      grep -Fq 'INSTRUMENTATION_STATUS: test=parametersOfBookWithLongNameAreSavedAndRestored' orion-ci-out/instrumentation.txt
      grep -Fq 'INSTRUMENTATION_STATUS: test=tempCopyOfDocumentWithLongTitleIsCreatedAndFound' orion-ci-out/instrumentation.txt ;;
  esac
  exit 0
fi
# The distributed APK remains ARM-only. Enable x86_64 in this disposable
# test checkout at all three ABI selection points, failing if inputs drift.
python3 - <<'PY'
from pathlib import Path
for name, old, new in (
    ('orion-viewer/build.gradle', 'include "armeabi-v7a"', 'include "x86_64"'),
    ('nativeLibs/mupdfModule/build.gradle', "abiFilters 'armeabi-v7a'", "abiFilters 'x86_64'"),
    ('nativeLibs/djvuModule/build.gradle', "abiFilters 'armeabi-v7a'", "abiFilters 'x86_64'"),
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

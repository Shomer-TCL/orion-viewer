#!/usr/bin/env bash
set -euo pipefail
test ! -e orion-viewer/signing.gradle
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
bash .github/scripts/gradle-retry.sh --no-daemon -I .github/scripts/orion-export.init.gradle \
  :orion-viewer:testDebugUnitTest :orion-viewer:assembleDebug :orion-viewer:assembleDebugAndroidTest \
  :orion-viewer:exportShomerCiApks -Porion.CIBuild=true -Pandroid.injected.build.abi=x86_64

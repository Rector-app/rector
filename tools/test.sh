#!/usr/bin/env bash
# Rector's automatic tests: mod/java in a simulated Android (tests/), the agenda script (tests/js, with deno).
# tools/bundle.sh runs this before every build. Report: tests/build/reports/tests/
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2"
[ -f tests/local.properties ] || echo "sdk.dir=${ANDROID_HOME:-$HOME/Android/Sdk}" > tests/local.properties
for f in mod/*.js; do deno check --no-config "$f" >/dev/null 2>&1 || { echo "test.sh: $f has a syntax error"; deno check --no-config "$f"; exit 1; }; done
deno test --quiet --no-config --allow-read tests/js/
[ ! -f tools/test_devices.py ] || python3 -I tools/test_devices.py 2>&1 | tail -1 | grep -qx OK || { python3 -I tools/test_devices.py; exit 1; }
# (Robolectric doesn't know the newest Java yet)
J17=/usr/lib/jvm/java-17-openjdk; [ ! -d $J17 ] || export JAVA_HOME=$J17
nice -n 19 patcher/gradlew -q -p tests --max-workers=2 testDebugUnitTest
python3 -I - <<'PY'
import glob, xml.etree.ElementTree as E
n = [E.parse(f).getroot() for f in glob.glob("tests/build/test-results/testDebugUnitTest/*.xml")]
total = sum(int(x.get("tests")) for x in n)
assert total > 0, "no tests ran"
print(f"tests ok: {total} for the app, plus the agenda script")
PY

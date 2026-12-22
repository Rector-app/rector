#!/usr/bin/env bash
# Is a downloaded RectorPatcher.apk really made from this source? Builds the patcher and compares every file in it:
#   tools/compare.sh <RectorPatcher.apk>
# Only the signature (META-INF, the signing block) differs: the key for that is the maker's and stays secret.
# Check out the tag of the version you downloaded first. Needs what tools/bundle.sh needs (see BRONCODE.md).
set -euo pipefail
[ -f "${1:-}" ] || { sed -n '2,5p' "$0"; exit 2; }
apk=$(realpath "$1")
cd "$(dirname "$0")/.."
bash tools/bundle.sh
(cd patcher && ./gradlew -q :app:assembleRelease)
python3 -I - "$apk" patcher/app/build/outputs/apk/release/app-release.apk <<'PY'
import io, sys, zipfile
def files(data, pre=""):
    z, out = zipfile.ZipFile(data), {}
    for n in z.namelist():
        b = z.read(n)
        if n.startswith("META-INF/"): continue
        out[pre + n] = b
        if n == "assets/bundle.zip": out.update(files(io.BytesIO(b), n + " > "))     # (say which file in it differs)
    return out
a, b = files(sys.argv[1]), files(sys.argv[2])
bad = [n for n in sorted(a.keys() | b.keys()) if a.get(n) != b.get(n)]
for n in bad: print("different:" if n in a and n in b else "only in the download:" if n in a else "only in the build:", n)
print(f"{len(a) - sum(n in a for n in bad)} of {len(a)} files are the same")
sys.exit(1 if bad else 0)
PY

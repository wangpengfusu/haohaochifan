#!/usr/bin/env bash
# Run the local regression gates and package one frozen Android preview.
set -euo pipefail
umask 077

usage() {
  printf '%s\n' 'Usage: CHOMPASS_WORKSPACE=/path/to/workspace package_debug_preview.sh FULL_SHA EMPTY_OUTPUT_DIR'
  printf '%s\n' 'Optional absolute tool paths: CHOMPASS_TSC, CHOMPASS_SCHEMA_PYTHON'
}

fail() {
  printf 'Preview packaging: %s\n' "$*" >&2
  exit 1
}

if [[ $# -eq 1 && ( "$1" == "--help" || "$1" == "-h" ) ]]; then
  usage
  exit 0
fi
if [[ $# -ne 2 ]]; then
  usage >&2
  exit 2
fi

source_sha=$1
[[ "$source_sha" =~ ^[0-9a-f]{40}$ ]] || fail "Expected the full 40-character Git commit SHA."
[[ -n "$2" ]] || fail "An output directory is required."

# A launch agent may start without Homebrew or the local Node installation on PATH.
export PATH="/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin:$PATH"
script_dir=$(cd "$(dirname "$0")" && pwd -P)
repo=$(git -C "$script_dir" rev-parse --show-toplevel)
repo=$(cd "$repo" && pwd -P)

require_frozen_source() {
  [[ "$(git -C "$repo" rev-parse HEAD)" == "$source_sha" ]] ||
    fail "HEAD does not match the frozen commit $source_sha."
  local worktree_status
  worktree_status=$(git -C "$repo" status --porcelain=v1 --untracked-files=all --ignore-submodules=none)
  [[ -z "$worktree_status" ]] || fail "The packaging worktree has local changes."
}

require_frozen_source
[[ -n "${CHOMPASS_WORKSPACE:-}" ]] || fail "Set CHOMPASS_WORKSPACE to the local Chompass workspace."
tools_dir="$(cd "$CHOMPASS_WORKSPACE" && pwd -P)/.chompass-tools"
output=$(python3 -c 'import sys; from pathlib import Path; print(Path(sys.argv[1]).resolve())' "$2")
case "$output" in
  "$repo"|"$repo"/*) fail "Choose an output directory outside the packaging worktree." ;;
esac
mkdir -p "$output"
[[ -z "$(ls -A "$output")" ]] || fail "Choose an empty output directory for this attempt."
logs="$output/logs"
mkdir "$logs"

cd "$repo"
# Gradle loads these local properties during configuration. Preview worktrees
# use the SDK environment, and should never run with development credentials.
for properties in android/secrets.properties android/local.properties android/keystore.properties; do
  [[ ! -e "$properties" && ! -L "$properties" ]] ||
    fail "Use a dedicated checkout without $properties for preview packaging."
done

export JAVA_HOME
JAVA_HOME=$(/usr/libexec/java_home -v 25)
export JAVA_TOOL_OPTIONS=-Duser.timezone=UTC
export TZ=UTC
export ANDROID_HOME="$tools_dir/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_USER_HOME="$HOME/.android"
export GRADLE_USER_HOME="$tools_dir/gradle-user"
[[ -f "$ANDROID_USER_HOME/debug.keystore" ]] || fail "The existing local Android debug keystore is required."

gradle="$tools_dir/gradle-9.4.1/bin/gradle"
build_tools="$ANDROID_HOME/build-tools/36.0.0"
for program in "$gradle" "$build_tools/apksigner" "$build_tools/aapt" "$build_tools/zipalign"; do
  [[ -x "$program" ]] || fail "Missing executable $program."
done

tsc="${CHOMPASS_TSC:-$tools_dir/preview-devtools/node_modules/.bin/tsc}"
if [[ -z "${CHOMPASS_TSC:-}" && ! -x "$tsc" ]]; then
  tsc="$repo/web/node_modules/.bin/tsc"
fi
[[ -x "$tsc" ]] || fail "Install the local TypeScript CLI or set CHOMPASS_TSC."
schema_python="${CHOMPASS_SCHEMA_PYTHON:-$tools_dir/schema-python/bin/python}"
if [[ -z "${CHOMPASS_SCHEMA_PYTHON:-}" && ! -x "$schema_python" ]]; then
  schema_python=$(command -v python3)
fi
"$schema_python" -B -c 'import jsonschema' > "$logs/schema-python.log" 2>&1 ||
  fail "Install scripts/requirements.txt in schema-python or set CHOMPASS_SCHEMA_PYTHON. See $logs/schema-python.log."

run_check() {
  local label=$1
  shift
  printf 'Running %s\n' "$label"
  if "$@" > "$logs/$label.log" 2>&1; then
    return 0
  else
    local result=$?
    printf '%s failed (%s). See %s\n' "$label" "$result" "$logs/$label.log" >&2
    exit "$result"
  fi
}

git ls-files -z | xargs -0 shasum -a 256 > "$output/source-files.sha256"
printf '%s\n' "$source_sha" > "$output/source-commit.txt"

run_check web-tests npm test --prefix web
run_check web-typecheck "$tsc" --checkJs --noEmit -p web/tsconfig.json
for checker in check_brand_tokens check_parity_matrix check_locales_contract check_hardcoded_strings; do
  run_check "$checker" python3 -B "scripts/$checker.py"
done
run_check check_android_strings python3 -B scripts/check_android_strings.py --strict-compact
run_check validate_parity_contracts "$schema_python" -B scripts/validate_parity_contracts.py
run_check health-bridge-tests python3 -B -m unittest discover -s tools/health-bridge -p 'test*.py'
export NODE_PATH="${NODE_PATH:-$tools_dir/preview-devtools/node_modules}"
run_check offline-manifest node web/offline-manifest.mjs --check
run_check browser-data-offline node tools/ui-tests/data-offline-browser.mjs
run_check browser-memory node tools/ui-tests/coach-memory-graph-browser.mjs
run_check browser-tests node tools/ui-tests/coach-photo-browser.mjs
# Full history gives each fast-forward a strictly larger code, including same-day builds.
[[ "$(git --no-pager rev-parse --is-shallow-repository)" == false ]] || fail "Preview builds need full Git history."
preview_code=$((1000000 + $(git --no-pager rev-list --count HEAD)))
preview_property="-PpreviewVersionCode=$preview_code"
run_check android-lint "$gradle" "$preview_property" --project-dir android --offline --no-daemon :app:lintDebug
run_check android-tests "$gradle" "$preview_property" --project-dir android --offline --no-daemon :app:testDebugUnitTest --rerun
grep -qx '> Task :app:testDebugUnitTest' "$logs/android-tests.log" ||
  fail "The Android test task did not run. See $logs/android-tests.log."
require_frozen_source

run_check android-build "$gradle" "$preview_property" --project-dir android --offline --no-daemon :app:assembleDebug
build_config=android/app/build/generated/source/buildConfig/debug/app/chompass/BuildConfig.java
for key in GEMINI_API_KEY JEV_API_KEY; do
  grep -Eq "[[:space:]]$key[[:space:]]*=[[:space:]]*\"\"[[:space:]]*;" "$build_config" ||
    fail "Generated BuildConfig does not prove that $key is empty."
done

apk="$repo/android/app/build/outputs/apk/debug/app-universal-debug.apk"
[[ -s "$apk" ]] || fail "Gradle did not produce the universal debug APK."

# Stage the release assets in the same filesystem. A summary is added only
# after the APK and checksum can both be consumed.
staging=$(mktemp -d "$output/.assets.XXXXXX")
apk_name="haohaochifan-android-preview.apk"
cleanup() {
  rm -f "$staging/$apk_name" "$staging/SHA256SUMS" "$staging/summary.json"
  rmdir "$staging"
}
trap cleanup EXIT
cp "$apk" "$staging/$apk_name"
run_check apk-signature "$build_tools/apksigner" verify --verbose --print-certs "$staging/$apk_name"
run_check apk-badging "$build_tools/aapt" dump badging "$staging/$apk_name"
run_check apk-alignment "$build_tools/zipalign" -c -P 16 -v 4 "$staging/$apk_name"
run_check apk-metadata "$schema_python" -B - "$source_sha" "$staging" "$logs" "$apk_name" "$preview_code" <<'PY'
import hashlib
import json
import re
import sys
import xml.etree.ElementTree as ET
import zipfile
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo

sha, staging_path, logs_path, apk_name, preview_code = sys.argv[1:]
staging = Path(staging_path)
logs = Path(logs_path)
apk = staging / apk_name
required_cert = "2c46c2629433989cd390bbc24c4ac0e42ecf814c9a0b80797a02c7e4e8ca9702"
required_abis = ["arm64-v8a", "armeabi-v7a", "x86", "x86_64"]


def require(condition, message):
    if not condition:
        raise SystemExit(message)


signature = (logs / "apk-signature.log").read_text()
certs = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([a-f0-9]+)$", signature, re.M)
require(certs == [required_cert], "Unexpected Android debug signing certificate.")
require("Verified using v2 scheme (APK Signature Scheme v2): true" in signature, "APK v2 signature is missing.")

badging = (logs / "apk-badging.log").read_text()
package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.M)
min_sdk = re.search(r"^sdkVersion:'(\d+)'", badging, re.M)
require(package and package[1] == "app.chompass.debug" and package[3].endswith("-debug"), "Unexpected debug APK package.")
require(package[2] == preview_code, "Preview version code mismatch.")
require(min_sdk is not None, "APK minimum SDK is missing.")

with zipfile.ZipFile(apk) as archive:
    require(archive.testzip() is None, "APK ZIP integrity check failed.")
    abis = sorted({name.split("/")[1] for name in archive.namelist() if name.startswith("lib/") and name.endswith(".so")})
require(abis == required_abis, f"Expected all four Android ABIs. Found {abis}.")

suites = [ET.parse(path).getroot() for path in Path("android/app/build/test-results/testDebugUnitTest").glob("TEST-*.xml")]
counts = {field: sum(int(suite.get(field, "0")) for suite in suites) for field in ("tests", "failures", "errors", "skipped")}
require(counts["tests"] > 0 and counts["failures"] == counts["errors"] == counts["skipped"] == 0, f"Unexpected Android JVM test results: {counts}.")

with zipfile.ZipFile(logs / "android-junit.zip", "x", zipfile.ZIP_DEFLATED) as archive:
    for path in sorted(Path("android/app/build/test-results/testDebugUnitTest").glob("TEST-*.xml")):
        archive.write(path, path.name)

digest = hashlib.sha256()
with apk.open("rb") as data:
    for chunk in iter(lambda: data.read(1024 * 1024), b""):
        digest.update(chunk)

sha256 = digest.hexdigest()
(staging / "SHA256SUMS").write_text(f"{sha256}  {apk_name}\n")
summary = {
    "status": "passed",
    "source_sha": sha,
    "completed_at": datetime.now(ZoneInfo("Asia/Shanghai")).isoformat(timespec="seconds"),
    "tracked_files": len((logs.parent / "source-files.sha256").read_text().splitlines()),
    "apk": apk_name,
    "sha256": sha256,
    "size_bytes": apk.stat().st_size,
    "certificate_sha256": certs[0],
    "package_name": package[1],
    "version_code": int(package[2]),
    "version_name": package[3],
    "min_sdk": int(min_sdk[1]),
    "abis": abis,
    "zip_crc": "passed",
    "zip_alignment_16_kib": "passed",
    "signature_v2": "passed",
    "debug_build_config_api_keys_empty": True,
    "android_lint": "passed",
    "android_jvm": {"suites": len(suites), "timezone": "UTC", **counts},
    "web_tests": "passed",
    "typescript": "passed",
    "browser_e2e": "passed",
    "health_bridge": "passed",
    "static_checks": "passed",
}
(staging / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
PY

run_check source-post-build-check shasum -a 256 -c "$output/source-files.sha256"
require_frozen_source
(cd "$staging" && run_check checksums shasum -a 256 -c SHA256SUMS)
mv "$staging/$apk_name" "$staging/SHA256SUMS" "$output/"
mv "$staging/summary.json" "$output/summary.json"
printf 'Preview ready: %s\n' "$output/$apk_name"

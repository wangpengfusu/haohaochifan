#!/usr/bin/env python3
"""Run repository checks and record source identity, tools, logs and outcomes."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
from datetime import datetime
from zoneinfo import ZoneInfo

ROOT = Path(__file__).resolve().parents[1]


def git(*args):
    return subprocess.check_output(["git", "--no-pager", *args], cwd=ROOT).decode().strip()


def fingerprint():
    paths = subprocess.check_output(
        ["git", "--no-pager", "ls-files", "-z", "--cached", "--others", "--exclude-standard"], cwd=ROOT,
    ).split(b"\0")
    digest = hashlib.sha256()
    for raw in sorted(set(paths) - {b""}):
        path = ROOT / os.fsdecode(raw)
        digest.update(raw + b"\0")
        if path.is_symlink():
            digest.update(b"link\0" + os.fsencode(os.readlink(path)))
        elif path.is_file():
            digest.update(b"executable\0" if path.stat().st_mode & 0o111 else b"file\0")
            digest.update(path.read_bytes())
        else:
            digest.update(b"missing")
        digest.update(b"\0")
    return digest.hexdigest()


def tool(explicit, candidates, fallback):
    if explicit:
        return explicit
    return next((str(path) for path in candidates if path.is_file()), shutil.which(fallback) or fallback)


def collect_android_results(output):
    directory = ROOT / "android/app/build/test-results/testDebugUnitTest"
    classes = {}
    fields = ("tests", "failures", "errors", "skipped")
    for path in sorted(directory.glob("TEST-*.xml")):
        suite = ET.parse(path).getroot()
        classes[path.stem] = {field: int(suite.attrib[field]) for field in fields}
    totals = {field: sum(row[field] for row in classes.values()) for field in fields}
    (output / "tests.json").write_text(json.dumps({"totals": totals, "classes": classes}, indent=2) + "\n")
    if totals["tests"] == totals["skipped"] or totals["failures"] or totals["errors"]:
        raise ValueError(f"Expected passing JVM tests, got {totals}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("profile", choices=("core", "browser", "android", "package"))
    parser.add_argument("--output", type=Path, help="Empty report directory outside this repository")
    parser.add_argument("--workspace", type=Path, default=os.environ.get("CHOMPASS_WORKSPACE"))
    parser.add_argument("--source-sha", help="Frozen commit for the existing package workflow")
    parser.add_argument("--android-filter", action="append", default=[], help="Gradle --tests pattern")
    parser.add_argument("--android-variants", action="store_true", help="Also compile release and debug2 in sequence")
    parser.add_argument("--storage-benchmark", action="store_true", help="Also benchmark browser storage at three sizes")
    args = parser.parse_args()
    if args.android_variants and args.profile != "android":
        parser.error("--android-variants requires the android profile")
    if args.storage_benchmark and args.profile != "browser":
        parser.error("--storage-benchmark requires the browser profile")
    output = args.output.resolve() if args.output else Path(tempfile.mkdtemp(prefix="hhf-verify-"))
    if output == ROOT or ROOT in output.parents:
        parser.error("Choose a report directory outside the source repository")
    output.mkdir(parents=True, exist_ok=True)
    if any(output.iterdir()):
        parser.error("Choose an empty report directory")
    workspace = args.workspace.resolve() if args.workspace else ROOT.parents[2]
    tools = workspace / ".chompass-tools"
    tsc = tool(os.environ.get("CHOMPASS_TSC"), [
        ROOT / "web/node_modules/.bin/tsc", tools / "preview-devtools/node_modules/.bin/tsc",
    ], "tsc")
    schema_python = tool(os.environ.get("CHOMPASS_SCHEMA_PYTHON"), [
        Path.home() / ".basic-memory/tools/basic-memory/bin/python",
    ], "python3")
    gradle = tool(os.environ.get("CHOMPASS_GRADLE"), [tools / "gradle-9.4.1/bin/gradle"], "gradle")
    env = dict(os.environ, TZ="UTC", JAVA_TOOL_OPTIONS="-Duser.timezone=UTC")
    node_modules = tools / "preview-devtools/node_modules"
    if node_modules.is_dir():
        env.setdefault("NODE_PATH", str(node_modules))
    if (tools / "android-sdk").is_dir():
        env.setdefault("ANDROID_HOME", str(tools / "android-sdk"))
        env.setdefault("ANDROID_SDK_ROOT", env["ANDROID_HOME"])
        env.setdefault("GRADLE_USER_HOME", str(tools / "gradle-user"))
    java_homes = sorted((Path.home() / "Library/Java/JavaVirtualMachines").glob("openjdk-25*/Contents/Home"))
    if java_homes:
        env.setdefault("JAVA_HOME", str(java_homes[0]))

    source = git("rev-parse", "HEAD")
    before = fingerprint()
    report = {
        "profile": args.profile, "sourceSha": source, "worktreeFingerprint": before,
        "worktreeDirty": bool(git("status", "--porcelain=v1")),
        "startedAt": datetime.now(ZoneInfo("Asia/Shanghai")).isoformat(timespec="seconds"),
        "tools": {}, "steps": [],
    }
    versions = {"python": [sys.executable, "--version"], "node": ["node", "--version"]}
    if args.profile == "core":
        versions["typescript"] = [tsc, "--version"]
        versions["schemaPython"] = [schema_python, "--version"]
        versions["schemaPackages"] = [schema_python, "-c",
            "from importlib.metadata import version; from pathlib import Path; "
            "print({name:version(name) for line in Path('scripts/requirements.txt').read_text().splitlines() "
            "if (name:=line.split('==')[0])})"]
    if args.profile in ("android", "package"):
        versions["java"] = [str(Path(env.get("JAVA_HOME", "/usr")) / "bin/java"), "-version"]
        versions["gradle"] = [gradle, "--version"]
    for name, command in versions.items():
        try:
            result = subprocess.run(command, cwd=ROOT, env=env, capture_output=True, text=True, timeout=15)
            report["tools"][name] = {"command": command, "exitCode": result.returncode,
                                     "version": (result.stdout + result.stderr).strip()}
        except (OSError, subprocess.TimeoutExpired) as error:
            report["tools"][name] = {"command": command, "error": str(error)}
    steps = []
    if args.profile == "core":
        steps = [
            ("web-tests", ["npm", "test", "--prefix", "web"]),
            ("coach-retrieval", ["node", "scripts/evaluate_retrieval.mjs"]),
            ("web-typecheck", [tsc, "--checkJs", "--noEmit", "-p", "web/tsconfig.json"]),
            ("web-strict", [tsc, "--strict", "--allowJs", "--checkJs", "--noEmit", "--target", "ES2022",
                            "--module", "ES2022", "web/app/src/data/queries/coach-history.js",
                            "web/app/src/domain/queries/training-day.js"]),
            ("offline-manifest", ["node", "web/offline-manifest.mjs", "--check"]),
            ("contracts", [schema_python, "-B", "scripts/validate_parity_contracts.py"]),
            ("health-bridge", [sys.executable, "-B", "-m", "unittest", "discover",
                               "-s", "tools/health-bridge", "-p", "test*.py"]),
        ]
        steps += [(name, [sys.executable, "-B", "scripts/" + name + ".py"]) for name in (
            "check_brand_tokens", "check_parity_matrix", "check_locales_contract", "check_hardcoded_strings",
        )]
        steps.append(("check_android_strings", [sys.executable, "-B", "scripts/check_android_strings.py", "--strict-compact"]))
    elif args.profile == "browser":
        steps = [(name, ["node", "tools/ui-tests/" + name + ".mjs"]) for name in (
            "data-offline-browser", "coach-memory-graph-browser", "coach-photo-browser", "release-browser",
        )]
        if args.storage_benchmark:
            steps.append(("storage-benchmark", ["node", "tools/ui-tests/storage-benchmark.mjs",
                                                "--output", str(output / "storage.json")]))
    elif args.profile == "android":
        base = [gradle, "--project-dir", "android", "--offline", "--no-daemon", "--no-parallel", "--max-workers=2"]
        command = base + [":app:testDebugUnitTest", "--rerun"]
        for pattern in args.android_filter:
            command += ["--tests", pattern]
        steps = [("android-jvm", command)]
        report["androidFilters"] = args.android_filter
        if args.android_variants:
            steps.append(("compile-release", base + [":app:compileReleaseKotlin"]))
            steps.append(("compile-debug2", base + [":app:compileDebug2Kotlin"]))
    else:
        if args.source_sha != source or report["worktreeDirty"]:
            parser.error("Package profile requires --source-sha matching a clean HEAD")
        env["CHOMPASS_WORKSPACE"] = str(workspace)
        steps = [("package", ["bash", "scripts/package_debug_preview.sh", source, str(output / "package")])]

    interrupted = False
    for name, command in steps:
        print("Running " + name, flush=True)
        started = time.monotonic()
        path = output / (name + ".log")
        try:
            with path.open("w") as log:
                result = subprocess.run(command, cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT)
            code = result.returncode
            if name == "android-jvm" and code == 0:
                collect_android_results(output)
        except (OSError, ET.ParseError, ValueError, KeyError) as error:
            with path.open("a") as log:
                print(error, file=log)
            code = 127 if isinstance(error, OSError) else 1
        except KeyboardInterrupt:
            code = 130
            interrupted = True
        report["steps"].append({
            "name": name, "command": command, "status": "passed" if code == 0 else "failed",
            "exitCode": code, "durationSeconds": round(time.monotonic() - started, 3), "log": str(path),
        })
        print(report["steps"][-1]["status"] + " " + name, flush=True)
        if interrupted:
            break
    executed = {step["name"] for step in report["steps"]}
    report["steps"] += [{"name": name, "command": command, "status": "skipped", "reason": "interrupted"}
                        for name, command in steps if name not in executed]
    after = fingerprint()
    report["worktreeFingerprintAfter"] = after
    report["sourceStable"] = before == after and source == git("rev-parse", "HEAD")
    report["status"] = "passed" if report["sourceStable"] and all(
        step["status"] == "passed" for step in report["steps"]
    ) else "failed"
    report["completedAt"] = datetime.now(ZoneInfo("Asia/Shanghai")).isoformat(timespec="seconds")
    (output / "summary.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    print(str(output / "summary.json"))
    return 0 if report["status"] == "passed" else 1


if __name__ == "__main__":
    raise SystemExit(main())

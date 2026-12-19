#!/usr/bin/env python3
"""Publish the CI summary and fail if a required test suite was empty or skipped."""

import hashlib
import json
import os
from pathlib import Path
import re

from verify import ROOT, collect_android_results, git


def main():
    output = ROOT / "android/build/ci"
    output.mkdir(parents=True, exist_ok=True)
    statuses = {name: os.environ[name] for name in ("SCORING_STATUS", "BUILD_STATUS", "LINT_STATUS")}
    passed = all(status == "success" for status in statuses.values())
    scoring_log = ROOT / "scoring.log"
    scoring = scoring_log.read_text() if scoring_log.exists() else ""
    count = re.search(r"^Ran (\d+) tests? in ", scoring, re.MULTILINE)
    scoring_tests = int(count[1]) if count else 0
    if not scoring_tests or scoring.rstrip().splitlines()[-1] != "OK":
        passed = False

    try:
        collect_android_results(output)
    except ValueError as error:
        # The collector saves per-suite counts before rejecting a failing or empty run.
        print(error)
        passed = False
    results = json.loads((output / "tests.json").read_text())
    totals = results["totals"]
    required = ("IngredientSelectionTest", "MealGraphTest", "CoachMemoryGraphTest", "FoodWriteRecoveryTest")
    missing = [name for name in required if not any(
        suite.endswith("." + name) and counts["tests"] > 0 for suite, counts in results["classes"].items()
    )]
    if missing:
        passed = False
    if totals["skipped"]:
        passed = False

    apk = ROOT / "android/app/build/outputs/apk/debug/app-universal-debug.apk"
    digest = None
    if apk.is_file() and apk.stat().st_size:
        with apk.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
    else:
        passed = False
    lines = [
        f"## Android 验收 · {'通过' if passed else '未通过'}",
        "",
        f"- 提交 `{git('rev-parse', 'HEAD')}`",
        f"- 中餐评分器单测 {scoring_tests} 项 · {statuses['SCORING_STATUS']}",
        f"- JVM 单测 {totals['tests']} 项，失败 {totals['failures']}，错误 {totals['errors']}，跳过 {totals['skipped']}",
        f"- 缺失的专项测试类 · {', '.join(missing) or '无'}",
        f"- 单测与调试构建 · {statuses['BUILD_STATUS']}",
        f"- Lint · {statuses['LINT_STATUS']}",
        f"- CI 通用调试包 SHA-256 `{digest or '未生成'}`",
        "- 真实模型、称重中餐盲测与真机体验须单独验收。",
        "",
    ]
    summary = "\n".join(lines)
    (output / "summary.md").write_text(summary)
    with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a") as stream:
        stream.write(summary)
    print(summary)
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())

"""Score matched Android runs against separately weighed served and consumed portions."""

import argparse
from collections import Counter
import hashlib
import json
import math
from pathlib import Path
from random import Random
from statistics import mean, quantiles

from parse import ParsedPrediction
from schema import GroundTruth
from score import score_sample

GROUPS = ("盖饭套餐", "家常混合菜", "汤面米粉", "中式早餐", "多人分餐")
TRACKS = {"photo": "served", "portion": "served", "text": "served", "confirmed": "consumed"}
FIELDS = ("calories", "protein_g", "carbs_g", "fat_g")
FAILURES = ("timeout", "parse_error", "pending", "abandoned", "missing")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def nutrients(record):
    values = {key: record[key] for key in FIELDS}
    require(all(type(x) in (int, float) and math.isfinite(x) and x >= 0 for x in values.values()),
            "营养值须为有限非负数")
    return values


def indexed(rows):
    result = {}
    for row in rows:
        key = row["id"]
        require(isinstance(key, str) and key.strip() and key not in result, f"重复或空编号 {key}")
        result[key] = row
    return result


def validate(samples):
    groups = {}
    for key, row in samples.items():
        require(row["group"] in GROUPS and row["split"] in ("dev", "blind", "demo"), key)
        require(row["cluster"].strip(), f"{key} 缺少菜谱或同锅组")
        split = groups.setdefault(row["cluster"], row["split"])
        require(split == row["split"], f"{key} 同源餐跨组泄漏")
        if split != "demo":
            require(row["source"].strip() and row["reviewer"].strip(), f"{key} 缺少称量来源或复核人")
        for stage in ("served", "consumed"):
            require(nutrients(row[stage])["calories"] > 0, f"{key} 参考热量应大于零")


def templates():
    for i, group in enumerate(GROUPS, start=1):
        for case in range(1, 21):
            key = f"CN-{i}-{case:02d}"
            sample = dict(id=key, group=group, split="dev" if case <= 4 else "blind",
                          cluster="", source="", reviewer="", description="", portion_answer="",
                          served=dict.fromkeys(FIELDS), consumed=dict.fromkeys(FIELDS))
            yield sample, dict(id=key, **dict.fromkeys(TRACKS, "missing"))


def write_templates(folder):
    folder.mkdir(parents=True, exist_ok=False)
    samples, predictions = zip(*templates())
    for name, rows in (("reference", samples), ("before", predictions), ("after", predictions)):
        with (folder / f"{name}.jsonl").open("x", encoding="utf-8") as output:
            for row in rows:
                print(json.dumps(row, ensure_ascii=False), file=output)


def paired_interval(changes):
    # Resample whole meals, keeping each old/new comparison together.
    rng = Random(202612)
    draws = [mean(rng.choices(changes, k=len(changes))) for _ in range(2000)]
    limits = quantiles(draws, n=40, method="inclusive")
    return [round(limits[j] * 100, 2) for j in (0, -1)]


def evaluate(row, run, track):
    payload = run.get(track, "missing")
    if isinstance(payload, str):
        require(payload in FAILURES, f"未知失败原因 {payload}")
        return {"hit": False, "failure": payload}
    reference = GroundTruth(**nutrients(row[TRACKS[track]]))
    prediction = ParsedPrediction(ok=True, **nutrients(payload))
    score = score_sample(row["id"], reference, prediction)
    return {"hit": score.within_20pct_calories, "error_kcal": prediction.calories - reference.calories,
            "abs_protein_g": score.mae_protein_g}


def summarize(results):
    failures = Counter(r["failure"] for r in results if "failure" in r)
    valid = [r for r in results if "failure" not in r]
    return {
        "n": len(results), "within_20pct": sum(r["hit"] for r in results), "failures": dict(failures),
        "failure_rate": sum(failures.values()) / len(results),
        "mae_kcal": mean(abs(r["error_kcal"]) for r in valid) if valid else None,
        "bias_kcal": mean(r["error_kcal"] for r in valid) if valid else None,
        "mae_protein_g": mean(r["abs_protein_g"] for r in valid) if valid else None,
    }


def compare(samples, before, after, split):
    chosen = {k: r for k, r in samples.items() if r["split"] == split}
    require(chosen, "所选分组无样本")
    # Allow dev work while blind labels remain sealed, but reject known cross-split leaks.
    validate(chosen)
    clusters = {row["cluster"] for row in chosen.values()}
    require(not any(row.get("cluster") in clusters for row in samples.values() if row["split"] != split),
            "同一菜谱或同锅餐跨组泄漏")
    require(not ((before.keys() | after.keys()) - samples.keys()), "预测包含陌生餐号")
    counts = Counter(row["group"] for row in chosen.values())
    if split == "blind":
        require(all(counts[g] == 16 for g in GROUPS), "盲测需要每类 16 份独立餐食")
        require(len(clusters) == len(chosen), "同一菜谱或同锅餐不能重复计入盲测")
    scores = {}
    for key, row in chosen.items():
        scores[key] = {
            version: {track: evaluate(row, runs.get(key, {}), track) for track in TRACKS}
            for version, runs in (("before", before), ("after", after))
        }
    report = {}
    for group in ("all", *counts):
        subset = [results for key, results in scores.items() if group == "all" or chosen[key]["group"] == group]
        report[group] = {
            version: {track: summarize([result[version][track] for result in subset]) for track in TRACKS}
            for version in ("before", "after")
        }
    paired = [r for r in scores.values()
              if all(run["confirmed"].get("failure") != "missing" for run in r.values())]
    changes = [r["after"]["confirmed"]["hit"] - r["before"]["confirmed"]["hit"] for r in paired]
    passed = report["all"]["after"]["confirmed"]["within_20pct"]
    complete = len(paired) == len(chosen)
    return {"split": split, "paired_meals": len(paired), "complete": complete,
            "wins": changes.count(1), "losses": changes.count(-1), "net": sum(changes),
            "net_percentage_points_ci95": paired_interval(changes) if split == "blind" and complete else None,
            "accuracy_gate": (complete and passed >= 60 and sum(changes) >= 4) if split == "blind" else None,
            "groups": report, "samples": scores}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("reference", "before", "after"):
        parser.add_argument(name, type=Path, nargs="?")
    parser.add_argument("--split", choices=["demo", "dev", "blind"])
    parser.add_argument("--init", type=Path, help="在新目录创建 20 份调试餐和 80 份盲测餐的空白表格")
    args = parser.parse_args()
    files = [args.reference, args.before, args.after]
    if args.init is not None:
        if args.split or any(files):
            parser.error("--init 只能单独使用")
        return write_templates(args.init)
    if not args.split or not all(files):
        parser.error("需要参考值、旧版和新版三份文件及 --split")
    payloads = [p.read_bytes() for p in files]
    rows = [indexed(json.loads(line) for line in data.splitlines() if line.strip()) for data in payloads]
    report = compare(*rows, args.split)
    report["sha256"] = {name: hashlib.sha256(data).hexdigest()
                        for name, data in zip(("reference", "before", "after"), payloads)}
    print(json.dumps(report, ensure_ascii=False, indent=2, allow_nan=False))


if __name__ == "__main__":
    main()

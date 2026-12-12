import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { activeMemories, formatMemoryRows, selectRelevantMemories } from "../web/app/src/lib/memory/core.js";

const raw = readFileSync(new URL("../testdata/parity/coach_memory/retrieval-evaluation.json", import.meta.url));
const fixture = JSON.parse(raw.toString("utf8"));

function measure(cases, select) {
  let hits = 0;
  let selected = 0;
  let expected = 0;
  let stale = 0;
  let promptBytes = 0;
  const durations = [];
  const mismatches = [];
  for (const sample of cases) {
    const now = sample.at ?? fixture.now;
    const state = { ...fixture.state, enabled: sample.enabled ?? fixture.state.enabled };
    const options = { maxEntries: sample.maxEntries ?? 6, maxCharacters: sample.maxCharacters ?? 2400 };
    const run = () => select(state, sample.query, now, options);
    const result = run();
    const ids = result.map(row => row.id);
    if (JSON.stringify(ids) !== JSON.stringify(sample.expectedIds)) mismatches.push(sample.id);
    hits += ids.filter(id => sample.expectedIds.includes(id)).length;
    selected += ids.length;
    expected += sample.expectedIds.length;
    stale += result.filter(row => row.paused || row.status !== "active" ||
      (row.until != null && row.until <= now) || !state.enabled).length;
    promptBytes += Buffer.byteLength(formatMemoryRows(result));
    for (let n = 0; n < 50; n++) {
      const start = performance.now();
      run();
      durations.push(performance.now() - start);
    }
  }
  durations.sort((a, b) => a - b);
  const percentile = p => durations[Math.ceil(p * durations.length) - 1];
  return {
    cases: cases.length, mismatches, hits, expected, selected, stale, promptBytes,
    missed: expected - hits, unexpected: selected - hits,
    recall: expected ? hits / expected : null, precision: selected ? hits / selected : null,
    p50Ms: percentile(0.5), p95Ms: percentile(0.95),
  };
}

const report = {
  fixtureSha256: createHash("sha256").update(raw).digest("hex"),
  node: process.version, platform: process.platform, arch: process.arch,
  scope: "Local source selection with synthetic memory, 50 warm runs per case",
};
for (const group of ["normal", "challenge"]) {
  const cases = fixture.cases.filter(sample => sample.class === group);
  if (!cases.length) throw new Error("Missing evaluation group " + group);
  const allActive = measure(cases, (state, _query, now) => activeMemories(state, now));
  const selective = measure(cases, selectRelevantMemories);
  report[group] = { allActive, selective };
  if (selective.mismatches.length || selective.stale) process.exitCode = 1;
}
console.log(JSON.stringify(report, null, 2));

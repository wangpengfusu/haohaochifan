import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { localIsoDate } from "../date.js";
import { evidenceWindow, summarizeEvidence, recentExchanges, textCost } from "../../features/coach/evidence.js";

const fixture = JSON.parse(readFileSync(new URL("../../../../../testdata/parity/coach_memory/evidence.json", import.meta.url)));

test("shared calendar windows use local midnight including DST changes", () => {
  const original = process.env.TZ;
  try {
    for (const { at, zone, query, window } of fixture.windows) {
      process.env.TZ = zone;
      assert.deepEqual(evidenceWindow(query, localIsoDate(new Date(at))), window);
    }
  } finally {
    if (original === undefined) delete process.env.TZ;
    else process.env.TZ = original;
  }
});

test("shared diary and training denominators distinguish missing, partial and zero", () => {
  for (const { days, expected } of fixture.cases) {
    const result = summarizeEvidence(evidenceWindow("本周", days.at(-1).date), days);
    for (const key of Object.keys(expected)) assert.equal(result[key], expected[key], key);
  }
});

test("history budget never includes an orphaned answer", () => {
  const pair = [{ role: "user", content: "晚饭" }, { role: "assistant", content: "建议" }];
  const history = [{ role: "assistant", content: "earlier" }, ...pair];
  assert.deepEqual(recentExchanges(history, textCost(pair)), pair);
  assert.deepEqual(recentExchanges(history, textCost(pair) - 1), []);
});

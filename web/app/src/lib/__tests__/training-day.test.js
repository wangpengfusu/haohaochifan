import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { trainingDay } from "../../domain/queries/training-day.js";

const fixture = JSON.parse(readFileSync(new URL("../../../../../testdata/parity/coach_memory/training-day.json", import.meta.url)));
test("shared prescriptions, cancellations, replacements and paused intervals", () => {
  for (const { date, through, done, scheduled, triggers } of fixture.cases) {
    const versions = fixture.versions.slice(0, through);
    const day = trainingDay(versions, date, done);
    assert.deepEqual(trainingDay(versions, date, done), day);
    assert.equal(day.prescription?.content ? Boolean(day.current) : null, scheduled, date);
    const ids = triggers.map(revision => date + ":" + revision);
    assert.deepEqual(day.sessions.map(task => task.id), ids);
    day.sessions.forEach((task, i) => {
      assert.equal(task.replacesSessionId, ids[i - 1] ?? null);
      assert.equal(task.cancelledAt !== null, task !== day.current);
    });
  }
});

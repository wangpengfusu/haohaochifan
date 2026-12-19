import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { feedbackByDate } from "../../features/fitness/history.js";
import { reviewSessions, trainingNote, weekStats } from "../../features/fitness/weekly-review.js";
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

test("weekly recap separates active days, check-ins and actual minutes", () => {
  const monday = "2026-12-14";
  const wednesday = "2026-12-16";
  const friday = "2026-12-18";
  const version = { revision: 1, validFrom: monday, validTo: null, source: "adopt",
    content: { trainingDays: [1, 3, 5], sessionMinutes: 40 } };
  const schedule = {
    versions: [version],
    completed: new Map([monday, friday].map(date => [date, { sessionId: date + ":1", planRevision: 1 }])),
    feedback: new Map([monday, friday].map(date => [date, { id: date + ":1", minutes: 40 }])),
  };
  schedule.feedback.set(wednesday, { id: wednesday + ":1", outcome: "部分完成", minutes: 15, fit: "太累" });
  const sessions = reviewSessions(schedule, monday, friday);
  const [title, message] = trainingNote(sessions, true, false);
  assert.equal(title, "这周练了 3 天，共 95 分钟");
  assert.match(message, /周三.*15 分钟/);
  const stats = weekStats(schedule, monday, friday, [{ date: monday }], [{ date: wednesday, status: "fasted" }], []);
  assert.deepEqual([stats.finished, stats.due, stats.feedback], [2, 3, 1]);
  assert.deepEqual(stats.foodDays, ["部分记录", "未知", "禁食", "未知", "未知"]);

  const early = reviewSessions(schedule, monday, wednesday);
  assert.equal(early[2].status, "待训练");
  assert.equal(trainingNote(early, true, false)[0], "这周练了 2 天，共 55 分钟");
  schedule.completed.set(monday, { planRevision: 1 });
  assert.equal(reviewSessions(schedule, monday, friday)[0].status, "完成");
  schedule.feedback.set(monday, { id: monday + ":2", minutes: 99 });
  const missing = reviewSessions(schedule, monday, friday);
  assert.equal(trainingNote(missing, false, false)[0], "那周练了 3 天");
  assert.deepEqual(reviewSessions({ ...schedule, versions: [{ ...version, source: "welcome" }] }, monday, friday), []);
});

test("same-day feedback uses update order across plan revisions 9 and 10", () => {
  const localDate = "2026-12-14";
  const old = { localDate, id: localDate + ":9", updatedAt: 100 };
  const recent = { localDate, id: localDate + ":10", updatedAt: 101 };
  assert.equal(feedbackByDate([recent, old]).get(localDate), recent);
});

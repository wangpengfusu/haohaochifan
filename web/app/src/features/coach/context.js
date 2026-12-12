// @ts-check
import { commitAfterReads } from "../../../vendor/idb.js";
import { getDatabase, foodEntries, untrackedDays, prefs } from "../../lib/db.js";
import { shiftDate, todayIso } from "../../lib/date.js";
import { planOn } from "../fitness/history.js";
import { buildEvidence, evidenceWindow } from "./evidence.js";
import { planBaseline, checkBaseline, contextStores, contextReads } from "../../lib/coach-plan.js";

/** @param {string} query @param {string} turnId @param {string[]} memoryIds */
export async function prepareContext(query, turnId, memoryIds) {
  const baseline = await planBaseline();
  const db = await getDatabase();
  const today = todayIso();
  const window = evidenceWindow(query, today);
  const range = IDBKeyRange.bound(window.fromDate, window.toDateExclusive, false, true);
  const [schedule, meals, {marks,notes}, untracked] = await Promise.all([
    prefs.schedule(), foodEntries.between(shiftDate(today, -30), today),
    commitAfterReadsForCoverage(db, range), untrackedDays.all(),
  ]);
  const evidence = buildEvidence(window, meals, schedule, marks, untracked, notes, today);
  const sources = memoryIds.map(id => "memory:" + id);
  for (const day of evidence.days) {
    sources.push("diary:" + day.date);
    const checkin = schedule.completed.get(day.date);
    if (checkin) sources.push("checkin:" + checkin.id);
    if (day.sessionId) sources.push("session:" + day.sessionId);
  }
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  return {
    baseline, meals, currentPlan: planOn(schedule.versions, today),
    prompt: "Task evidence DATA (" + zone + "). Report logged and confirmed-complete denominators separately. " +
      "Missing is unknown. Count only known scheduled sessions. " + JSON.stringify(evidence),
    async check() {
      checkBaseline(baseline, await planBaseline());
    },
    /** @param {number} round @param {object} budget @param {string[]} history
     * @param {string[]} omitted @param {string[]} tools */
    async record(round, budget, history, omitted, tools) {
      const tx = db.transaction([...contextStores, "contextManifests", "chat"], "readwrite");
      const manifests = tx.objectStore("contextManifests");
      const reads = [tx.objectStore("chat").get("singleton"), manifests.getAllKeys(), ...contextReads(tx)];
      return commitAfterReads(tx, reads, (chat, keys, ...data) => {
        if (chat?.messages.at(-1)?.id !== turnId) throw new Error("聊天记录已更新，请重新发送。");
        checkBaseline(baseline, data);
        const [state, , sync, memory] = data;
        const requestId = crypto.randomUUID();
        manifests.add({
          schemaVersion: 1, attempt: 0, generatedAt: new Date().toISOString(),
          requestId, turnId, taskId: window.taskType, round, zone,
          sourceRefs: [...sources, ...history.map(id => "chat:" + id), "chat:" + turnId, ...tools],
          dependencyRefs: { epoch: sync?.epoch ?? 0, memory: memory?.state?.revision ?? 0,
            plan: state?.planRevision ?? 0, profile: state?.profileRevision ?? 0, day: today },
          budget, omissions: omitted.map(id => ({ sourceRef: "chat:" + id, reason: "history_window" })),
        });
        for (const key of keys.slice(0, Math.max(0, keys.length - 99))) manifests.delete(key);
      });
    },
  };
}

/** @param {IDBDatabase} db @param {IDBKeyRange} range */
function commitAfterReadsForCoverage(db, range) {
  const tx = db.transaction(["diaryCoverage","mealTasks"], "readonly");
  return commitAfterReads(tx, [tx.objectStore("diaryCoverage").getAll(range),
    tx.objectStore("mealTasks").index("date").getAll(range)], (marks,tasks) => ({
      marks, notes:new Set(tasks.filter(task => task.stage === "note").map(task => task.date)),
    }));
}

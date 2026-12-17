// @ts-check
import { ateRecommendation, mealComparison, learningOffer } from "../diary/meal-graph.js";
import { getDatabase } from "../../lib/db.js";
import { commitAfterReads } from "../../../vendor/idb.js";
import { localIsoDate, shiftDate, todayIso } from "../../lib/date.js";
import { trainingDay } from "../../domain/queries/training-day.js";
import { saveVersion } from "./history.js";
import { canonical, WriteConflict } from "../../lib/sync-storage.js";

export function dayResult(schedule, date) {
  const report = schedule.feedback?.get(date);
  return schedule.completed.get(date) ?? (report?.outcome ? report : null);
}

export function validateFeedback(row) {
  return ["", "部分完成", "主动休息", "未练"].includes(row.outcome) &&
    ["", "合适", "太累", "太轻松"].includes(row.fit) &&
    (row.minutes == null || Number.isInteger(row.minutes) && row.minutes >= 1 && row.minutes <= 1440) &&
    typeof row.reason === "string" && row.reason.length <= 140;
}

export async function updateWeek(schedule, action, date, input = null) {
  const db = await getDatabase();
  const tx = db.transaction(["prefs", "planRevisions", "trainingFeedback", "sessionCompletions", "collectionEpochs"], "readwrite");
  const prefs = tx.objectStore("prefs");
  const reports = tx.objectStore("trainingFeedback");
  const epochs = tx.objectStore("collectionEpochs");
  const events = tx.objectStore("sessionCompletions");
  return commitAfterReads(tx, [prefs.get("singleton"), tx.objectStore("planRevisions").getAll(),
    events.index("activeDay").get(date), reports.getAll(), epochs.get("context")], (state, versions, done, rows, context) => {
    const report = rows.find(row => row.localDate === date);
    if (!state?.fitnessPlan || (state.planRevision ?? 0) !== schedule.revision ||
        canonical(versions) !== canonical(schedule.versions) || canonical(done) !== canonical(schedule.completed.get(date)) ||
        canonical(report) !== canonical(schedule.feedback.get(date))) throw new WriteConflict();
    const before = trainingDay(versions, date, dayResult(schedule,date)).current;
    const next = { ...state, planRevision: schedule.revision + 1 };
    if (action === "feedback") {
      if (!before || date > todayIso() || !validateFeedback(input) || done && input.outcome) throw new WriteConflict();
      reports.put({ ...input, id: before.id, sessionId:before.id, updatedAt:Date.now(), localDate: date,
        planRevision: before.planRevision });
    } else if (action === "adopt") {
      if (versions.filter(v => !v.validTo).at(-1)?.source !== "welcome") throw new WriteConflict();
      saveVersion(tx, next, "adopt");
      prefs.put(next);
    } else {
      const weekly = action === "hotel";
      if (date < todayIso() || state.fitnessPlan.paused ||
        !weekly && (action !== "single" || !before || done || report?.outcome)) throw new WriteConflict();
      const title = weekly ? "酒店徒手" : "单次短版";
      const parts = weekly ? "热身：3 分钟\n力量：徒手训练 14 分钟\n放松：3 分钟" :
        "热身：3 分钟\n力量：原计划主练缩至 9 分钟\n放松：3 分钟";
      const content = { ...state.fitnessPlan, title, nutrition:null,
        instructions:"第1次｜"+ title +"\n"+ parts + (weekly ? "\n第2次｜"+title+"\n"+parts : ""),
        trainingDays:weekly ? [2,4] : [new Date(date+"T12:00:00").getDay() || 7], sessionMinutes:weekly ? 20 : 15 };
      saveVersion(tx,next,weekly ? "temporary" : "single",content,weekly ? shiftDate(date,6) : date,date);
      prefs.put(next);
    }
    epochs.put({ ...context, scope:"context",epoch:(context?.epoch ?? 0)+1 });
  });
}

function weekDays(monday, asOf) {
  return Array.from({length:7},(_,i) => shiftDate(monday,i)).filter(day => day <= asOf);
}

function shownDuring(task, days) {
  return task.shownAt && days.includes(localIsoDate(new Date(task.shownAt)));
}

export function weekStats(schedule, monday, asOf, entries, marks, tasks, untracked = []) {
  const days = weekDays(monday, asOf);
  const stats = { recorded:0, complete:0, partial:0, unknown:0, fasted:0, average:null, due:0,
    finished:0, missing:0, outcomes:{}, shown:0, executed:0, notes:0, feedback:0, legacy:0 };
  let kcal = 0;
  for (const date of days) {
    const log = entries.filter(entry => entry.date === date && !entry.planned);
    const note = tasks.some(task => task.date === date && task.stage === "note");
    const status = untracked.some(row => row.date === date) ? "partial" : marks.find(row => row.date === date)?.status;
    if (log.length || note) stats.recorded++;
    if (status === "complete" && !note && log.length && log.every(row =>
      ["calories","proteinG","carbsG","fatG"].every(key => Number.isFinite(row[key])))) {
      stats.complete++;
      kcal += log.reduce((n,row) => n + row.calories,0);
    } else if (note || log.length || status === "partial") stats.partial++;
    else if (status === "fasted") stats.fasted++;
    else stats.unknown++;
    const { current, prescription } = trainingDay(schedule.versions,date,dayResult(schedule,date));
    if (!prescription?.content) stats.missing++;
    if (!current || prescription.source === "welcome") continue;
    const done = schedule.completed.get(date)?.sessionId === current.id;
    const report = schedule.feedback?.get(date);
    const result = report?.id === current.id ? report : null;
    if (result?.reason || result?.fit) stats.feedback++;
    if (!done && date === asOf && !result?.outcome) continue;
    stats.due++;
    if (done) stats.finished++;
    else {
      const outcome = result?.outcome || "未记录";
      stats.outcomes[outcome] = (stats.outcomes[outcome] ?? 0)+1;
    }
  }
  if (stats.complete) stats.average = Math.round(kcal/stats.complete);
  const linked = new Map(entries.map(row => [row.id,row]));
  for (const task of tasks) {
    if (!shownDuring(task, days)) continue;
    stats.shown++;
    if (!task.offers?.length) stats.legacy++;
    if (ateRecommendation(task,linked.get(task.entryId))) {
      stats.executed++;
      if (task.stage === "note") stats.notes++;
    }
  }
  return stats;
}

export async function loadWeek(schedule, monday, asOf) {
  const db = await getDatabase();
  const days = weekDays(monday, asOf);
  const range = IDBKeyRange.bound(monday, shiftDate(monday, 6));
  const tx = db.transaction(["foodEntries","diaryCoverage","mealTasks","untrackedDays","coachMemory"],"readonly");
  const foods = tx.objectStore("foodEntries");
  // A trial can have been used in any past task. Keep that history and fetch
  // linked meals outside the week in the same snapshot, even after a date edit.
  const { entries, marks, tasks, untracked, state, linked } = await commitAfterReads(tx, [
    foods.index("date").getAll(range), tx.objectStore("diaryCoverage").getAll(range),
    tx.objectStore("mealTasks").getAll(), tx.objectStore("untrackedDays").getAll(range),
    tx.objectStore("coachMemory").get("state"),
  ], (entries, marks, tasks, untracked, memory) => {
    const state = memory?.state;
    const learning = state?.enabled && state.mealLearning;
    const start = shiftDate(asOf, -27);
    const seen = new Set(entries.map(row => row.id));
    const linked = [];
    for (const task of tasks) {
      if (task.stage !== "eaten" || !task.entryId || seen.has(task.entryId)) continue;
      if (!shownDuring(task, days) && !learningOffer(task, learning, start, asOf)) continue;
      seen.add(task.entryId);
      linked.push(foods.get(task.entryId));
    }
    return { entries, marks, tasks, untracked, state, linked };
  });
  for (const request of linked) {
    if (request.result) entries.push(request.result);
  }
  const comparison = state?.enabled && state.mealLearning ? mealComparison(tasks, entries, state, asOf) : null;
  return { ...weekStats(schedule, monday, asOf, entries, marks, tasks, untracked), comparison, state };
}

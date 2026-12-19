// @ts-check
import { ateRecommendation, mealComparison, learningOffer } from "../diary/meal-graph.js";
import { getDatabase } from "../../lib/db.js";
import { commitAfterReads } from "../../../vendor/idb.js";
import { localIsoDate, shiftDate, todayIso } from "../../lib/date.js";
import { trainingDay } from "../../domain/queries/training-day.js";
import { feedbackByDate, saveVersion, writeCheckIn } from "./history.js";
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
    const report = feedbackByDate(rows).get(date);
    if (!state?.fitnessPlan || (state.planRevision ?? 0) !== schedule.revision ||
        canonical(versions) !== canonical(schedule.versions) || canonical(done) !== canonical(schedule.completed.get(date)) ||
        canonical(report) !== canonical(schedule.feedback.get(date))) throw new WriteConflict();
    const scheduled = trainingDay(versions, date, dayResult(schedule,date));
    const before = scheduled.current;
    const next = { ...state, planRevision: schedule.revision + 1 };
    if (action === "feedback") {
      const { completed = Boolean(done), ...feedback } = input;
      if (!before || date > todayIso() || !validateFeedback(feedback) || (completed && feedback.outcome)) {
        throw new WriteConflict();
      }
      if (completed !== Boolean(done)) writeCheckIn(tx, state, date, completed, done, scheduled);
      reports.put({ ...feedback, id: before.id, sessionId:before.id, updatedAt:Date.now(), localDate: date,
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
    finished:0, missing:0, outcomes:{}, shown:0, executed:0, notes:0, feedback:0, legacy:0, foodDays:[] };
  let kcal = 0;
  for (const date of days) {
    const log = entries.filter(entry => entry.date === date && !entry.planned);
    const note = tasks.some(task => task.date === date && task.stage === "note");
    const status = untracked.some(row => row.date === date) ? "partial" : marks.find(row => row.date === date)?.status;
    if (log.length || note) stats.recorded++;
    if (status === "complete" && !note && log.length && log.every(row =>
      ["calories","proteinG","carbsG","fatG"].every(key => Number.isFinite(row[key])))) {
      stats.foodDays.push("完整记录");
      stats.complete++;
      kcal += log.reduce((n,row) => n + row.calories,0);
    } else if (note || log.length || status === "partial") {
      stats.foodDays.push("部分记录");
      stats.partial++;
    } else if (status === "fasted") {
      stats.foodDays.push("禁食");
      stats.fasted++;
    } else {
      stats.foodDays.push("未知");
      stats.unknown++;
    }
    if (!trainingDay(schedule.versions,date,dayResult(schedule,date)).prescription?.content) stats.missing++;
  }
  for (const { date, status, feedback } of reviewSessions(schedule, monday, asOf)) {
    if (date > asOf) continue;
    if (feedback?.reason || feedback?.fit) stats.feedback++;
    if (date === asOf && status === "未记录") continue;
    stats.due++;
    if (status === "完成") stats.finished++;
    else stats.outcomes[status] = (stats.outcomes[status] ?? 0) + 1;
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

/** @param {string} instructions @param {number} order */
export function readSession(instructions, order) {
  const heading = /^\s*第\s*(\d+)\s*次\s*[｜|]\s*(.+)$/gm;
  const headings = [...instructions.matchAll(heading)];
  const index = headings.findIndex(match => Number(match[1]) === order);
  if (index < 0) return null;
  const match = headings[index];
  const body = instructions.slice(match.index + match[0].length, headings[index + 1]?.index);
  const keys = /^(?:[ \t]*)(热身|力量|放松|提示)[：:]\s*/gm;
  const fields = [...body.matchAll(keys)];
  const sections = Object.fromEntries(fields.map((field, i) => [
    field[1], body.slice(field.index + field[0].length, fields[i + 1]?.index).trim(),
  ]));
  return { title: match[2].trim(), sections, body: body.trim() };
}

export function reviewSessions(schedule, monday, today) {
  const sessions = [];
  for (let i = 0; i < 7; i++) {
    const date = shiftDate(monday, i);
    const day = trainingDay(schedule.versions, date, dayResult(schedule, date));
    if (!day.current || day.prescription?.source === "welcome") continue;
    const plan = day.current.prescribedContent;
    const row = schedule.feedback?.get(date);
    const feedback = date <= today && row?.id === day.current.id ? row : null;
    let status = feedback?.outcome || "未记录";
    const checkIn = schedule.completed.get(date);
    const done = checkIn?.sessionId ? checkIn.sessionId === day.current.id : checkIn?.planRevision === day.current.planRevision;
    if (done) status = "完成";
    if (date > today) status = "待训练";
    const session = readSession(plan.instructions || "", plan.trainingDays.indexOf(i + 1) + 1);
    sessions.push({ date, day: "周" + "一二三四五六日"[i], status, feedback,
      title: session?.title || plan.title || "训练", planned: plan.sessionMinutes });
  }
  return sessions;
}

function describeSession(session) {
  const title = session.title && session.title.length <= 10 ? session.title : "训练";
  return session.day + "的" + title;
}

export function trainingNote(sessions, currentWeek, recoveryToday) {
  const week = currentWeek ? "这周" : "那周";
  const active = sessions.filter(s => s.status === "完成" || s.status === "部分完成");
  const rest = sessions.filter(s => s.status === "主动休息").at(-1);
  const skipped = sessions.filter(s => s.status === "未练").at(-1);
  if (!sessions.length) return [week + "暂无可回顾的训练", "这几天过得怎么样？想动一动的时候，我陪你。"];
  if (!active.length) {
    if (rest) return [rest.day + "，你选择了休息", "给自己留点喘口气的时间，真好。"];
    if (skipped) return [skipped.day + "没有训练", "偶尔放一放也没关系。想再开始时，我陪你。"];
    let message = "想起哪天练过，就从那天记起吧。我陪你慢慢来。";
    if (recoveryToday) message = "今天是恢复日，先好好歇一歇吧。想起哪天练过，我们再一起记。";
    if (sessions.every(s => s.status === "待训练")) message = "第一次训练在" + sessions[0].day + "，到时候我们一起开始。";
    return [week + "安排了 " + sessions.length + " 次训练", message];
  }
  let title = week + "练了 " + active.length + " 天";
  if (active.every(s => s.feedback?.minutes > 0)) {
    const minutes = active.reduce((sum, s) => sum + s.feedback.minutes, 0);
    title += "，共 " + minutes + " 分钟";
  }
  const tired = active.filter(s => s.feedback?.fit === "太累").at(-1);
  const partial = active.filter(s => s.status === "部分完成").at(-1);
  const fit = active.filter(s => s.feedback?.fit).at(-1);
  if (tired) {
    if (tired.status === "部分完成" && tired.feedback.minutes) {
      return [title, `你说${tired.day}有点累。那 ${tired.feedback.minutes} 分钟也算数呀。\n按自己的节奏来，我陪你。`];
    }
    return [title, describeSession(tired) + "让你觉得有点累。下次我们可以把节奏放慢一点。"];
  }
  if (rest) {
    const later = active.find(s => s.date > rest.date);
    return [title, later ? `${rest.day}你给自己放了个假，${later.day}又回来练了。你有自己的节奏，真好。`
      : rest.day + "你给自己留了点休息时间。愿意照顾自己的感受，真好。"];
  }
  if (partial) {
    const effort = partial.feedback?.minutes ? `练了 ${partial.feedback.minutes} 分钟` : "做了部分动作";
    return [title, partial.day + "你" + effort + "。练到哪儿就记到哪儿，每一点努力都算数。"];
  }
  if (fit?.feedback.fit === "太轻松") return [title, describeSession(fit) + "对你来说很轻松。下次想加点挑战的话，我们一起挑。"];
  if (fit) return [title, describeSession(fit) + "，你说强度刚好。找到舒服的节奏，真替你开心。"];
  if (skipped) return [title, skipped.day + "没练也没关系。你为自己腾出的时间，都值得记下来。"];
  if (active.length === sessions.length) {
    const details = active.map(describeSession).join("、");
    const plan = details.length <= 26 ? details : `计划里的 ${sessions.length} 次训练`;
    return [title, plan + (active.length === 1 ? "完成啦" : "都完成啦") + "，真替你开心！"];
  }
  return [title, describeSession(active.at(-1)) + "完成啦。能给自己留出这段时间，真好。"];
}

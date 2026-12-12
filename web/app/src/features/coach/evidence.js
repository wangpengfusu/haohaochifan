// @ts-check
import { shiftDate, todayIso } from "../../lib/date.js";
import { trainingDay } from "../../domain/queries/training-day.js";

/** @param {string} query @param {string} [today] */
export function evidenceWindow(query, today = todayIso()) {
  const lastWeek = /上周|上星期|last week/i.test(query);
  const thisWeek = /这周|本周|this week/i.test(query);
  const monday = shiftDate(today, 1 - (new Date(today + "T12:00:00").getDay() || 7));
  if (!lastWeek && !thisWeek) {
    const count = /(?:过去|最近)\s*(?:7|七)\s*天|last 7 days/i.test(query) ? 7 :
      /(?:过去|最近)\s*(?:30|三十)\s*天|last 30 days/i.test(query) ? 30 : 0;
    if (count) return { taskType:"weeklyReview", fromDate:shiftDate(today,-count), toDateExclusive:today };
  }
  let taskType = "mealAdvice";
  if (lastWeek || thisWeek || /周报|周总结|周回顾|weekly/i.test(query)) taskType = "weeklyReview";
  else if (/计划|调整|plan/i.test(query)) taskType = "adjustPlan";
  else if (/记餐|记录|吃了|log |ate /i.test(query)) taskType = "logMeal";
  let fromDate = today;
  if (lastWeek) fromDate = shiftDate(monday, -7);
  else if (thisWeek) fromDate = monday;
  else if (taskType === "weeklyReview" || taskType === "adjustPlan") fromDate = shiftDate(today, -6);
  return { taskType, fromDate, toDateExclusive: lastWeek ? monday : shiftDate(today, 1) };
}

/** @typedef {{date:string, loggedKcal:number|null, coverage:string, scheduled:boolean|null,
 * completed:boolean, legacyCheckin:boolean, sessionId?:string|null, pendingNutrition?:boolean, outcome?:string|null}} DailyEvidence */

/** @param {ReturnType<typeof evidenceWindow>} query @param {DailyEvidence[]} days */
export function summarizeEvidence(query, days) {
  const logged = days.filter(day => day.loggedKcal != null);
  const complete = logged.filter(day => !day.pendingNutrition && day.coverage === "complete");
  const scheduled = days.filter(day => day.scheduled);
  /** @param {DailyEvidence[]} rows */
  const sum = rows => rows.length ? rows.reduce((total, day) => total + (day.loggedKcal ?? 0), 0) : null;
  return {
    query, days, loggedDays: days.filter(day => day.loggedKcal != null || day.pendingNutrition).length, loggedKcal: sum(logged),
    completeDays: complete.length, completeKcal: sum(complete),
    scheduledSessions: scheduled.length,
    completedSessions: scheduled.filter(day => day.completed && !day.legacyCheckin).length,
    unknownScheduleDays: days.filter(day => day.scheduled == null).length,
    calculationVersion: 1,
  };
}

/** @param {ReturnType<typeof evidenceWindow>} query
 * @param {Array<{date:string, calories:number, planned?:boolean}>} meals
 * @param {Awaited<ReturnType<typeof import("../fitness/history.js").readSchedule>>} schedule
 * @param {{date:string,status:string}[]} coverage @param {{date:string}[]} untracked */
export function buildEvidence(query, meals, schedule, coverage, untracked, notes = new Set(), asOf = todayIso()) {
  const totals = new Map();
  for (const meal of meals) {
    if (!meal.planned) totals.set(meal.date, (totals.get(meal.date) ?? 0) + meal.calories);
  }
  const days = [];
  for (let date = query.fromDate; date < query.toDateExclusive; date = shiftDate(date, 1)) {
    const done = schedule.completed.get(date);
    const report = schedule.feedback?.get(date);
    const { current, prescription } = trainingDay(schedule.versions, date, done ?? (report?.outcome ? report : null));
    const outcome = report?.id === current?.id ? report?.outcome : null;
    const due = date < asOf || Boolean(done || outcome);
    const loggedKcal = totals.get(date) ?? null;
    let status = coverage.find(mark => mark.date === date)?.status ?? "unknown";
    if ((status === "fasted" && loggedKcal != null) || (status === "complete" && loggedKcal == null)) status = "unknown";
    if (notes.has(date) || untracked.some(row => row.date === date)) status = "partial";
    days.push({ date, loggedKcal, coverage: status, pendingNutrition:notes.has(date), outcome,
      scheduled: prescription?.content ? Boolean(current) && due && prescription.source !== "welcome" : null,
      completed: Boolean(done), sessionId: current?.id ?? null, legacyCheckin: done?.evidenceType === "legacy_date_checkin" });
  }
  return summarizeEvidence(query, days);
}

const encoder = new TextEncoder();
/** @param {unknown} value */
export function textCost(value) {
  return encoder.encode(JSON.stringify(value)).length;
}

/** @param {import("../../lib/ai/providers.js").AiMessage[]} history @param {number} budget */
export function recentExchanges(history, budget) {
  let start = history.length;
  while (start >= 2) {
    const [question, answer] = history.slice(start - 2, start);
    if (question.role !== "user" || answer.role !== "assistant") break;
    budget -= textCost([question, answer]);
    if (budget < 0) break;
    start -= 2;
  }
  return history.slice(start);
}

// @ts-check
import { dailyTargets, hasCalorieProfile, inCalorieRange } from "../../lib/chompass-core/formulas.js";
import { resolveDayJournaled } from "../../lib/chompass-core/macro-plan.js";
import { trainingDay } from "../../domain/queries/training-day.js";
import { commitAfterReads } from "../../../vendor/idb.js";
import { shiftDate, todayIso } from "../../lib/date.js";

/** @typedef {import("../../lib/db.js").AppPrefs} Preferences */
/** @typedef {NonNullable<Preferences["fitnessPlan"]>} Plan */
/** @typedef {{revision:number, content:Plan|null, validFrom:string, validTo:string|null, zone:string,
 * recordedAt:string, source:string, basedOn:number|null}} Version */
/** @typedef {{id:string, localDate:string, activeDay?:string, planRevision:number|null, recordedAt:string|null,
 * zone:string|null, evidenceType:string, revokedAt:string|null, sessionId?:string|null}} Completion */

/** @param {IDBTransaction} tx @param {Preferences} state @param {string} source
 * @param {Plan|null} [content] @param {string|null} [through] */
export function saveVersion(tx, state, source, content = state.fitnessPlan ?? null, through = null, validFrom = todayIso()) {
  if (shiftDate(validFrom, 0) !== validFrom) throw new Error("Invalid start date");
  if (through !== null && (through < validFrom || through >= "9999-12-31" || shiftDate(through, 0) !== through)) {
    throw new Error("Invalid end date");
  }
  const revision = state.planRevision ?? 0;
  tx.objectStore("planRevisions").add({
    revision, content, validFrom, validTo: through === null ? null : shiftDate(through, 1),
    recordedAt: new Date().toISOString(), zone: Intl.DateTimeFormat().resolvedOptions().timeZone,
    source, basedOn: through === null ? null : revision - 1,
  });
}

/** @param {IDBDatabase} db @param {IDBTransaction} tx */
export function migratePlans(db, tx) {
  db.createObjectStore("planRevisions", { keyPath: "revision" }).createIndex("validFrom", "validFrom");
  const completions = db.createObjectStore("sessionCompletions", { keyPath: "id" });
  completions.createIndex("activeDay", "activeDay", { unique: true });
  const prefs = tx.objectStore("prefs").get("singleton");
  prefs.onsuccess = () => {
    const state = prefs.result;
    if (state?.fitnessPlan) saveVersion(tx, state, "migration");
    for (const day of new Set(state?.fitnessCompletedDates ?? [])) {
      completions.add({ id: "legacy:" + day, localDate: day, activeDay: day, recordedAt: null, zone: null,
        planRevision: null, evidenceType: "legacy_date_checkin", revokedAt: null });
    }
  };
}

/** @param {Version[]} versions @param {string} day @param {boolean} temporary @param {boolean} [nutrition] */
function latestVersion(versions, day, temporary, nutrition = false) {
  for (let i = versions.length - 1; i >= 0; i--) {
    const version = versions[i];
    if (version.validFrom > day || (version.validTo !== null) !== temporary) continue;
    if (temporary && (version.source === "nutrition") !== nutrition) continue;
    if (version.source === "single" && day >= version.validTo) continue;
    return version;
  }
  return null;
}

/** @param {Version[]} versions @param {string} day @param {boolean} [nutrition] */
export function temporaryOn(versions, day, nutrition = false) {
  const latest = latestVersion(versions, day, true, nutrition);
  return latest?.validTo && day < latest.validTo ? latest : null;
}

/** A recorded workout keeps its prescription. A date-only legacy mark has no known prescription.
 * @param {Version[]} versions @param {string} day @param {Completion} [completed] */
export function planOn(versions, day, completed) {
  if (completed) return trainingDay(versions, day, completed).prescription?.content ?? null;
  const base = latestVersion(versions, day, false)?.content;
  if (!base) return null;
  const override = trainingDay(versions, day).prescription?.content;
  const { nutrition } = activeNutrition(versions, day, base);
  return { ...(override ?? base), nutrition, paused: base.paused };
}

/** @param {Version[]} versions @param {string} day @param {Plan|null|undefined} base */
function activeNutrition(versions, day, base) {
  const override = base && temporaryOn(versions, day, true)?.content?.nutrition;
  const selected = override ?? base?.nutrition;
  const needsReview = Boolean(selected && !inCalorieRange(selected.calories));
  const nutrition = needsReview ? null : selected;
  return { nutrition, temporary: Boolean(override && nutrition), needsReview };
}

/** Resolve the dated food budget independently of the workout or calories burned.
 * @param {Version[]} versions
 * @param {import("../../lib/chompass-core/models.js").UserProfile|null|undefined} profile
 * @param {import("../../lib/chompass-core/macro-plan.js").GoalJournalEntry[]} journal
 * @param {string} day @param {string} today */
export function resolveNutritionDay(versions, profile, journal, day, today) {
  const plan = latestVersion(versions, day, false)?.content;
  const { nutrition, temporary, needsReview } = activeNutrition(versions, day, plan);
  const approved = nutrition?.effectiveFrom && day >= nutrition.effectiveFrom ? nutrition : null;
  const useProfile = profile && !temporary && (hasCalorieProfile(profile) || profile.customCalories != null);
  const base = useProfile ? dailyTargets(profile) : approved;
  // Today's journal can be stale after confirming a plan. Freeze only past dates.
  const history = day < today ? journal : [];
  const resolved = resolveDayJournaled(history, useProfile ? profile.macroPlan ?? null : null,
    base ?? { calories: 0, proteinG: 0, carbsG: 0, fatG: 0 }, day, today);
  const valid = inCalorieRange(resolved.targets.calories);
  return { temporary, dayResolved: valid ? resolved : null, needsReview: needsReview || (!valid && !!base) };
}

// A changed plan can have more than one feedback row for a date. Session IDs sort lexically.
export function feedbackByDate(rows) {
  const byDate = new Map();
  for (const row of rows) {
    const previous = byDate.get(row.localDate);
    if (!previous || row.updatedAt >= previous.updatedAt) byDate.set(row.localDate, row);
  }
  return byDate;
}

/** @param {IDBDatabase} db */
export function readSchedule(db) {
  const tx = db.transaction(["prefs", "planRevisions", "sessionCompletions", "trainingFeedback"], "readonly");
  return commitAfterReads(tx, [
    tx.objectStore("prefs").get("singleton"),
    tx.objectStore("planRevisions").getAll(),
    tx.objectStore("sessionCompletions").index("activeDay").getAll(), tx.objectStore("trainingFeedback").getAll(),
  ], (/** @type {Preferences} */ state, /** @type {Version[]} */ versions, /** @type {Completion[]} */ done, reports) => ({
    feedback: feedbackByDate(reports),
    plan: state?.fitnessPlan ?? null, revision: state?.planRevision ?? 0, versions,
    completed: new Map(done.map(entry => [entry.localDate, entry])),
  }));
}

/** @param {IDBDatabase} db @param {string} day @param {boolean} completed @param {number} [expectedRevision] */
export function setCompleted(db, day, completed, expectedRevision) {
  if (shiftDate(day, 0) !== day) throw new Error("Invalid training date");
  const tx = db.transaction(["prefs", "planRevisions", "sessionCompletions", "collectionEpochs", "trainingFeedback"], "readwrite");
  const prefs = tx.objectStore("prefs");
  const events = tx.objectStore("sessionCompletions");
  return commitAfterReads(tx, [
    prefs.get("singleton"), tx.objectStore("planRevisions").getAll(), events.index("activeDay").get(day),
    tx.objectStore("collectionEpochs").get("context"), tx.objectStore("trainingFeedback").getAll(),
  ], (state, /** @type {Version[]} */ versions, active, context, reports) => {
    const dates = new Set(/** @type {string[]} */ (state?.fitnessCompletedDates ?? []));
    if (Boolean(active) === completed) return [...dates];
    if (expectedRevision !== undefined && (state?.planRevision ?? 0) !== expectedRevision) {
      throw new Error("Training plan changed");
    }
    const latest = feedbackByDate(reports).get(day);
    const report = latest?.outcome ? latest : null;
    if (completed && report) tx.objectStore("trainingFeedback").put({ ...report, outcome: "" });
    const updated = writeCheckIn(tx, state, day, completed, active, trainingDay(versions, day, report));
    tx.objectStore("collectionEpochs").put({ ...context, scope: "context", epoch: (context?.epoch ?? 0) + 1 });
    return updated;
  });
}

// Keep the active-day index and the compatibility list in the same transaction.
export function writeCheckIn(tx, state, day, completed, active, schedule) {
  const events = tx.objectStore("sessionCompletions");
  const dates = new Set(state?.fitnessCompletedDates ?? []);
  const now = new Date().toISOString();
  if (completed) {
    const { prescription, current } = schedule;
    const planRevision = prescription?.content ? prescription.revision : null;
    events.add({ id: crypto.randomUUID(), localDate: day, activeDay: day, planRevision, sessionId: current?.id ?? null,
      recordedAt: now, zone: Intl.DateTimeFormat().resolvedOptions().timeZone, evidenceType: "manual", revokedAt: null });
    dates.add(day);
  } else {
    delete active.activeDay;
    events.put({ ...active, revokedAt: now });
    dates.delete(day);
  }
  const updated = [...dates];
  tx.objectStore("prefs").put({ ...state, id: "singleton", fitnessCompletedDates: updated });
  return updated;
}

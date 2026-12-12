// @ts-check
/** @typedef {{calories:number,proteinG:number,carbsG:number,fatG:number,guidance:string,effectiveFrom?:string}} PlanNutrition */
/** @typedef {{trainingDays:number[], sessionMinutes:number, paused?:boolean,
 * title?:string, instructions?:string, nutrition?:PlanNutrition|null}} Training */
/** @typedef {{revision:number, validFrom:string, validTo:string|null, zone:string,
 * recordedAt:string, source:string, content:Training|null}} Version */
/** @typedef {{id:string, planRevision:number, scheduledDate:string, zone:string,
 * prescribedContent:Training, replacesSessionId:string|null, cancelledAt:string|null}} Session */

/**
 * Rebuild one date from immutable versions. A resumption gets a fresh identity
 * even if it reactivates a temporary prescription. Stop at a saved check-in.
 * @param {Version[]} versions @param {string} date
 * @param {{planRevision:number|null, sessionId?:string|null}} [done]
 * @returns {{prescription:Version|null, sessions:Session[], current:Session|null}}
 */
export function trainingDay(versions, date, done) {
  /** @type {Session[]} */
  const sessions = [];
  if (done && done.planRevision === null) return { prescription: null, sessions, current: null };
  const weekday = new Date(date + "T12:00:00").getDay() || 7;
  /** @type {Version|null} */
  let baseline = null;
  /** @type {Version|null} */
  let override = null;
  /** @type {Version|null} */
  let prescription = null;
  /** @type {Version|null} */
  let single = null;
  for (const version of versions) {
    if (version.validFrom > date || version.source === "nutrition") continue;
    if (version.source === "single") {
      if (!version.validTo || date >= version.validTo || sessions.at(-1)?.cancelledAt) continue;
      single = version;
    } else if (version.validTo === null) {
      baseline = version;
      if (!override || !version.content || version.content.paused) single = null;
    } else {
      override = date < version.validTo ? version : null;
      single = null;
    }
    prescription = baseline;
    if (baseline?.content && !baseline.content.paused && override?.content) {
      prescription = { ...override, content: { ...override.content, paused: false } };
    }
    if (single && baseline?.content && !baseline.content.paused) prescription = single;
    const plan = prescription?.content;
    const next = plan && !plan.paused && plan.trainingDays.includes(weekday) ? prescription : null;
    const last = sessions.at(-1);
    const active = last?.cancelledAt === null ? last : null;
    if (active?.planRevision !== next?.revision) {
      if (active) active.cancelledAt = version.recordedAt;
      if (next && plan) {
        sessions.push({
          id: date + ":" + version.revision, planRevision: next.revision, scheduledDate: date,
          zone: next.zone, prescribedContent: plan,
          replacesSessionId: last?.id ?? null, cancelledAt: null,
        });
      }
    }
    if (done?.sessionId && sessions.at(-1)?.id === done.sessionId) break;
    if (done && !done.sessionId && version.revision === done.planRevision) break;
  }
  const last = sessions.at(-1);
  return { prescription, sessions, current: last?.cancelledAt === null ? last : null };
}

// @ts-check
import { getDatabase } from "./db.js";

export function validatePlan(value) {
  if (!value || typeof value.title !== "string" || !value.title.trim() || value.title.length > 100 ||
      typeof value.instructions !== "string" || !value.instructions.trim() || value.instructions.length > 5000)
    throw new Error("请填写计划名称和训练内容。");
  const days = value.trainingDays;
  if (!Array.isArray(days) || !days.length || days.length > 7 || new Set(days).size !== days.length ||
      days.some(d => !Number.isInteger(d) || d < 1 || d > 7)) throw new Error("请选择有效的训练日。");
  if (!Number.isInteger(value.sessionMinutes) || value.sessionMinutes < 10 || value.sessionMinutes > 180)
    throw new Error("每次训练时长应为 10–180 分钟。");
  return {title:value.title.trim(), instructions:value.instructions.trim(), trainingDays:[...days].sort(),
    sessionMinutes:value.sessionMinutes, paused: value.paused === true};
}

export function validateDetails(value) {
  const result = {};
  for (const [name, low, high] of [["heightCm",50,260],["weightKg",20,500],["fatPercent",3,65]]) {
    if (value[name] == null || value[name] === "") continue;
    const n = value[name];
    if (typeof n !== "number" || !Number.isFinite(n) || n < Number(low) || n > Number(high))
      throw new Error("请检查身体信息的数值。");
    result[name] = n;
  }
  if (!Object.keys(result).length) throw new Error("可以填写一项，或点跳过。");
  return result;
}

/** One read-write transaction keeps confirmation and the destination records consistent. */
async function updateRecords(update) {
  const db = await getDatabase();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(["prefs", "profile"], "readwrite");
    const prefsStore = tx.objectStore("prefs");
    const profileStore = tx.objectStore("profile");
    const p = prefsStore.get("singleton");
    const body = profileStore.get("singleton");
    let failure, result;
    body.onsuccess = () => {
      try {
        result = update(p.result ?? {id:"singleton"}, body.result);
        prefsStore.put(result.prefs);
        if (result.profile) profileStore.put(result.profile);
      } catch (error) { failure = error; tx.abort(); }
    };
    tx.oncomplete = () => resolve(result.prefs);
    tx.onabort = tx.onerror = () => reject(failure ?? tx.error ?? new Error("保存失败，请重试。"));
  });
}

export async function savePlanDraft(value) {
  const draft = value == null ? null : validatePlan(value);
  return updateRecords(p => ({prefs:{...p,coachPlanDraft:draft}}));
}

export async function confirmPlan(expected, edited) {
  const plan = validatePlan(edited);
  return updateRecords(p => {
    if (JSON.stringify(p.coachPlanDraft) !== JSON.stringify(expected)) throw new Error("草案已经更新，请重新确认。");
    return {prefs:{...p,fitnessPlan:plan,coachPlanDraft:null,coachGuide:{...p.coachGuide,stage:"done"}}};
  });
}

export async function confirmDetails(raw) {
  const patch = validateDetails(raw);
  return updateRecords((p, body) => ({
    prefs:{...p,coachGuide:{...p.coachGuide,...patch,stage:p.coachGuide?.stage === "done" ? "done":"plan"}},
    profile: body ? {...body,
      ...(patch.heightCm != null ? {heightCm:patch.heightCm}:{}),
      ...(patch.weightKg != null ? {weightKg:patch.weightKg}:{}),
      ...(patch.fatPercent != null ? {bodyFatPercentage:patch.fatPercent/100,bodyFatUpdatedAt:new Date().toISOString()}:{}),
    } : null
  }));
}

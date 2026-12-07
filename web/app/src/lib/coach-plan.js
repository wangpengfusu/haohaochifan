/** @typedef {{calories:number,proteinG:number,carbsG:number,fatG:number,guidance:string,effectiveFrom?:string}} PlanNutrition */
// @ts-check
import { getDatabase } from "./db.js";
import { todayIso } from "./date.js";

export function validateNutrition(value) {
  for (const [field, min, max] of [["calories",1,10000],["proteinG",0,1000],["carbsG",0,2000],["fatG",0,1000]]) {
    if (!Number.isInteger(value[field]) || value[field] < Number(min) || value[field] > Number(max)) throw new Error("请检查饮食目标的数值。");
  }
  if (Math.abs(value.proteinG*4 + value.carbsG*4 + value.fatG*9 - value.calories) > Math.max(100, Math.floor(value.calories/10)))
    throw new Error("热量与三大营养素不一致，请调整后确认。");
  if (typeof value.guidance !== "string" || !value.guidance.trim() || value.guidance.length > 5000) throw new Error("请补充饮食安排。");
  return {calories:value.calories,proteinG:value.proteinG,carbsG:value.carbsG,fatG:value.fatG,guidance:value.guidance.trim()};
}

export function isPlanConfirmation(text) {
  return /^(确认|确认计划|确认这个计划|确认执行|按这个计划执行|就按这个计划|就按这个来)[。！!. ]*$/.test(text.trim());
}

export function planConfirmationReceipt(plan) {
  return plan.nutrition ? "计划已确认。饮食目标已更新到今日摄入，训练安排已更新到我的健身计划。" :
    "训练安排已更新到我的健身计划。今日摄入沿用原饮食目标，这次没有设置新的饮食目标。";
}

export function mealGuidancePreview(value, sentenceLimit = 2, characterLimit = 120) {
  const guidance = String(value ?? "").trim();
  if (!guidance) return { text: "", hasMore: false };
  const sentences = guidance.split(/(?<=[。！？!?])|\r?\n+/).map(value => value.trim()).filter(Boolean);
  let text = sentences.slice(0, sentenceLimit).join(" ");
  const hasMore = sentences.length > sentenceLimit || text.length > characterLimit;
  if (text.length > characterLimit) text = text.slice(0, characterLimit).trimEnd();
  return { text: hasMore ? `${text}…` : text, hasMore };
}

export function validatePlan(value) {
  if (value?.paused != null && typeof value.paused !== "boolean") throw new Error("暂停状态格式错误。");
  if (!value || typeof value.title !== "string" || !value.title.trim() || value.title.length > 100 ||
      typeof value.instructions !== "string" || !value.instructions.trim() || value.instructions.length > 5000)
    throw new Error("请填写计划名称和训练内容。");
  const days = value.trainingDays;
  if (!Array.isArray(days) || !days.length || days.length > 7 || new Set(days).size !== days.length ||
      days.some(d => !Number.isInteger(d) || d < 1 || d > 7)) throw new Error("请选择有效的训练日。");
  if (!Number.isInteger(value.sessionMinutes) || value.sessionMinutes < 10 || value.sessionMinutes > 180)
    throw new Error("每次训练时长应为 10–180 分钟。");
  return {title:value.title.trim(), instructions:value.instructions.trim(), trainingDays:[...days].sort(),
    sessionMinutes:value.sessionMinutes, paused: value.paused === true, nutrition: value.nutrition == null ? null : validateNutrition(value.nutrition)};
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
/** @param {AbortSignal} [signal] */
async function updateRecords(update, signal) {
  const db = await getDatabase();
  signal?.throwIfAborted();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(["prefs", "profile"], "readwrite");
    const prefsStore = tx.objectStore("prefs");
    const profileStore = tx.objectStore("profile");
    const p = prefsStore.get("singleton");
    const body = profileStore.get("singleton");
    let failure, result;
    const abort = () => {
      // The transaction may already have committed before oncomplete runs.
      try { tx.abort(); } catch (error) { if (error.name !== "InvalidStateError") throw error; }
    };
    signal?.addEventListener("abort", abort, {once: true});
    body.onsuccess = () => {
      try {
        result = update(p.result ?? {id:"singleton"}, body.result);
        prefsStore.put(result.prefs);
        if (result.profile) profileStore.put(result.profile);
      } catch (error) { failure = error; tx.abort(); }
    };
    tx.oncomplete = () => {
      signal?.removeEventListener("abort", abort);
      resolve(result.prefs);
    };
    tx.onabort = () => {
      signal?.removeEventListener("abort", abort);
      reject(failure ?? signal?.reason ?? tx.error ?? new Error("保存失败，请重试。"));
    };
  });
}

/** @param {AbortSignal} [signal] */
export async function savePlanDraft(value, signal) {
  const draft = value == null ? null : validatePlan(value);
  return updateRecords(p => ({prefs:{...p,coachPlanDraft:draft}}), signal);
}

export async function confirmPlan(expected, edited) {
  const plan = validatePlan(edited);
  return updateRecords((p, body) => {
    if (JSON.stringify(p.coachPlanDraft) !== JSON.stringify(expected)) throw new Error("草案已经更新，请重新确认。");
    const nutrition = plan.nutrition ? {...plan.nutrition,effectiveFrom:todayIso()} : p.fitnessPlan?.nutrition ?? null;
    return {prefs:{...p,fitnessPlan:{...plan,nutrition},coachPlanDraft:null,coachGuide:{...p.coachGuide,stage:"done"}},
      profile:body && plan.nutrition ? {...body,customCalories:nutrition.calories,customProtein:nutrition.proteinG,
        customCarbs:nutrition.carbsG,customFat:nutrition.fatG,proteinTargetMode:"gramsPerDay",proteinGramsPerKg:null,
        autoBalanceMacro:null,goalSource:"manual",macroPlan:body.macroPlan ? {...body.macroPlan,enabled:false} : null} : null};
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

/** @typedef {import("../domain/queries/training-day.js").PlanNutrition} PlanNutrition */
// @ts-check
import { appendChatMessages, getDatabase } from "./db.js";
import { canonical, payloadHash } from "./sync-storage.js";
import { commitAfterReads } from "../../vendor/idb.js";
import { todayIso } from "./date.js";
import { saveVersion } from "../features/fitness/history.js";
import { contextKey, emptyMemory } from "./memory/core.js";
import {
  CALORIE_ABSOLUTE_FLOOR_KCAL, CALORIE_PARSER_CEILING_KCAL, hasCalorieProfile,
  inCalorieRange, safetyFloorKcal, safetyCeilingKcal,
} from "./chompass-core/formulas.js";

function checkProfileTargets(nutrition, profile) {
  if (!nutrition || !hasCalorieProfile(profile)) return;
  const floor = safetyFloorKcal(profile);
  const ceiling = safetyCeilingKcal(profile, floor);
  if (floor > CALORIE_PARSER_CEILING_KCAL) throw new Error("身体资料超出可计算范围，请先核对资料。");
  if (nutrition.calories < floor || nutrition.calories > ceiling) {
    throw new Error(`按当前身体资料，每日目标应为 ${floor}–${ceiling} kcal，请修改后确认。`);
  }
}

// Archives keep their original numbers for historical inspection and draft edits.
export function validateNutrition(value, archived = false) {
  if (!archived && !inCalorieRange(value.calories)) {
    throw new Error(`每日热量应为 ${CALORIE_ABSOLUTE_FLOOR_KCAL}–${CALORIE_PARSER_CEILING_KCAL} kcal，请修改后确认。`);
  }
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

export function validatePlan(value, { archived = false } = {}) {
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
    sessionMinutes:value.sessionMinutes, paused: value.paused === true, nutrition: value.nutrition == null ? null : validateNutrition(value.nutrition, archived)};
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

export const contextStores = ["prefs", "profile", "collectionEpochs", "coachMemory", "untrackedDays"];

/** @param {IDBTransaction} tx */
export function contextReads(tx) {
  return [
    tx.objectStore("prefs").get("singleton"), tx.objectStore("profile").get("singleton"),
    tx.objectStore("collectionEpochs").get("sync"), tx.objectStore("coachMemory").get("state"),
    tx.objectStore("collectionEpochs").get("context"), tx.objectStore("untrackedDays").getAll(),
  ];
}

function baseline(values) {
  const [prefs, profile, sync, memory, context, untracked] = values;
  return canonical([prefs?.planRevision ?? 0, prefs?.profileRevision ?? 0, prefs?.fitnessPlan ?? null,
    profile ?? null, prefs?.coachGuide ?? null, prefs?.aiFeaturesEnabled ?? true, prefs?.userContext ?? "",
    sync?.epoch ?? 0, context?.epoch ?? 0, context?.lineage ?? "", contextKey(memory?.state ?? emptyMemory(), Date.now()),
    untracked, todayIso(), Intl.DateTimeFormat().resolvedOptions().timeZone]);
}

export async function planBaseline() {
  const tx = (await getDatabase()).transaction(contextStores, "readonly");
  return commitAfterReads(tx, contextReads(tx), (...values) => baseline(values));
}

/** @param {string} expected @param {string | unknown[]} current */
export function checkBaseline(expected, current) {
  const value = typeof current === "string" ? current : baseline(current);
  if (expected !== value) throw new PlanConflict();
}

export class PlanConflict extends Error {
  constructor() { super("相关记录已更新，请核对最新内容并重新预览草案。"); }
}

/** @typedef {{message: {id: string, role: string, text?: string}, inputId: string}} DraftReply */

/** @typedef {{messages: DraftReply["message"][], inputId?: string}} ChatWrite */

/** @param {Function} update @param {AbortSignal} [signal] @param {string} [operationId] @param {ChatWrite} [reply] */
async function updateRecords(update, signal, operationId, reply) {
  const db = await getDatabase();
  signal?.throwIfAborted();
  const stores = [...contextStores];
  if (operationId) stores.push("commandReceipts", "planRevisions");
  if (reply) stores.push("chat");
  const tx = db.transaction(stores, "readwrite");
  const prefs = tx.objectStore("prefs");
  const profile = tx.objectStore("profile");
  const reads = contextReads(tx);
  const count = reads.length;
  if (operationId) reads.push(tx.objectStore("commandReceipts").get(operationId));
  if (reply) reads.push(tx.objectStore("chat").get("singleton"));
  const abort = () => {
    try { tx.abort(); } catch (error) { if (error.name !== "InvalidStateError") throw error; }
  };
  signal?.addEventListener("abort", abort, { once: true });
  try {
    return await commitAfterReads(tx, reads, (...values) => {
      const [raw, body] = values;
      const prior = operationId ? values[count] : undefined;
      const result = update(raw ?? { id: "singleton" }, body, prior, values.slice(0, count));
      const saved = reply ? values.at(-1) : undefined;
      if (prior) return { ...result, committedHistory: saved?.messages ?? [] };
      const history = reply ? appendChatMessages(saved, reply.messages, reply.inputId) : undefined;
      if (history) tx.objectStore("chat").put(history);
      if (result.profile) {
        profile.put(result.profile);
        result.prefs.profileRevision = (raw?.profileRevision ?? 0) + 1;
      }
      prefs.put(result.prefs);
      if (result.record) {
        if (result.temporary) {
          saveVersion(tx, result.prefs, "nutrition", result.temporary.content, result.temporary.through);
        } else saveVersion(tx, result.prefs, "coach");
        tx.objectStore("commandReceipts").add(result.record);
      }
      return { ...result.prefs, receipt: result.record?.receipt, committedHistory: history?.messages };
    });
  } catch (error) {
    throw signal?.reason ?? error;
  } finally {
    signal?.removeEventListener("abort", abort);
  }
}

/** @param {any} value @param {AbortSignal} [signal] @param {string} [expected] @param {string|null} [refreshId] @param {DraftReply} [reply] */
export async function savePlanDraft(value, signal, expected, refreshId, reply) {
  const draft = value == null ? null : validatePlan(value, { archived: refreshId !== undefined });
  const snapshot = expected ?? await planBaseline();
  const hash = await payloadHash(snapshot);
  return updateRecords((p, body, prior, dependencies) => {
    checkBaseline(snapshot, dependencies);
    if (refreshId !== undefined && ((p.planProposal?.id ?? null) !== refreshId ||
        canonical(validatePlan(p.coachPlanDraft, { archived: true })) !== canonical(draft))) throw new PlanConflict();
    if (refreshId === undefined) checkProfileTargets(draft?.nutrition, body);
    const planProposal = draft ? { id: crypto.randomUUID(), baseline: hash, createdAt: new Date().toISOString() } : null;
    return { prefs: { ...p, coachPlanDraft: draft, planProposal } };
  }, signal, undefined, reply ? { messages: [reply.message], inputId: reply.inputId } : undefined);
}

/** @param {DraftReply} reply @param {string} expected @param {AbortSignal} signal */
export async function saveReply(reply, expected, signal) {
  return updateRecords((p, body, prior, dependencies) => {
    checkBaseline(expected, dependencies);
    return { prefs: p };
  }, signal, undefined, { messages: [reply.message], inputId: reply.inputId });
}

/** @param {ChatWrite["messages"]} [messages] @param {string|null} [nutritionThrough] */
export async function confirmPlan(expected, edited, operationId, messages, nutritionThrough = null) {
  if (!operationId) throw new PlanConflict();
  const plan = validatePlan(edited);
  const snapshot = await planBaseline();
  const [hash, inputHash] = await Promise.all([payloadHash(snapshot), payloadHash(nutritionThrough === null ? { expected, plan } : { expected, plan, nutritionThrough })]);
  return updateRecords((p, body, prior, dependencies) => {
    if (prior) {
      if (prior.payloadHash !== inputHash || prior.receipt.commandType !== "confirmPlan") throw new PlanConflict();
      return { ...p, receipt: prior.receipt };
    }
    checkBaseline(snapshot, dependencies);
    if (p.planProposal?.id !== operationId || p.planProposal.baseline !== hash ||
        canonical(p.coachPlanDraft) !== canonical(expected)) throw new PlanConflict();
    checkProfileTargets(plan.nutrition, body);
    const nutrition = plan.nutrition ? { ...plan.nutrition, effectiveFrom: todayIso() } : p.fitnessPlan?.nutrition ?? null;
    const planRevision = (p.planRevision ?? 0) + 1;
    const receipt = { operationId, commandType: "confirmPlan", planRevision, committedAt: new Date().toISOString() };
    const temporary = nutritionThrough !== null;
    if (temporary && (!plan.nutrition || !p.fitnessPlan)) throw new Error("请先确认长期计划并填写饮食目标。");
    return {
      prefs: { ...p, planRevision, fitnessPlan: temporary ? p.fitnessPlan : { ...plan, nutrition },
        planProposal: null, coachPlanDraft: null, coachGuide: { ...p.coachGuide, stage: "done" } },
      temporary: temporary ? { through: nutritionThrough, content: { ...p.fitnessPlan, nutrition } } : null,
      record: { operationId, payloadHash: inputHash, receipt },
      profile: !temporary && body && plan.nutrition ? { ...body, customCalories: nutrition.calories, customProtein: nutrition.proteinG,
        customCarbs: nutrition.carbsG, customFat: nutrition.fatG, proteinTargetMode: "gramsPerDay", proteinGramsPerKg: null,
        autoBalanceMacro: null, goalSource: "manual", macroPlan: body.macroPlan ? { ...body.macroPlan, enabled: false } : null } : null,
    };
  }, undefined, operationId, messages ? { messages } : undefined);
}

/** @param {string} expected */
export function proposalGuard(expected) {
  return { stores: contextStores, reads: contextReads, verify: values => checkBaseline(expected, values) };
}

/** @param {object} raw @param {string} [expected] */
export async function confirmDetails(raw, expected) {
  const patch = validateDetails(raw);
  return updateRecords((p, body, prior, dependencies) => {
    if (expected) checkBaseline(expected, dependencies);
    return {
      prefs: { ...p, coachGuide: { ...p.coachGuide, ...patch, stage: p.coachGuide?.stage === "done" ? "done" : "plan" } },
      profile: body ? {
        ...body,
        ...(patch.heightCm != null ? { heightCm: patch.heightCm } : {}),
        ...(patch.weightKg != null ? { weightKg: patch.weightKg } : {}),
        ...(patch.fatPercent != null ? {
          bodyFatPercentage: patch.fatPercent / 100, bodyFatUpdatedAt: new Date().toISOString(),
        } : {}),
      } : null,
    };
  });
}

// @ts-check
import { commitAfterReads } from "../../../vendor/idb.js";
import { chat, getDatabase, rawStore } from "../../lib/db.js";
import { validateFeedback } from "../fitness/weekly-review.js";
import { canonical, payloadHash, writeChange, bumpEpoch } from "../../lib/sync-storage.js";
import { trainingDay } from "../../domain/queries/training-day.js";
import { validatePlan } from "../../lib/coach-plan.js";
import { shiftDate } from "../../lib/date.js";
import { downloadJson } from "../../lib/download.js";
import { openConfirm } from "../../lib/ui/dialog.js";
import { APP_VERSION } from "../../lib/version.js";

const fields = ["fitnessPlan", "planRevision", "profileRevision", "coachGuide", "coachPlanDraft", "fitnessCompletedDates"];
const collections = ["planRevisions", "sessionCompletions", "diaryCoverage", "mealTasks", "trainingFeedback"];
const stores = ["prefs", "profile", "chat", "coachMemory", "commandReceipts", "foodEntries", "entityRevisions", "collectionEpochs", ...collections];

/** @param {IDBTransaction} tx */
function read(tx, apply) {
  return commitAfterReads(tx, [
    tx.objectStore("prefs").get("singleton"), tx.objectStore("profile").get("singleton"),
    tx.objectStore("chat").get("singleton"), tx.objectStore("coachMemory").get("state"),
    tx.objectStore("commandReceipts").index("commandType").getAll("confirmPlan"),
    tx.objectStore("commandReceipts").index("commandType").getAll("meal"),
    tx.objectStore("foodEntries").getAll(), tx.objectStore("entityRevisions").getAll(),
    tx.objectStore("collectionEpochs").get("food"), tx.objectStore("collectionEpochs").get("sync"),
    ...collections.map(name => tx.objectStore(name).getAll()),
  ], (prefs, profile, conversation, memory, plans, meals, entries, revisions, foodEpoch, syncEpoch,
      planRevisions, sessionCompletions, diaryCoverage, mealTasks, trainingFeedback) => {
    const receipts = [...plans,...meals];
    const linked = new Set(mealTasks.map(task => task.entryId).filter(Boolean));
    const mealEntries = entries.filter(row => linked.has(row.id));
    const settings = Object.fromEntries(fields.map(field => [field, prefs?.[field] ?? null]));
    return apply({
      settings, profile: profile ?? null, conversation: conversation ?? null, memory: memory ?? null,
      receipts,
      planRevisions, sessionCompletions, diaryCoverage, mealTasks, trainingFeedback, mealEntries,
    }, prefs, receipts, { entries, revisions, foodEpoch, syncEpoch });
  });
}

async function snapshot() {
  await chat.load(); // Assign stable IDs to legacy messages before the snapshot.
  const db = await getDatabase();
  return read(db.transaction(stores, "readonly"), rows => rows);
}

function requireValid(condition) {
  if (!condition) throw new Error("Invalid Luli archive");
}

function validDate(day) {
  return typeof day === "string" && /^\d{4}-\d\d-\d\d$/.test(day) && shiftDate(day, 0) === day;
}

function validate(data) {
  const { settings, profile, conversation, memory, receipts, planRevisions, sessionCompletions, diaryCoverage } = data;
  requireValid(Object.keys(settings).length === fields.length && fields.every(field => Object.hasOwn(settings, field)));
  requireValid([planRevisions, sessionCompletions, diaryCoverage, receipts].every(Array.isArray));
  requireValid(profile === null || profile.id === "singleton");
  if (conversation !== null) {
    const messages = conversation.messages;
    requireValid(conversation.id === "singleton" && Array.isArray(messages) &&
      new Set(messages.map(row => row.id)).size === messages.length);
    for (const message of messages) requireValid(typeof message.id === "string" && message.id &&
      ["assistant", "user"].includes(message.role) && typeof message.text === "string");
  }
  if (memory !== null) {
    const state = memory.state;
    requireValid(memory.id === "state" && [1, 2].includes(state.version) && Number.isInteger(state.revision) &&
      Array.isArray(state.records) && Array.isArray(state.operations) && typeof state.enabled === "boolean");
    for (const record of state.records) requireValid(typeof record.id === "string" && typeof record.key === "string" &&
      typeof record.value === "string" && ["active", "forgotten", "superseded"].includes(record.status));
  }
  const revisions = new Set();
  let latest = -1;
  let base = null;
  for (const version of planRevisions) {
    requireValid(Number.isSafeInteger(version.revision) && version.revision > latest && validDate(version.validFrom));
    if (version.validTo == null) base = version.content;
    else requireValid(validDate(version.validTo) && version.validFrom < version.validTo && revisions.has(version.basedOn));
    if (version.content) {
      // Legacy training schedules predate the required coach title and description.
      const { title, instructions } = version.content;
      validatePlan({ ...version.content, title: title || "Legacy", instructions: instructions || "Legacy" });
    } else requireValid(version.validTo == null);
    revisions.add(version.revision);
    latest = version.revision;
  }
  requireValid(canonical(base) === canonical(settings.fitnessPlan));
  if (latest >= 0) requireValid(latest === (settings.planRevision ?? 0));
  if (settings.coachPlanDraft) validatePlan(settings.coachPlanDraft);
  const days = [];
  for (const row of sessionCompletions) {
    requireValid(validDate(row.localDate) && (row.planRevision == null || revisions.has(row.planRevision)));
    if (row.sessionId != null) {
      const task = trainingDay(planRevisions, row.localDate, row).current;
      requireValid(task?.id === row.sessionId && task.planRevision === row.planRevision);
    }
    if (row.revokedAt == null) {
      requireValid(row.activeDay === row.localDate);
      days.push(row.localDate);
    } else requireValid(row.activeDay === undefined);
  }
  requireValid(canonical(days.sort()) === canonical([...(settings.fitnessCompletedDates ?? [])].sort()));
  for (const mark of diaryCoverage) requireValid(validDate(mark.date) &&
    ["unknown", "partial", "complete", "fasted"].includes(mark.status) && mark.source === "user");
  const tasks = data.mealTasks ?? [];
  const ids = new Set(tasks.map(task => task.id));
  requireValid(ids.size === tasks.length);
  for (const task of tasks) {
    requireValid(typeof task.id === "string" && Number.isInteger(task.revision) && task.revision > 0 &&
      Number.isInteger(task.generation) && task.generation > 0 && validDate(task.date) && task.draft &&
      ["draft","planned","note","eaten","closed"].includes(task.stage) &&
      (task.stage !== "planned" || task.planned?.name) && (task.stage !== "eaten" || task.entryId));
    if (task.stage !== "closed") requireValid(typeof task.draft.name === "string");
    if (task.draft.menu?.length) requireValid(Array.isArray(task.draft.menu) &&
      Number.isInteger(task.draft.selected) && task.draft.menu[task.draft.selected]?.label);
    const offers = task.offers ?? [];
    requireValid(Array.isArray(offers) && offers.every(offer => typeof offer.id === "string" && offer.id &&
      typeof offer.candidateId === "string" && offer.candidateId && validDate(offer.day)));
    const offerIds = new Set(offers.map(offer => offer.id));
    requireValid(offerIds.size === offers.length && (task.selectedOffer === undefined || task.selectedOffer === null || offerIds.has(task.selectedOffer)));
  }
  for (const food of data.mealEntries ?? []) {
    requireValid(validDate(food.date) && typeof food.name === "string" && !food.planned &&
      tasks.some(task => task.entryId === food.id) &&
      ["calories","proteinG","carbsG","fatG"].every(k => Number.isFinite(food[k]) && food[k] >= 0));
  }
  for (const row of data.trainingFeedback ?? []) {
    const session = trainingDay(planRevisions, row.localDate, row).current;
    requireValid(validDate(row.localDate) && validateFeedback(row) && session?.id === row.id &&
      row.id === row.sessionId && session.planRevision === row.planRevision);
  }
  for (const row of receipts) requireValid((row.receipt.commandType === "confirmPlan" ||
    row.receipt.commandType === "meal" && ids.has(row.receipt.taskId)) &&
    row.receipt.operationId === row.operationId && typeof row.payloadHash === "string");
}

export async function exportLuli() {
  const data = await snapshot();
  validate(data);
  const sourceSha = document.querySelector('meta[name="source-sha"]')?.getAttribute("content") ?? null;
  const archive = { formatVersion: 1, schemaVersion: 15, appVersion: APP_VERSION, sourceSha,
    generatedAt: new Date().toISOString(), data };
  return { archive, digest: await payloadHash(archive) };
}

export async function previewLuli(envelope) {
  const { archive, digest } = structuredClone(envelope);
  requireValid(archive.formatVersion === 1 && [13, 14, 15].includes(archive.schemaVersion) && await payloadHash(archive) === digest);
  if (archive.schemaVersion === 15) requireValid([archive.data.mealTasks, archive.data.trainingFeedback,
    archive.data.mealEntries].every(Array.isArray));
  validate(archive.data);
  const expected = canonical(await snapshot());
  const data = archive.data;
  return {
    meals: data.mealTasks?.length ?? 0,
    messages: data.conversation?.messages.length ?? 0, versions: data.planRevisions.length,
    async restore() {
      const db = await getDatabase();
      const tx = db.transaction([...stores, "contextManifests"], "readwrite");
      await read(tx, (current, prefs, receipts, local) => {
        if (canonical(current) !== expected) throw new Error("Local data changed");
        const settings = { ...prefs, id: "singleton", planProposal: null };
        for (const field of fields) {
          if (data.settings[field] == null) delete settings[field];
          else settings[field] = data.settings[field];
        }
        tx.objectStore("prefs").put(settings);
        const revisions = new Map(local.revisions.filter(row => row.kind === "food").map(row => [row.entityId,row]));
        const restored = new Map();
        for (const food of data.mealEntries ?? []) {
          const live = local.entries.find(row => row.id === food.id);
          if (live) {
            requireValid(canonical(live) === canonical(food));
          } else {
            const result = writeChange(tx, "foodEntries", "food", { key:food.id,entry:food }, food.id, revisions.get(food.id));
            restored.set(food.id, result.revision);
          }
        }
        if (restored.size) {
          const epochs = tx.objectStore("collectionEpochs");
          bumpEpoch(epochs,local.foodEpoch,"food");
          bumpEpoch(epochs,local.syncEpoch,"sync");
        }
        for (const name of collections) {
          if (!data[name]) continue;
          const store = tx.objectStore(name);
          store.clear();
          for (const row of data[name]) {
            if (name !== "mealTasks") { store.add(row); continue; }
            const previous = current.mealTasks.find(t => t.id === row.id);
            store.add({ ...row, revision:Math.max(previous?.revision ?? 0,row.revision)+1,
              entryRevision:restored.get(row.entryId) ?? revisions.get(row.entryId)?.revision ?? row.entryRevision });
          }
        }
        for (const [name, row] of Object.entries({ profile: data.profile, chat: data.conversation, coachMemory: data.memory })) {
          const store = tx.objectStore(name);
          store.clear();
          if (name === "coachMemory" && row) {
            const state = { ...row.state, revision:Math.max(row.state.revision, current.memory?.state?.revision ?? 0) + 1 };
            delete state.mealLearning;
            delete state.mealTrial;
            delete state.mealDecision;
            store.add({ ...row, state });
          } else if (row) store.add(row);
        }
        const journal = tx.objectStore("commandReceipts");
        for (const row of receipts) {
          if (row.receipt.commandType === "meal" && !data.mealTasks) continue;
          journal.delete(row.operationId);
        }
        for (const row of data.receipts) journal.add(row);
        tx.objectStore("contextManifests").clear();
        tx.objectStore("collectionEpochs").put({ scope: "context", epoch: 0, lineage: crypto.randomUUID() });
      });
      window.dispatchEvent(new Event("coach-memory-changed"));
    },
  };
}

export async function requestDiagnostics() {
  const rows = await (await rawStore("contextManifests")).getAll();
  return rows.map(row => ({
    requestId: row.requestId, turnId: row.turnId, generatedAt: row.generatedAt,
    round: row.round, attempt: row.attempt ?? 1, sourceCount: row.sourceRefs.length,
    omittedCount: row.omissions.length, budget: row.budget,
  }));
}

/** @param {HTMLElement} root @param {boolean} zh */
export function bindLuliArchive(root, zh) {
  const status = root.querySelector("#import-status");
  const failure = zh ? "备份校验失败或数据已更新，请重新选择文件。" : "Backup failed or data changed. Select the file again.";
  root.querySelector("#export-diagnostics").addEventListener("click", async () => {
    try {
      await downloadJson(await requestDiagnostics(), "Luli-diagnostics.json");
      status.textContent = zh ? "已生成请求诊断。" : "Request diagnostics ready.";
    } catch { status.textContent = zh ? "请求诊断导出失败。" : "Could not export diagnostics."; }
  });
  root.querySelector("#export-luli").addEventListener("click", async () => {
    try {
      await downloadJson(await exportLuli(), "Luli-web.json");
      status.textContent = zh ? "已生成 Luli 备份。" : "Luli backup ready.";
    } catch { status.textContent = failure; }
  });
  root.querySelector("#import-luli").addEventListener("change", async event => {
    const input = /** @type {HTMLInputElement} */ (event.currentTarget);
    const file = input.files?.[0];
    input.value = "";
    if (!file) return;
    try {
      const preview = await previewLuli(JSON.parse(await file.text()));
      const ok = await openConfirm({
        title: zh ? "恢复 Luli 备份" : "Restore Luli backup",
        message: zh ? `备份含 ${preview.messages} 条消息和 ${preview.versions} 个计划版本。含 ${preview.meals} 条餐食任务。替换聊天、记忆、个人资料、计划、打卡、反馈、任务和记录完整度，补回关联餐食？` :
          `${preview.messages} messages and ${preview.versions} plan versions. Replace chats, memory, profile, plans, check-ins, feedback, meal tasks and coverage, and restore missing linked meals?`,
        danger: true, confirmLabel: zh ? "替换并恢复" : "Replace and restore", cancelLabel: zh ? "取消" : "Cancel",
      });
      if (!ok) return;
      await preview.restore();
      status.textContent = zh ? "已恢复 Luli 备份。" : "Luli backup restored.";
    } catch { status.textContent = failure; }
  });
}

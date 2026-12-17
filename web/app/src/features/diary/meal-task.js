// @ts-check
import { commitAfterReads } from "../../../vendor/idb.js";
import { mealComparison, rankMenu, menuKey, minor } from "./meal-graph.js";
import { getDatabase, rawStore } from "../../lib/db.js";
import { bumpEpoch, payloadHash, writeChange, WriteConflict } from "../../lib/sync-storage.js";
import { shiftDate, todayIso } from "../../lib/date.js";
import { activeMemories, contextKey, emptyMemory } from "../../lib/memory/core.js";
import { ALL_MICRO_KEYS } from "../../lib/home-nutrients.js";
import { scaleConstituent, aggregatesFromConstituents } from "../../lib/chompass-core/constituents.js";

export function newMeal(date = todayIso(), menuMode = false) {
  const time = new Date().toTimeString().slice(0, 5);
  const mealType = time < "11:00" ? "breakfast" : time < "16:00" ? "lunch" : "dinner";
  return { id: crypto.randomUUID(), revision: 0, generation: 1, stage: "draft", date,
    draft: { name: "", date, time, mealType, menuMode, budget: "", price: "", checked: false } };
}

export { minor };

export function asFood(d) {
  const keys = ["calories", "proteinG", "carbsG", "fatG"];
  if (keys.some(key => d[key] == null || String(d[key]).trim() === "" || !Number.isFinite(+d[key]) ||
      +d[key] < 0 || +d[key] > (key === "calories" ? 100000 : 10000)) || !Number.isInteger(+d.calories)) return null;
  const food = { ...d.food, name: d.name.trim(), mealType: d.mealType, date: d.date, time: d.time,
    source: d.food?.source ?? "manual", ...Object.fromEntries(keys.map(key => [key, +d[key]])) };
  return food;
}

export function withFood(d, food) {
  return { ...d, name: food.name, food, base: food, calories: food.calories,
    proteinG: food.proteinG, carbsG: food.carbsG, fatG: food.fatG };
}

export function withLines(food, constituents) {
  const sums = aggregatesFromConstituents(constituents);
  const changed = { ...food, ...sums, quantityG: sums.servingSizeGrams, constituents,
    selectedServingQuantity: null, selectedServingUnit: null, microsCompositionSignature: null };
  for (const key of ALL_MICRO_KEYS) {
    changed[key] = constituents.every(row => row[key] != null)
      ? constituents.reduce((total, row) => total + row[key], 0) : null;
  }
  return changed;
}

export function portion(d, index, factor) {
  const base = d.base ?? asFood(d);
  let food;
  if (base?.constituents?.length) {
    const rows = base.constituents.map((row, i) => index === i || index == null
      ? scaleConstituent(row, factor) : d.food.constituents[i]);
    food = withLines(base, rows);
  } else {
    food = { ...base, calories: Math.round(base.calories * factor) };
    for (const key of ["proteinG", "carbsG", "fatG", "quantityG", "selectedServingQuantity", ...ALL_MICRO_KEYS]) {
      if (base[key] != null) food[key] = Math.round(base[key] * factor * 10) / 10;
    }
  }
  return { ...withFood(d, food), base, name: d.name };
}

/** @param {(task: {stage: string, date: string}) => boolean} [include] */
export async function mealTasks(include = () => true) {
  const rows = await (await rawStore("mealTasks")).getAll();
  return rows.filter(t => t.stage !== "closed" && include(t)).sort((a, b) => b.updatedAt - a.updatedAt);
}

function validate(input, action, old) {
  const legacy = !old && input.revision === 0 && input.stage === "eaten" && action === "confirm" &&
    input.id === "legacy:" + input.entryId;
  if (old ? old.revision !== input.revision || old.generation !== input.generation ||
      old.stage !== input.stage || old.entryId !== input.entryId : !legacy && (input.revision !== 0 || input.stage !== "draft" || input.entryId != null)) {
    throw new WriteConflict();
  }
  const stages = { rank:["draft"], save: ["draft", "planned", "note"], plan: ["draft", "planned"],
    confirm: ["draft", "planned", "note", "eaten"], note: ["draft", "planned", "note"],
    undo: ["eaten", "note"], cancel: ["draft", "planned"] };
  if (!stages[action]?.includes(input.stage)) throw new WriteConflict();
  const d = input.draft;
  if (action === "rank" && (!d.menuMode || !/^\d{4}-\d\d-\d\d$/.test(d.date) || shiftDate(d.date,0) !== d.date)) {
    throw new Error("请核对选餐日期");
  }
  if (["confirm", "note", "plan"].includes(action)) {
    if (!d.name.trim() || d.name.length > 240) throw new Error("请填写餐食名称");
    if (!/^\d{4}-\d\d-\d\d$/.test(d.date) || shiftDate(d.date, 0) !== d.date ||
        !/^([01]\d|2[0-3]):[0-5]\d$/.test(d.time) ||
        (action !== "plan" && d.date > todayIso())) throw new Error("请核对日期和用餐时间");
  }
}

/** One transaction owns task, diary row, revision, coverage, epochs and replay receipt. */
export async function commitMeal(task, action, operationId = `meal:${task.id}:${task.revision}:${action}`) {
  const input = structuredClone(task);
  const hash = await payloadHash({ action, input });
  const db = await getDatabase();
  const stores = ["mealTasks", "foodEntries", "entityRevisions", "commandReceipts", "diaryCoverage",
    "collectionEpochs", "coachMemory"];
  const tx = db.transaction(stores, "readwrite");
  const tasks = tx.objectStore("mealTasks");
  const receipts = tx.objectStore("commandReceipts");
  const epochs = tx.objectStore("collectionEpochs");
  const id = input.entryId ?? crypto.randomUUID();
  const reads = [receipts.get(operationId), tasks.get(input.id), tx.objectStore("foodEntries").get(id),
    tx.objectStore("entityRevisions").get(["food", id]), epochs.get("food"), epochs.get("sync"),
    tx.objectStore("coachMemory").get("state"), epochs.get("context")];
  if (action === "rank" && input.draft.overtime && input.draft.mealType === "dinner") {
    const range = IDBKeyRange.bound(shiftDate(todayIso(),-27), todayIso());
    reads.push(tasks.getAll(), tx.objectStore("foodEntries").index("date").getAll(range));
  }
  return commitAfterReads(tx, reads, (prior, old, existing, meta, foodEpoch, sync, memory, context, all, entries) => {
    if (prior) {
      if (!old || prior.payloadHash !== hash) throw new WriteConflict();
      return old;
    }
    validate(input, action, old);
    const d = input.draft;
    if (action === "plan" && d.menu?.length && !d.menu[d.selected]) throw new WriteConflict();
    if (d.reference && !["save", "undo", "cancel"].includes(action) &&
        (d.opened !== todayIso() || d.zone !== Intl.DateTimeFormat().resolvedOptions().timeZone ||
        d.epoch != null && d.epoch !== (foodEpoch?.epoch ?? 0) ||
        d.memoryKey != null && d.memoryKey !== contextKey(memory?.state ?? emptyMemory(), Date.now()))) {
      throw new WriteConflict();
    }
    const state = memory?.state ?? emptyMemory();
    const now = Date.now();
    const selected = old?.offers?.find(row => row.id === old.selectedOffer);
    if (!state.enabled || !state.mealLearning || selected?.learning !== state.mealLearning ||
        action === "cancel" && d.response !== "miss") d.response = "";
    let next = { ...input, revision: input.revision + 1, updatedAt: now };
    if (action === "rank") {
      const history = state.mealTrial && all ? mealComparison(all,entries,state,todayIso()) : null;
      next = rankMenu({...next,offers:old?.offers ?? []}, state, history, now);
    }
    if (action === "plan" && input.stage === "draft") {
      const offer = old?.offers?.find(row => row.id === d.pick);
      const item = d.menu?.[d.selected];
      if (d.pick && (!offer || offer.candidateId !== item?.id || offer.day !== d.date ||
          offer.mealType !== d.mealType || item.label !== d.name || offer.memoryKey !== menuKey(state,now))) {
        throw new Error("偏好或菜单有变化，请重新推荐或手选。");
      }
      next.selectedOffer = offer?.id ?? null;
    }
    if (action === "note" || action === "confirm") {
      if (old?.selectedOffer && (!["same","changed"].includes(d.identity) ||
          d.identity === "same" && d.pick !== old.selectedOffer)) throw new Error("请先核对是否还是原来的菜");
      next.confirmedName = d.name.trim();
    }
    const coverage = tx.objectStore("diaryCoverage");
    const changed = [];
    if (action === "confirm" || (action === "undo" && old.stage === "eaten")) {
      if (input.entryId && (!existing || (meta?.revision ?? 0) !== input.entryRevision)) throw new WriteConflict();
      const food = action === "confirm" ? asFood(d) : null;
      if (action === "confirm" && !food) throw new Error("请补齐营养，或只记描述");
      if (food) {
        food.id = id;
        if (!existing || existing.time !== food.time || existing.date !== food.date) delete food.timestamp;
      }
      const change = writeChange(tx, "foodEntries", "food", { key: id, entry: food }, id, meta);
      changed.push(change);
      next.entryId = food ? id : null;
      next.entryRevision = change.revision;
      bumpEpoch(epochs, foodEpoch, "food");
      bumpEpoch(epochs, sync, "sync");
      if (existing?.date) coverage.delete(existing.date);
      if (food) coverage.delete(food.date);
    }
    if (old?.stage === "note" && action !== "save") coverage.delete(old.date);
    if (action === "note") coverage.delete(d.date);
    if (action !== "save" && action !== "rank") {
      epochs.put({ ...context, scope: "context", epoch: (context?.epoch ?? 0) + 1 });
      next.draft = { ...d, reference: null, memoryKey: null, epoch: null, preference: null,
        menu: [], price: d.checked && minor(d.price) != null ? d.price : "", budget: "", image: null,
        verifiedAt:d.checked ? d.verifiedAt : null, hot:false, overtime:false };
      next.date = d.date;
    }
    switch (action) {
      case "plan":
        next.stage = "planned";
        next.recommended = next.offers?.length ? null : (d.menu?.[d.selected]?.label ?? next.recommended ?? null);
        if (d.image) next.draft.image = d.image;
        next.planned = structuredClone({...next.draft,response:""});
        break;
      case "confirm":
        next.note = null;
        next.stage = "eaten";
        if (next.planned) next.planned.image = null;
        if (d.keepPhoto && !d.menuMode) next.draft.image = d.image ?? null;
        break;
      case "note":
        next.stage = "note";
        next.note = {name:d.name, date:d.date, time:d.time, mealType:d.mealType,
          pick:d.pick, identity:d.identity, response:d.response};
        next.draft.image = d.image ?? null;
        if (next.planned) next.planned.image = null;
        break;
      case "undo":
        next.generation++;
        next.confirmedName = null;
        next.note = null;
        next.stage = old.planned ? "planned" : "closed";
        next.draft = old.planned ?? {};
        next.date = old.planned?.date ?? old.date;
        break;
      case "cancel": next.stage = "closed"; next.draft = {response:d.response}; next.planned = null; break;
      case "save":
        if (input.stage === "draft" && /^\d{4}-\d\d-\d\d$/.test(d.date) && shiftDate(d.date,0) === d.date) next.date = d.date;
        break;
    }
    tasks.put(next);
    receipts.add({ operationId, payloadHash: hash, receipt: { operationId, commandType: "meal",
      taskId: next.id, revision: next.revision, action, committedAt: new Date().toISOString(), changed } });
    return next;
  });
}

export function handlesMeal(text) {
  return /早餐照旧|早饭照旧|刚才.{0,10}(半份|一半)|(?:昨晚|昨天|刚刚|刚才|今天).{0,12}吃了|家里?.{0,4}一碗.{0,3}米饭|帮我记一[下餐].{0,10}(餐|饭|吃)|菜单.{0,12}(挑|选|推荐)/.test(text)
    && !/朋友|如果|假如|他吃|她吃|要是|过敏|医嘱|[?？]/.test(text);
}

/** Queue only selected revisions in the last read callback. commitAfterReads
 * resolves the choices on transaction completion, after the revision reads. */
function halfPortions(tx, draft, log, tasks) {
  const byId = new Map(log.map(row => [row.id, row]));
  const recent = tasks.filter(task => task.stage === "eaten" && byId.has(task.entryId))
    .sort((a, b) => b.updatedAt - a.updatedAt).slice(0, 5);
  for (let i = log.length - 1; i >= 0 && recent.length < 5; i--) {
    const row = log[i];
    if (recent.some(task => task.entryId === row.id)) continue;
    recent.push({ ...newMeal(row.date), id: "legacy:" + row.id, entryId: row.id, stage: "eaten" });
  }
  const revisions = tx.objectStore("entityRevisions");
  return recent.map(task => {
    const row = byId.get(task.entryId);
    const input = withFood({ ...draft, pick: task.draft.pick, response: task.draft.response,
      identity: task.confirmedName === row.name ? task.draft.identity : "",
      date: row.date, time: row.time, mealType: row.mealType, reference: "更正原记录" }, row);
    const choice = { ...task, entryRevision: 0, draft: portion(input, null, 0.5) };
    const meta = revisions.get(["food", row.id]);
    meta.onsuccess = () => { choice.entryRevision = meta.result?.revision ?? 0; };
    return choice;
  });
}

export async function mealFromText(text) {
  const day = text.includes("昨") ? shiftDate(todayIso(), -1) : todayIso();
  const meal = newMeal(day);
  const d = meal.draft;
  d.opened = todayIso();
  d.zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  if (/晚/.test(text)) d.mealType = "dinner";
  if (/早/.test(text)) d.mealType = "breakfast";
  if (/午/.test(text)) d.mealType = "lunch";
  if (/昨/.test(text)) {
    d.time = /晚/.test(text) ? "19:00" : "12:00";
    d.reference = "昨天 · 请核对时间";
  }
  const hour = /([0-9]{1,2}|[一二三四五六七八九十])点/.exec(text)?.[1];
  if (hour) {
    const h = Number(hour) || "一二三四五六七八九十".indexOf(hour) + 1;
    d.time = String(h < 12 && text.includes("晚") ? h + 12 : h).padStart(2, "0") + ":00";
  }
  d.name = text.split(/[。；！]|[，,](?=以后)/)[0].split("吃了").at(-1).replace(/^帮我记一下[，, ]*/, "");
  if (/以后(?:我)?(?:点|吃)(?:汤面|面条|面)(?:时)?(?:都)?(?:别放|不放|不要放?|不加)(?:香菜|芫荽)(?=[。；！]|$)/.test(text.trim())) {
    d.preference = { key:"点面时的香菜", value:"点面时不加香菜" };
  }
  if (/家.*一碗.*米饭/.test(text) && !/外卖|生米/.test(text)) {
    const amount = /([0-9]{1,4})\s*(克|g)/.exec(text)?.[1];
    const key = "家里一碗熟米饭";
    let grams = "";
    if (amount) {
      grams = amount + "克";
      d.preference = { key, value: grams };
    } else {
      const memory = await (await rawStore("coachMemory")).get("state");
      const state = memory?.state ?? emptyMemory();
      const now = Date.now();
      const usual = activeMemories(state, now).find(row => row.key === key);
      if (usual) {
        d.reference = key;
        d.memoryKey = contextKey(state, now);
        grams = usual.value ?? "";
      }
    }
    d.name = key + " " + grams;
    return [meal];
  }

  const half = /刚才.*(一半|半份)/.test(text);
  if (!half && !text.includes("照旧")) return [meal];

  const db = await getDatabase();
  const stores = ["foodEntries", "collectionEpochs"];
  if (half) stores.push("mealTasks", "entityRevisions");
  const tx = db.transaction(stores, "readonly");
  const range = IDBKeyRange.bound(shiftDate(d.opened, -90), d.opened);
  const reads = [tx.objectStore("collectionEpochs").get("food"),
    tx.objectStore("foodEntries").index("date").getAll(range)];
  if (half) reads.push(tx.objectStore("mealTasks").getAll());
  return commitAfterReads(tx, reads, (epoch, rows, tasks) => {
    d.epoch = epoch?.epoch ?? 0;
    const log = rows.filter(row => !row.planned);
    if (half) return halfPortions(tx, d, log, tasks);
    const templates = new Map();
    for (let i = log.length - 1; i >= 0 && templates.size < 5; i--) {
      const row = log[i];
      if (row.mealType === d.mealType && !templates.has(row.name)) templates.set(row.name, row);
    }
    return Array.from(templates.values(), row => {
      let food = { ...row, photos: [], image: null };
      if (/加.*蛋/.test(text)) {
        const lines = food.constituents?.length ? food.constituents : [{ ...food, servingSizeGrams: food.quantityG ?? 0 }];
        food = withLines(food, [...lines, { name:"鸡蛋（估算）", calories:70, proteinG:6.3, carbsG:0.4, fatG:4.8, servingSizeGrams:50 }]);
        food.name += " ＋ 鸡蛋";
      }
      return { ...meal, draft:withFood({ ...d, reference:"沿用 " + row.date + " " + row.name }, food) };
    });
  });
}

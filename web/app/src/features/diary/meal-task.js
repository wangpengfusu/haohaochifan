// @ts-check
import { commitAfterReads } from "../../../vendor/idb.js";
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

export function minor(value) {
  if (!/^[0-9]{1,6}([.][0-9]{1,2})?$/.test(String(value).trim())) return null;
  return Math.round(Number(value) * 100);
}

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

export async function mealTasks() {
  const rows = await (await rawStore("mealTasks")).getAll();
  return rows.filter(t => t.stage !== "closed").sort((a, b) => b.updatedAt - a.updatedAt);
}

function validate(input, action, old) {
  const legacy = !old && input.revision === 0 && input.stage === "eaten" && action === "confirm" &&
    input.id === "legacy:" + input.entryId;
  if (old ? old.revision !== input.revision || old.generation !== input.generation ||
      old.stage !== input.stage || old.entryId !== input.entryId : !legacy && (input.revision !== 0 || input.stage !== "draft" || input.entryId != null)) {
    throw new WriteConflict();
  }
  const stages = { save: ["draft", "planned", "note"], plan: ["draft", "planned"],
    confirm: ["draft", "planned", "note", "eaten"], note: ["draft", "planned", "note"],
    undo: ["eaten", "note"], cancel: ["draft", "planned"] };
  if (!stages[action]?.includes(input.stage)) throw new WriteConflict();
  const d = input.draft;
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
  return commitAfterReads(tx, reads, (prior, old, existing, meta, foodEpoch, sync, memory, context) => {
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
    const next = { ...input, revision: input.revision + 1, updatedAt: Date.now() };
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
    if (action !== "save") {
      epochs.put({ ...context, scope: "context", epoch: (context?.epoch ?? 0) + 1 });
      next.draft = { ...d, reference: null, memoryKey: null, epoch: null, preference: null,
        menu: [], price: d.checked && minor(d.price) != null ? d.price : "", budget: "", image: null,
        verifiedAt:d.checked ? d.verifiedAt : null, hot:false };
      next.date = d.date;
    }
    switch (action) {
      case "plan":
        next.stage = "planned";
        next.recommended = d.menu?.[d.selected]?.label ?? next.recommended ?? null;
        if (d.image) next.draft.image = d.image;
        next.planned = structuredClone(next.draft);
        break;
      case "confirm":
        next.note = null;
        next.stage = "eaten";
        if (next.planned) next.planned.image = null;
        if (d.keepPhoto && !d.menuMode) next.draft.image = d.image ?? null;
        break;
      case "note":
        next.stage = "note";
        next.note = {name:d.name, date:d.date, time:d.time};
        next.draft.image = d.image ?? null;
        if (next.planned) next.planned.image = null;
        break;
      case "undo":
        next.generation++;
        next.note = null;
        next.stage = old.planned ? "planned" : "closed";
        next.draft = old.planned ?? {};
        next.date = old.planned?.date ?? old.date;
        break;
      case "cancel": next.stage = "closed"; next.draft = {}; next.planned = null; break;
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
  if (/以后.*面.*(别放|不放|不要|不加).*香菜/.test(text)) d.preference = { key:"点面时的香菜", value:"点面时不加香菜" };
  const db = await getDatabase();
  const tx = db.transaction(["mealTasks", "foodEntries", "collectionEpochs", "coachMemory","entityRevisions"], "readonly");
  return commitAfterReads(tx, [tx.objectStore("collectionEpochs").get("food"), tx.objectStore("mealTasks").getAll(),
    tx.objectStore("foodEntries").index("date").getAll(IDBKeyRange.bound(shiftDate(todayIso(), -90), todayIso())),
    tx.objectStore("coachMemory").get("state"), tx.objectStore("entityRevisions").getAll()], (epoch, tasks, rows, memory, revisions) => {
    if (/家.*一碗.*米饭/.test(text) && !/外卖|生米/.test(text)) {
      const amount = /([0-9]{1,4})\s*(克|g)/.exec(text)?.[1];
      const state = memory?.state ?? emptyMemory();
      const key = "家里一碗熟米饭";
      const usual = activeMemories(state, Date.now()).find(row => row.key === key);
      if (amount) d.preference = { key, value: amount + "克" };
      else if (usual) {
        d.reference = key;
        d.memoryKey = contextKey(state, Date.now());
      }
      d.name = key + " " + (amount ? amount + "克" : usual?.value ?? "");
      return [meal];
    }
    const half = /刚才.*(一半|半份)/.test(text);
    if (!half && !text.includes("照旧")) return [meal];
    d.epoch = epoch?.epoch ?? 0;
    const log = rows.filter(row => !row.planned);
    if (half) {
      const recent = tasks.filter(t => t.stage === "eaten").sort((a,b) => b.updatedAt - a.updatedAt);
      const ids = new Set(recent.map(t => t.entryId));
      const earlier = log.slice().reverse().filter(row => !ids.has(row.id)).slice(0,5).map(row => ({
        ...newMeal(row.date), id:"legacy:" + row.id, entryId:row.id, stage:"eaten",
      }));
      return [...recent,...earlier].flatMap(t => {
        const row = log.find(e => e.id === t.entryId);
        if (!row) return [];
        const input = withFood({ ...d, date:row.date, time:row.time, mealType:row.mealType, reference:"更正原记录" }, row);
        const meta = revisions.find(rev => rev.kind === "food" && rev.entityId === row.id);
        return [{ ...t, entryRevision:meta?.revision ?? 0, draft:portion(input, null, 0.5) }];
      }).slice(0,5);
    }
    const names = new Set();
    return log.reverse().filter(row => row.mealType === d.mealType && !names.has(row.name) && names.add(row.name)).slice(0,5).map(row => {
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

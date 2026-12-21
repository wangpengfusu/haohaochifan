import assert from "node:assert/strict";
import { appendFile, cp, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { setTimeout as sleep } from "node:timers/promises";
import { withBrowser } from "./browser.mjs";

const site = await mkdtemp(join(tmpdir(), "hhf-offline-"));
const evaluate = (js, fn) => js("(" + fn.toString() + ")()");

async function restoreAndDelete() {
  const { clearAllUserData, getDatabase, foodEntries, rawStore } = await import("./src/lib/db.js");
  const { newMeal, commitMeal, withFood, mealTasks, portion } = await import("./src/features/diary/meal-task.js");
  const { exportDiary } = await import("./src/lib/chompass-core/diary-format.js");
  const { exportLuli, previewLuli, confirmLuliExport } = await import("./src/features/settings/luli-archive.js");
  const { diaryRows, prepareMealImport, reviewDuplicates } = await import("./src/features/settings/meal-import.js");
  const { importRecords, WriteConflict } = await import("./src/lib/sync-storage.js");
  const { markCoverage, coverageFor } = await import("./src/features/diary/coverage.js");
  const { deleteMeal } = await import("./src/features/diary/meal-actions.js");
  const { weekStats } = await import("./src/features/fitness/weekly-review.js");
  const db = await getDatabase();
  const check = (ok, label) => { if (!ok) throw new Error(label); };
  const day = "2026-11-30";
  const meal = newMeal(day);
  meal.draft = withFood({ ...meal.draft, keepPhoto: true, image: "test-photo", time: "12:00", mealType: "lunch" },
    { name: "鸡肉饭", calories: 600, proteinG: 20, carbsG: 94.54, fatG: 16, source: "manual" });
  const original = await commitMeal(meal, "confirm");
  await markCoverage(day, "complete");
  const entries = await foodEntries.all();
  const doc = exportDiary({ entries, dateRange: { start: day, end: day } });
  const archive = JSON.parse(JSON.stringify(await exportLuli()));
  const unexpected = ({kind}) => { throw new Error("unexpected conflict " + kind); };
  const loadDiary = async (source = doc, choose = unexpected) => {
    const plan = await prepareMealImport(db, await diaryRows(source), choose);
    await importRecords(db, { foodEntries: plan.entries }, undefined, plan);
  };
  const loadLuli = async (choose = unexpected) => (await previewLuli(archive, choose)).restore();
  const verify = async () => {
    const rows = await foodEntries.byDate(day);
    const history = { versions: [], completed: new Map(), feedback: new Map() };
    const stats = weekStats(history, day, day, rows, [await coverageFor(day)], await mealTasks());
    check(rows.length === 1 && stats.average === 600 && stats.complete === 1, "duplicate or coverage drift");
  };
  for (const first of [loadDiary, loadLuli]) {
    await clearAllUserData();
    await first();
    for (let i = 0; i < 2; i++) {
      await loadLuli();
      await loadDiary();
      await verify();
    }
  }
  const copied = { ...entries[0], id: crypto.randomUUID() };
  const two = exportDiary({ entries: [...entries, copied], dateRange: doc.export.date_range });
  await loadDiary(two);
  check((await foodEntries.byDate(day)).length === 2, "two genuine meals");
  check(await reviewDuplicates(db, true, async () => false) === 0, "decline merging genuine copies");
  check(await reviewDuplicates(db, true, async () => true) === 1 &&
    (await foodEntries.byDate(day))[0].id === original.entryId, "preserve linked copy");
  const legacy = structuredClone(doc);
  delete legacy.days[0].meals[0].items[0].entry_id;
  await clearAllUserData();
  await loadDiary(legacy);
  await loadDiary(legacy);
  await loadLuli(({kind}) => kind === "similar");
  await loadLuli();
  await verify();
  const linked = (await mealTasks())[0];
  const edited = await commitMeal({ ...linked, draft: portion(linked.draft, null, 0.5) }, "confirm");
  const [half] = await foodEntries.byDate(day);
  check(half.calories === 300 && half.id === edited.entryId, "edit linked meal after restore");
  await loadLuli(() => false);
  check((await foodEntries.byDate(day))[0].calories === 300, "keep local edit");
  const undo = await deleteMeal(half);
  const clean = async () => {
    const data = JSON.stringify((await exportLuli()).archive.data);
    check(!data.includes("鸡肉饭") && !data.includes("test-photo") && !(await mealTasks()).length, "deleted content in archive");
  };
  await clean();
  await undo();
  check((await mealTasks())[0].draft.image === "test-photo", "restore photo on undo");
  const pending = await prepareMealImport(db, await diaryRows(doc), () => true);
  await deleteMeal(half);
  const stale = await importRecords(db, { foodEntries: pending.entries }, undefined, pending)
    .then(() => false, error => error instanceof WriteConflict);
  check(stale, "stale import preview");
  await loadLuli(({kind}) => { check(kind === "deleted", "expected deletion conflict"); return false; });
  await clean();
  // Simulate the orphaned task left behind by an earlier release.
  await (await rawStore("mealTasks")).put({ ...original, entryId: half.id });
  await clean();
  const orphan = { ...original, entryId: crypto.randomUUID() };
  await (await rawStore("mealTasks")).put(orphan);
  const filtered = await confirmLuliExport(true, async ({ message }) => {
    check(message.includes("鸡肉饭") && message.includes("仅保存在本机"), "review unmatched task");
    return true;
  });
  check(!JSON.stringify(filtered).includes("test-photo") && (await mealTasks()).length === 1, "exclude unmatched photo");
  await clearAllUserData();
  await loadLuli();
  const other = await commitMeal({ ...meal, id: crypto.randomUUID() }, "confirm");
  const staleBackup = await confirmLuliExport(false, async ({ message }) => {
    check(message.includes("2 with photos"), "preview photos");
    const row = (await foodEntries.all()).find(item => item.id === other.entryId);
    await deleteMeal(row);
    return true;
  }).then(() => false, error => error.message === "Backup changed");
  check(staleBackup, "do not download an outdated preview");
  const remaining = (await exportLuli()).archive.data.mealTasks;
  check(remaining.length === 1 && remaining[0].draft.image === "test-photo", "surviving shared photo");
  return true;
}

async function nextMealAndReview() {
  const { foodEntries, prefs } = await import("./src/lib/db.js");
  const { shiftDate,todayIso } = await import("./src/lib/date.js");
  const { newMeal, commitMeal, mealTasks, withFood, withLines, portion, mealFromText, minor } =
    await import("./src/features/diary/meal-task.js");
  const { updateWeek, weekStats } = await import("./src/features/fitness/weekly-review.js");
  const { markCoverage } = await import("./src/features/diary/coverage.js");
  const { exportLuli, previewLuli } = await import("./src/features/settings/luli-archive.js");
  const { planOn } = await import("./src/features/fitness/history.js");
  const check = (ok,message) => { if (!ok) throw new Error(message); };
  const rejected = promise => promise.then(() => false, () => true);
  const today = todayIso();
  const row = {id:crypto.randomUUID(), name:"午餐", date:today, time:"12:00", mealType:"lunch",
    calories:1040, proteinG:10, carbsG:20, fatG:30, source:"manual"};
  await foodEntries.put(row);
  const total = async () => (await foodEntries.byDate(today)).reduce((n,e) => n+e.calories,0);
  const input = newMeal();
  const food = withLines({...row, name:"豆腐饭"},[
    { name:"配菜",calories:400,proteinG:20,carbsG:10,fatG:20,servingSizeGrams:300 },
    { name:"米饭",calories:180,proteinG:2,carbsG:40,fatG:1,servingSizeGrams:150 },
  ]);
  input.draft = withFood({...input.draft, menu:[{label:"豆腐饭"}], selected:0, budget:"30", price:"26",checked:true},food);
  const planned = await commitMeal(input,"plan");
  check(await total() === 1040 && planned.draft.budget === "" && minor("26 起") === null,"pending/menu");
  const edit = {...planned, draft:portion(planned.draft,1,0.5)};
  const [first,second] = await Promise.all([commitMeal(edit,"confirm"),commitMeal(edit,"confirm")]);
  check(first.entryId === second.entryId && await total() === 1530,"same generation");
  check(await rejected(commitMeal(edit,"confirm","second-tab")),"stale revision");
  const undo = await commitMeal(first,"undo");
  check(undo.draft.calories === 580 && await total() === 1040,"undo restores original plan");
  const again = await commitMeal(undo,"confirm");
  check(again.entryId !== first.entryId && await total() === 1620,"fresh id");
  const [yesterday] = await mealFromText("帮我记一下，昨晚吃了牛肉面。以后点面都别放香菜。");
  check(yesterday.draft.preference?.key === "点面时的香菜" && yesterday.draft.date === shiftDate(today,-1),"split");
  yesterday.draft.preference = null;
  const note = await commitMeal(yesterday,"note");
  check(await rejected(markCoverage(note.date,"complete")) && await total() === 1620,"note only");
  const logged = await commitMeal({...note,draft:withFood(note.draft,{...row,name:"牛肉面",calories:620})},"confirm");
  const half = (await mealFromText("刚才那份吃了一半")).find(t => t.entryId === logged.entryId);
  check(half.draft.calories === 310 && (await commitMeal(half,"confirm")).date === note.date,"correct yesterday");
  const starter = { trainingDays:[1,3,5],sessionMinutes:40,title:"常规",instructions:"步行" };
  await prefs.completeWelcome(starter);
  await updateWeek(await prefs.schedule(),"adopt",today);
  const start = shiftDate(today,8-(new Date(today+"T12:00:00").getDay()||7));
  await updateWeek(await prefs.schedule(),"hotel",start);
  await updateWeek(await prefs.schedule(),"single",shiftDate(start,1));
  await prefs.updateFitnessPlan(starter,{...starter, sessionMinutes:30});
  const schedule = await prefs.schedule();
  const minutes = offset => planOn(schedule.versions,shiftDate(start,offset)).sessionMinutes;
  check(minutes(1) === 15 && minutes(3) === 20 && minutes(7) === 30,"layered plans");
  const monday = "2026-12-07";
  const days = [0,1,2,3,4,5,6].map(i => shiftDate(monday,i));
  const history = { versions:[{revision:1,content:starter,source:"edit",validFrom:monday,validTo:null}],
    completed:new Map([days[0],days[4]].map(day => [day,{sessionId:day+":1",planRevision:1}])), feedback:new Map() };
  const stats = () => weekStats(history,monday,days[6],days.slice(0,4).map(date => ({...row,date})),
    days.slice(0,3).map(date => ({date,status:"complete"})),[{stage:"note",date:days[4]}]);
  const before = stats();
  history.feedback.set(days[2],{ id:days[2]+":1",outcome:"未练",reason:"加班",planRevision:1 });
  const after = stats();
  check(before.average === 1040 && before.complete === 3 && before.unknown === 2 && before.partial === 2 &&
    before.due === 3 && after.due === 3 && after.finished === 2 && after.feedback === 1,"weekly denominators");
  const file = JSON.parse(JSON.stringify(await exportLuli()));
  const preview = await previewLuli(file);
  await preview.restore();
  check((await mealTasks()).length === 2 && await rejected(commitMeal(again,"undo","stale-restore")),"restore");
  return true;
}

async function nutritionSafety() {
  const db = await import("./src/lib/db.js");
  const { savePlanDraft, confirmPlan } = await import("./src/lib/coach-plan.js");
  const { todayIso } = await import("./src/lib/date.js");
  const draft = { title: "Plan", instructions: "Walk", trainingDays: [1], sessionMinutes: 20,
    nutrition: { calories: 2000, proteinG: 120, carbsG: 245, fatG: 60, guidance: "Meals" } };
  const extreme = { ...draft, nutrition: { calories: 100, proteinG: 5, carbsG: 11, fatG: 4, guidance: "Meals" } };
  const rejected = promise => promise.then(() => false, () => true);
  if (!await rejected(savePlanDraft(extreme))) throw new Error("extreme draft");
  const first = await savePlanDraft(draft);
  await confirmPlan(first.coachPlanDraft, draft, first.planProposal.id);
  await db.profile.save({ sex: "male", heightCm: 180, weightKg: 80, age: 30, activityLevel: "moderate" });
  const low = { ...draft, nutrition: { ...draft.nutrition, calories: 1200, proteinG: 60, carbsG: 150, fatG: 40 } };
  if (!await rejected(savePlanDraft(low))) throw new Error("profile-specific lower bound");
  const second = await savePlanDraft(draft);
  const before = await db.prefs.load();
  for (const edited of [extreme, low]) {
    for (const through of [null, todayIso()]) {
      const message = { id: crypto.randomUUID(), role: "assistant", text: "success" };
      if (!await rejected(confirmPlan(second.coachPlanDraft, edited, second.planProposal.id, [message], through))) {
        throw new Error("extreme confirmation");
      }
    }
  }
  return (await db.prefs.load()).planRevision === before.planRevision && !(await db.chat.load()).length;
}

async function boundedDiaryReads() {
  const { foodEntries, favorites, rawStore, prefs } = await import("./src/lib/db.js");
  const { todayIso, shiftDate } = await import("./src/lib/date.js");
  const { quickRelogRows, quickRelogRowsFrom } = await import("./src/lib/saved-meals.js");
  const { scanGaps } = await import("./src/lib/fill-gaps.js");
  const { currentGapScan } = await import("./src/components/fill-gaps-view.js");
  const { mealFromText } = await import("./src/features/diary/meal-task.js");
  const { loadWeek, weekStats } = await import("./src/features/fitness/weekly-review.js");
  const { mealComparison } = await import("./src/features/diary/meal-graph.js");
  const check = (ok, label) => { if (!ok) throw new Error(label); };
  const equal = (x, y, label) => check(JSON.stringify(x) === JSON.stringify(y), label);
  const today = todayIso();
  const row = (id, date, name = id) => ({ id, date, name, mealType: "breakfast", time: "12:00",
    calories: 0, proteinG: 4, carbsG: 10, fatG: 2, source: "manual" });
  const moved = row("moved", shiftDate(today, 1));
  const past = row("past", shiftDate(today, -12));
  const rows = [moved, past, { ...row("plan", today), planned: true }, row("b", today), row("a", today),
    row("z", shiftDate(today, -48), "Cafe"), row("c", shiftDate(today, -40), "Café"),
    row("old", shiftDate(today, -120))];
  await foodEntries.putAll(rows);
  await favorites.put(row("fav", past.date));
  const all = await foodEntries.all();
  const windowRows = days => all.filter(e => Date.parse(e.date + "T" + e.time) >= Date.now() - days * 86400000);
  equal(await quickRelogRows(), quickRelogRowsFrom(windowRows(30), windowRows(90)), "relog ordering and plans");
  equal(await foodEntries.recentDatesExcept(today, 2), [moved.date, past.date], "distinct copy dates");
  equal(await currentGapScan(), scanGaps({ favorites: await favorites.all(),
    monthEntries: all.filter(e => e.date.startsWith(today.slice(0, 7))) }), "month scan and signature");
  const usual = await mealFromText("早餐照旧");
  check(usual.length === 5 && usual.every(t => t.draft.epoch && !t.draft.food.planned), "usual epoch");
  const rice = await mealFromText("家里一碗米饭 150 克");
  check(rice[0].draft.preference.value === "150克", "rice preference");

  const state = { enabled: true, mealLearning: "learn", mealTrial: "used" };
  const tasks = [
    { id: "shown", stage: "eaten", entryId: moved.id, shownAt: Date.parse(today + "T12:00"),
      date: moved.date, recommended: moved.name, draft: {}, updatedAt: 2 },
    { id: "linked", stage: "eaten", entryId: past.id, date: past.date, confirmedName: past.name,
      draft: { pick: "meal", identity: "same" }, selectedOffer: "meal", updatedAt: 1,
      offers: [{ id: "meal", day: past.date, mealType: past.mealType, learning: "learn", remove: false }] },
    { id: "old", stage: "closed", date: shiftDate(today, -120), offers: [{ trial: "used" }] },
  ];
  for (const offset of [-2, -3, -9, -10]) {
    for (const remove of [true, false]) {
      const date = shiftDate(today, offset);
      const note = { date, name: "汤面", mealType: "dinner", pick: "order", identity: "same", response: remove ? "forgot" : "ok" };
      tasks.push({ id: date + remove, date, stage: "note", note, draft: note, confirmedName: note.name,
        selectedOffer: "order", offers: [{ id: "order", day: date, mealType: "dinner", learning: "learn", remove }] });
    }
  }
  const store = await rawStore("mealTasks");
  await store.putAll(tasks);
  const ordered = await store.getAll();
  state.mealDecision = mealComparison(ordered, all, state, today).key;
  await (await rawStore("coachMemory")).put({ id: "state", state });
  const schedule = await prefs.schedule();
  const start = shiftDate(today, -6);
  const expected = weekStats(schedule, start, today, all, [], ordered);
  const comparison = mealComparison(ordered, all, state, today);
  check(expected.executed === 1 && comparison.eligible && !comparison.available, "cross-week and used trial fixture");
  equal(await loadWeek(schedule, start, today), { ...expected, comparison, state }, "cross-week links and lifetime trial");
  const half = await mealFromText("刚才吃了一半");
  check(half[0].id === "linked" && half.every(t => t.entryRevision === 1) &&
    new Set(half.map(t => t.entryId)).size === half.length, "tracked and legacy corrections");
  return true;
}

async function migrate() {
  const draft = { title: "训练", instructions: "步行", trainingDays: [1, 3], sessionMinutes: 20 };
  await new Promise((resolve, reject) => {
    const open = indexedDB.open("chompass-pwa", 10);
    open.onerror = () => reject(open.error);
    open.onupgradeneeded = () => {
      const names = ["foodEntries", "weights", "bodyFat", "measurements", "water", "profile", "keys", "prefs",
        "chat", "favorites", "recipes", "dailyNotes", "nicotine", "caffeine", "goalJournal", "untrackedDays",
        "bodyComposition", "coachMemory"];
      for (const name of names) {
        const keyPath = ["goalJournal", "untrackedDays"].includes(name) ? "date" : "id";
        open.result.createObjectStore(name, { keyPath }).createIndex("date", "date");
      }
      const when = "2025-01-01T00:00:00.000Z";
      // A fixture-only constraint lets the draft write fail after the reply is queued.
      open.transaction.objectStore("prefs").createIndex("uniqueDraft", "coachPlanDraft.title", { unique: true });
      open.transaction.objectStore("prefs").put({ id: "singleton", coachPlanDraft: draft,
        fitnessCompletedDates: ["2024-01-01"], syncRevisions: {
        removed: { kind: "food", updatedAt: when, deletedAt: when },
        known: { kind: "water", updatedAt: when },
        "legacy-0511": { kind: "caffeine", updatedAt: when, deletedAt: when },
      } });
      // Tombstone at the end of the first page must not skip the next live key.
      const caffeine = open.transaction.objectStore("caffeine");
      for (let i = 0; i < 513; i++) {
        caffeine.put({ id: "legacy-" + String(i).padStart(4, "0"), date: "2024-01-01", kind: "coffee", mg: 10 });
      }
      for (const id of ["known", "missing"]) {
        open.transaction.objectStore("water").put({ id, date: "2024-01-01", amountMl: 120 });
      }
    };
    open.onsuccess = () => { open.result.close(); resolve(); };
  });
  const db = await import("./src/lib/db.js");
  const sync = await import("./src/lib/sync.js");
  const plan = await import("./src/lib/coach-plan.js");
  const marker = await (await db.rawStore("migrationState")).get("sync-v11");
  const caffeine = await db.rawStore("caffeine");
  if (await caffeine.get("legacy-0511") || !await caffeine.get("legacy-0512") ||
      !(await (await db.rawStore("entityRevisions")).get(["caffeine", "legacy-0512"]))?.recovered) {
    throw new Error("Migration lost a page boundary");
  }
  const doc = await sync.buildLocalSyncDocument();
  const legacy = await plan.confirmPlan(draft, draft, null).then(() => false, () => true);
  await plan.savePlanDraft(draft, undefined, undefined, null);
  return [marker.sourceVersion, marker.recovered, marker.migrated, doc.water.map(row => row.updated_at),
    doc.food_entries[0].deleted_at, legacy, Boolean((await db.prefs.load()).planProposal)];
}

async function fileImportsAndUndo() {
  const db = await import("./src/lib/db.js");
  const { importRecords, WriteConflict } = await import("./src/lib/sync-storage.js");
  const { importDiaryFile, importBodyFile } = await import("./src/features/settings/data-files.js");
  const { deleteMeal } = await import("./src/features/diary/meal-actions.js");
  const { exportDiary } = await import("./src/lib/chompass-core/diary-format.js");
  const { exportBodyMetrics } = await import("./src/lib/chompass-core/body-metrics-format.js");
  const check = (ok, label) => { if (!ok) throw new Error(label); };
  const date = "2026-11-30";
  const meal = { name: "test", id: "undo-test", date, time: "08:00", mealType: "breakfast",
    calories: 100, proteinG: 8, fatG: 4, carbsG: 8, source: "manual" };
  const records = { foodEntries: [meal], untrackedDays: [{ date, kcal: 400 }],
    weights: [{ id: "import-weight", date, weightKg: 60 }] };
  const connection = await db.getDatabase();
  const add = IDBObjectStore.prototype.add;
  IDBObjectStore.prototype.add = function (...args) {
    if (this.name === "commandReceipts") throw new DOMException("quota", "QuotaExceededError");
    return add.apply(this, args);
  };
  try {
    check(await importRecords(connection, records, "retry-import").then(() => false, () => true), "abort import");
  } finally {
    IDBObjectStore.prototype.add = add;
  }
  const find = async name => (await db.rawStore(name)).get(name === "weights" ? "import-weight" : date);
  check(!await find("weights") && !await find("untrackedDays") &&
    (await db.foodEntries.readVersioned(meal.id)).revision === 0, "partial import");
  const saved = await importRecords(connection, records, "retry-import");
  const replay = await importRecords(connection, records, "retry-import");
  check(saved.changed.length === 2 && saved.committedAt === replay.committedAt &&
    (await db.foodEntries.readVersioned(meal.id)).revision === 1, "import replay");
  const undo = await deleteMeal(meal);
  await undo();
  const undoAgain = await deleteMeal(meal);
  await db.foodEntries.put({ ...meal, name: "edited" });
  for (const action of [undoAgain, () => deleteMeal(meal)]) {
    check(await action().then(() => false, error => error instanceof WriteConflict), "stale diary action");
  }
  check((await db.foodEntries.readVersioned(meal.id)).entry.name === "edited", "stale undo");
  const input = doc => ({ files: [new File([JSON.stringify(doc)], "test.json")] });
  const body = exportBodyMetrics({ weights: [], bodyFat: [], measurements: [],
    bodyComposition: [{ id: "import-composition", date, boneMassKg: 2.8 }] });
  const status = {};
  await importBodyFile(input(body), status);
  check((await db.bodyComposition.all()).some(row => row.boneMassKg === 2.8), "body composition import");
  const diary = text => exportDiary({ entries: [], dateRange: { start: date, end: date }, notes: [{ date, text }] });
  await importDiaryFile(input(diary("original")), status);
  await importDiaryFile(input(diary("old file")), status);
  check((await db.dailyNotes.all()).some(row => row.date === date && row.text === "original"), "note merge");
  return true;
}

async function exerciseStorage() {
  const db = await import("./src/lib/db.js");
  const sync = await import("./src/lib/sync.js");
  const plan = await import("./src/lib/coach-plan.js");
  const all = async name => (await db.rawStore(name)).getAll();
  const check = (ok, label) => { if (!ok) throw new Error(label); };
  const rejected = async promise => promise.then(() => false, () => true);
  const sample = { name: "test", date: "2026-12-12", time: "08:00", mealType: "breakfast", calories: 100,
    proteinG: 8, fatG: 4, carbsG: 8, source: "manual" };
  const batch = Array.from({ length: 20 }, (_, i) => ({ ...sample, id: "item-" + i }));
  const results = await Promise.all(batch.map((entry, i) => db.foodEntries.put(entry, { operationId: "op-" + i })));
  const rows = await db.foodEntries.all();
  const revisions = (await all("entityRevisions")).filter(row => row.kind === "food" && !row.deletedAt);
  const receipts = await all("commandReceipts");
  check(rows.length === 20 && revisions.length === 20 && receipts.length === 20, "20 concurrent writes");
  const retry = await db.foodEntries.put(batch[0], { operationId: "op-0" });
  check(retry.committedAt === results[0].committedAt, "same receipt");
  check(await rejected(db.foodEntries.put(batch[1], { operationId: "op-0" })), "receipt mismatch");
  const epoch = async () => (await (await db.rawStore("collectionEpochs")).get("food")).epoch;
  const before = await epoch();
  check(await rejected(db.foodEntries.putAll([{ ...sample, id: "rolled-back" }, batch[0]].map(x => x),
    { operationId: "failed-batch", expectedEpoch: before - 1 })), "stale batch");
  const original = IDBObjectStore.prototype.add;
  IDBObjectStore.prototype.add = function (...args) {
    if (this.name === "commandReceipts") throw new DOMException("Injected quota failure", "QuotaExceededError");
    return original.apply(this, args);
  };
  try {
    check(await rejected(db.foodEntries.putAll([{ ...sample, id: "rolled-back" }, batch[0]])), "injected abort");
  } finally { IDBObjectStore.prototype.add = original; }
  check((await db.foodEntries.all()).length === 20 && await epoch() === before &&
    (await all("commandReceipts")).length === 20 &&
    (await db.foodEntries.readVersioned("rolled-back")).revision === 0, "batch rollback");

  await db.favorites.put(batch[1]);
  const stale = await sync.buildLocalSyncDocument();
  await db.foodEntries.delete(batch[1].id);
  await sync.importAndMergeSyncDocument(stale);
  const current = await sync.buildLocalSyncDocument();
  check(current.food_entries.find(row => row.id === batch[1].id).deleted_at && !current.favorites[0].deleted_at,
    "typed tombstone and stale sync");
  await db.weights.put({ id: "duplicate-1", date: "2026-12-12", weightKg: 65 });
  await db.weights.put({ id: "duplicate-2", date: "2026-12-12", weightKg: 65 });
  await sync.importAndMergeSyncDocument(await sync.buildLocalSyncDocument());
  check((await db.weights.all()).length === 1, "merged weight dedupe persisted");
  const draft = (await db.prefs.load()).coachPlanDraft;
  let saved = await plan.savePlanDraft(draft);
  const oldBaseline = await plan.planBaseline();
  await db.prefs.save({ fitnessPlan: { ...draft, sessionMinutes: 35 } });
  check(await rejected(plan.savePlanDraft(draft, undefined, oldBaseline)), "in-flight plan proposal");
  check(await rejected(plan.confirmPlan(draft, draft, saved.planProposal.id)), "plan conflict");
  saved = await plan.savePlanDraft(draft);
  await db.profile.save({ heightCm: 170, weightKg: 65 });
  check(await rejected(plan.confirmPlan(draft, draft, saved.planProposal.id)), "profile conflict");
  saved = await plan.savePlanDraft(draft);
  const id = saved.planProposal.id;
  const message = { id: crypto.randomUUID(), role: "assistant", text: "confirmed" };
  check(await rejected(plan.confirmPlan(draft, draft, id, [message, message])), "bad receipt");
  check((await db.prefs.load()).planProposal.id === id, "receipt failure retains draft");
  const confirm = () => plan.confirmPlan(draft, draft, id, [{ ...message, id: crypto.randomUUID() }]);
  const confirmed = await Promise.all([confirm(), confirm()]);
  check((await db.chat.load()).filter(item => item.text === message.text).length === 1, "one receipt");
  check(confirmed[0].receipt.committedAt === confirmed[1].receipt.committedAt &&
    (await db.prefs.load()).planRevision === 2, "plan retry");
  check(await rejected(plan.confirmPlan(draft, { ...draft, sessionMinutes: 50 }, id)), "plan operation mismatch");
  const { planOn } = await import("./src/features/fitness/history.js");
  const { shiftDate, todayIso } = await import("./src/lib/date.js");
  const today = todayIso();
  const initial = await db.prefs.schedule();
  check(initial.completed.get("2024-01-01").zone === null && initial.versions.length === 2, "legacy date precision");
  check(planOn(initial.versions, shiftDate(today, -1)) === null, "unknown historical plan");
  const temporary = { ...draft, sessionMinutes: 15, through: shiftDate(today, 1), expectedRevision: initial.revision };
  await db.prefs.updateFitnessPlan(initial.plan, temporary);
  check(await rejected(db.prefs.updateFitnessPlan(initial.plan, temporary)), "stale temporary change");
  await Promise.all([db.prefs.setFitnessCompleted(today, true), db.prefs.setFitnessCompleted(today, true)]);
  await db.prefs.updateFitnessPlan(initial.plan, { ...draft, sessionMinutes: 50 });
  const latest = await db.prefs.schedule();
  check(planOn(latest.versions, shiftDate(today, 1)).sessionMinutes === 15 &&
    planOn(latest.versions, shiftDate(today, 2)).sessionMinutes === 50, "exclusive temporary interval");
  check(planOn(latest.versions, today, latest.completed.get(today)).sessionMinutes === 15, "preserved workout");
  await db.prefs.setFitnessCompleted(today, false);
  const evidence = (await all("sessionCompletions")).filter(row => row.localDate === today);
  check(evidence.length === 1 && evidence[0].revokedAt && !evidence[0].activeDay, "revoke once");
  const meal = { ...draft, nutrition: { calories: 1800, proteinG: 120, carbsG: 195, fatG: 60, guidance: "出差" } };
  const temporaryDraft = await plan.savePlanDraft(meal);
  const proposal = temporaryDraft.planProposal.id;
  const priorProfile = JSON.stringify(await db.profile.load());
  const temporaryMeal = () => plan.confirmPlan(temporaryDraft.coachPlanDraft, meal, proposal, undefined, today);
  await Promise.all([temporaryMeal(), temporaryMeal()]);
  check(await rejected(plan.confirmPlan(temporaryDraft.coachPlanDraft, meal, proposal)), "changed scope retry");
  await db.prefs.setFitnessCompleted(today, true);
  const updated = await db.prefs.schedule();
  check(planOn(updated.versions, today).nutrition.calories === 1800 &&
    planOn(updated.versions, today, updated.completed.get(today)).sessionMinutes === 15 &&
    !planOn(updated.versions, shiftDate(today, 1)).nutrition &&
    updated.revision === latest.revision + 1 && JSON.stringify(await db.profile.load()) === priorProfile, "independent expiry");
  return [rows.length, revisions.length, receipts.length];
}

async function contextAndArchive(sample) {
  const { historySummary, recentMeasurements } = await import("./src/data/queries/coach-history.js");
  const { chat, prefs, rawStore, foodEntries, getDatabase, weights } = await import("./src/lib/db.js");
  const { prepareContext } = await import("./src/features/coach/context.js");
  const { exportLuli, previewLuli, requestDiagnostics } = await import("./src/features/settings/luli-archive.js");
  const { markCoverage } = await import("./src/features/diary/coverage.js");
  const { savePlanDraft, confirmPlan, confirmDetails, proposalGuard } = await import("./src/lib/coach-plan.js");
  const { todayIso } = await import("./src/lib/date.js");
  const check = (ok, label) => { if (!ok) throw new Error(label); };
  const rejected = promise => promise.then(() => false, () => true);
  const today = todayIso();
  const db = await getDatabase();
  await weights.put({ id: crypto.randomUUID(), date: "2025-01-01T00:00:00Z", weightKg: 65 });
  await weights.put({ id: crypto.randomUUID(), date: "2024-01-01T00:00:00Z", weightKg: 64 });
  const summary = await historySummary(db);
  const recent = await recentMeasurements(db, "weights", 1);
  check(summary.latestWeightKg === 65 && recent.length === 1 && recent[0].weightKg === 65 &&
    summary.diaryDays === new Set((await foodEntries.all()).map(row => row.date)).size, "indexed history");
  const input = { id: crypto.randomUUID(), role: "user", text: "上周复盘" };
  await chat.append([input]);
  const context = await prepareContext(input.text, input.id, []);
  await context.record(0, sample.budget, [], ["older"], []);
  await context.record(1, { ...sample.budget, textTokens: 4100 }, [], [], ["tool:get_food_entries:1"]);
  const manifests = await (await rawStore("contextManifests")).getAll();
  check(manifests.length === 2 && manifests[0].requestId !== manifests[1].requestId &&
    !JSON.stringify(manifests).includes(input.text), "per-request manifest");
  const first = manifests.find(row => row.round === 0);
  const keys = value => Object.keys(value).sort().join(",");
  check(keys(first) === keys(sample) && keys(first.dependencyRefs) === keys(sample.dependencyRefs) &&
    first.taskId === sample.taskId && first.schemaVersion === sample.schemaVersion &&
    first.attempt === sample.attempt && first.omissions[0].reason === sample.omissions[0].reason, "manifest contract");
  const report = await requestDiagnostics();
  check(report[1].sourceCount > 0 && !JSON.stringify(report).includes("tool:"), "redacted diagnostics");
  const draft = (await prefs.load()).fitnessPlan;
  const saved = await savePlanDraft(draft, undefined, context.baseline);
  await foodEntries.put({ id: crypto.randomUUID(), date: today, time: "12:00", calories: 0, name: "water" });
  check(await rejected(context.check()), "new row invalidates context");
  const { applyProposal } = await import("./src/lib/ai/coach.js");
  check(await rejected(applyProposal({ name: "propose_log_water", input: { amountMl: 120 } },
    { guard: proposalGuard(context.baseline) })), "stale water");
  check(await rejected(confirmDetails({ heightCm: 170 }, context.baseline)), "stale profile");
  check(await rejected(confirmPlan(saved.coachPlanDraft, draft, saved.planProposal.id)), "stale evidence blocks confirmation");
  check(await rejected(markCoverage(today, "fasted")), "inconsistent fast");
  await markCoverage(today, "complete");
  const refreshed = await prepareContext("记录", input.id, []);
  check(refreshed.prompt.includes('"completeDays":1'), "complete day missing");
  const file = JSON.parse(JSON.stringify(await exportLuli()));
  check(!JSON.stringify(file).includes("webdav"), "settings leaked into archive");
  check(await rejected(previewLuli({ ...file, digest: "broken" })), "damaged archive");
  const stale = await previewLuli(file);
  await chat.clear();
  check(await rejected(stale.restore()), "stale archive preview");
  const preview = await previewLuli(file);
  await preview.restore();
  check((await chat.load()).at(-1).id === input.id && !(await prefs.load()).planProposal &&
    (await (await rawStore("diaryCoverage")).get(today)).status === "complete", "archive round trip");
  check(await rejected(refreshed.check()), "restore invalidates previously open turn");
  check((await (await rawStore("contextManifests")).getAll()).length === 0, "clear diagnostics");
  return true;
}

async function webDav() {
  const { water } = await import("./src/lib/db.js");
  const sync = await import("./src/lib/sync.js");
  await sync.saveWebDavSettings({ url: "https://dav.invalid/doc", username: "fixture", password: "mock" });
  const original = window.fetch;
  const seen = [];
  const states = [];
  let mode, gets = 0;
  const remote = await sync.buildLocalSyncDocument();
  window.fetch = async (url, opts) => {
    if (url !== "https://dav.invalid/doc") throw new Error("unexpected URL");
    if (opts.method === "PUT") {
      seen.push(opts.headers["If-Match"] ?? opts.headers["If-None-Match"] ?? "unconditional");
      if (mode === "race") await water.put({ id: "during", date: "2026-12-12", amountMl: 200 });
      return new Response(null, { status: mode === "conflict" ? 412 : 201 });
    }
    if (mode === "race") return new Response(null, { status: 404 });
    const etag = mode === "weak" ? 'W/"w"' : '"' + (++gets) + '"';
    return new Response(JSON.stringify(remote), { headers: mode === "hidden" ? {} : { ETag: etag } });
  };
  try {
    for (mode of ["weak", "hidden", "conflict", "race", "success"]) {
      gets = 0;
      await sync.syncWebDavNow();
      const cfg = await sync.loadWebDavSettings();
      states.push(cfg.pendingReason);
      if (mode === "conflict" && cfg.lastSyncAt) throw new Error("conflict marked successful");
    }
    return { seen, states };
  } finally { window.fetch = original; }
}

async function competingEdit() {
  const { foodEntries } = await import("./src/lib/db.js");
  const { entry } = await foodEntries.readVersioned("item-0");
  return foodEntries.put({ ...entry, calories: 180 }, { expectedRevision: 1 })
    .then(() => "committed", error => error.constructor.name);
}

async function loadLegacyChat() {
  const { chat } = await import("./src/lib/db.js");
  return (await chat.load()).map(message => message.id);
}

async function appendChat() {
  const { chat } = await import("./src/lib/db.js");
  const message = { id: crypto.randomUUID(), role: "user", text: "same text" };
  await chat.append([message]);
  await chat.append([message]);
  return message.id;
}

async function checkChat() {
  const { chat, prefs, rawStore } = await import("./src/lib/db.js");
  const rows = await chat.load();
  const stale = rows[0];
  const rejected = async promise => promise.then(() => false, () => true);
  assertCondition(await rejected(chat.append([{ ...stale, text: "modified" }])), "ID reused with different input");
  assertCondition(await rejected(chat.append([{ role: "assistant", text: "stale" }], stale.id)), "stale reply");
  const { savePlanDraft } = await import("./src/lib/coach-plan.js");
  const before = (await prefs.load()).planProposal?.id;
  const draft = { title: "Walk", instructions: "Walk", trainingDays: [1], sessionMinutes: 20 };
  const message = { id: crypto.randomUUID(), role: "assistant", text: "draft" };
  assertCondition(await rejected(savePlanDraft(draft, undefined, undefined, undefined,
    { message, inputId: stale.id })), "stale plan reply");
  assertCondition((await prefs.load()).planProposal?.id === before, "stale draft was saved");
  assertCondition(JSON.stringify(rows) === JSON.stringify(await chat.load()), "aborted append");
  assertCondition(rows[0].localOnly && rows[0].memoryContextKey === "local" &&
    rows[0].image.base64 === "AQID", "legacy fields lost");
  const reply = { message, inputId: rows.at(-1).id };
  const settings = await rawStore("prefs");
  await settings.put({ id: "conflicting-draft", coachPlanDraft: draft });
  try {
    const error = await savePlanDraft(draft, undefined, undefined, undefined, reply).catch(reason => reason);
    assertCondition(error.name === "ConstraintError", "draft write failure");
  } finally { await settings.delete("conflicting-draft"); }
  assertCondition(JSON.stringify(rows) === JSON.stringify(await chat.load()) &&
    (await prefs.load()).planProposal?.id === before, "reply and draft rollback");
  const saved = await savePlanDraft(draft, undefined, undefined, undefined, reply);
  assertCondition((await prefs.load()).planProposal?.id === saved.planProposal.id &&
    (await chat.load()).at(-1).id === message.id, "reply and draft commit");
  await chat.append([{ role: "user", text: "new turn" }]);
  assertCondition(await rejected(savePlanDraft(draft, undefined, undefined, undefined, reply)) &&
    (await prefs.load()).planProposal?.id === saved.planProposal.id, "reply replay replaced the draft");
  await savePlanDraft(null);
  const additions = Array.from({ length: 41 }, (_, i) => ({ role: "assistant", text: String(i) }));
  const tail = await chat.append(additions);
  assertCondition(tail.length === 40 && tail[0].text === "1" && tail.at(-1).text === "40", "retention");
  assertCondition(new Set(tail.map(row => row.id)).size === 40, "missing reply IDs");
  await chat.clear();
  assertCondition(!(await chat.load()).length, "chat clear");
  return rows.map(row => row.id);

  function assertCondition(ok, label) {
    if (!ok) throw new Error(label);
  }
}

try {
  await cp(resolve(import.meta.dirname, "../../web/app"), site, { recursive: true });
  await writeFile(join(site, "test.html"), "<!doctype html><title>Local fixture</title>");
  await withBrowser(async ({ address, js, call, newTab, exists, click, wait }) => {
    const fixture = address + "/test.html";
    await call("Page.navigate", { url: fixture });
    await wait('document.title === "Local fixture"');
    assert.deepEqual(await evaluate(js, migrate), [10, 513, 3, ["2025-01-01T00:00:00.000Z", "2024-01-01T00:00:00Z"],
      "2025-01-01T00:00:00.000Z", true, true]);
    console.log("v10 migration, legacy draft review passed");
    assert.deepEqual(await evaluate(js, exerciseStorage), [20, 20, 20]);
    const other = await newTab(fixture);
    try {
      for (let i = 0; i < 100 && !await other.js('document.title === "Local fixture"'); i++) await sleep(40);
      const results = await Promise.all([evaluate(js, competingEdit), evaluate(other.js, competingEdit)]);
      assert.deepEqual(results.sort(), ["WriteConflict", "committed"]);
      await js(`(async () => {
        const { rawStore } = await import("./src/lib/db.js");
        await (await rawStore("chat")).put({ id: "singleton", messages: [
          { id: "original", role: "user", text: "kept", localOnly: true, memoryContextKey: "local", image: { base64: "AQID" } },
          { role: "assistant", text: "reply" }, { role: "assistant", text: "reply" },
        ] });
        return true;
      })()`);
      const [left, right] = await Promise.all([evaluate(js, loadLegacyChat), evaluate(other.js, loadLegacyChat)]);
      assert.deepEqual(left, right);
      assert.equal(left[0], "original");
      assert.ok(left.every(Boolean) && new Set(left).size === 3);
      const added = await Promise.all([evaluate(js, appendChat), evaluate(other.js, appendChat)]);
      assert.deepEqual((await evaluate(js, checkChat)).sort(), [...left, ...added].sort());
      console.log("Chat IDs, two-tab append, replay, stale replies, atomic draft rollback/commit, retention and clear passed");
    } finally { other.socket.close(); }
    console.log("20 rows, 20 revisions, 20 receipts, abort, cross-tab edit, tombstone and plan replay passed");
    assert.deepEqual(await evaluate(js, webDav), {
      seen: ['"1"', '"2"', '"3"', "*", '"1"'],
      states: ["weak_etag", "missing_etag", "conflict", "local_changes", null],
    });
    console.log("WebDAV validators, bounded conflicts and edit during PUT passed");
    const sample = JSON.parse(await readFile(new URL("../../testdata/parity/coach_memory/context-manifest.json", import.meta.url), "utf8"));
    assert.ok(await js("(" + contextAndArchive.toString() + ")(" + JSON.stringify(sample) + ")"));
    console.log("Context expiry, coverage, manifest isolation, stale restore and archive round trip passed");
    assert.ok(await evaluate(js, fileImportsAndUndo));
    console.log("Multi-store import abort, replay, composition, note merge and versioned undo passed");
    await js('import("./src/lib/db.js").then(db => db.clearAllUserData())');
    assert.ok(await evaluate(js, restoreAndDelete));
    console.log("Diary/Luli restore ordering, genuine repeats, legacy conflicts, deletion and photo undo passed");
    await js('import("./src/lib/db.js").then(db => db.clearAllUserData())');
    assert.ok(await evaluate(js, nextMealAndReview));
    console.log("Meal replay, portion, undo, note, correction, plan layers, week stats and restore passed");
    await js('import("./src/lib/db.js").then(db => db.clearAllUserData())');
    assert.ok(await evaluate(js, boundedDiaryReads));
    console.log("Bounded diary reads, stable ordering, cross-week links and lifetime trial passed");
    await js('import("./src/lib/db.js").then(db => db.clearAllUserData())');
    assert.ok(await evaluate(js, nutritionSafety));
    await js('import("./src/lib/db.js").then(db => db.clearAllUserData())');
    await call("Network.enable");
    await call("Network.setCacheDisabled", { cacheDisabled: true });
    await call("Page.navigate", { url: address });
    await wait(exists("welcome-view button"));
    await wait("!!navigator.serviceWorker.controller");
    await appendFile(join(site, "sw.js"), "\n// Fixture update\n");
    await js("navigator.serviceWorker.ready.then(r => r.update()).then(() => true)");
    await wait("navigator.serviceWorker.ready.then(r => !!r.waiting)");
    const first = await js("performance.timeOrigin");
    await click(".update-toast__reload");
    await wait("performance.timeOrigin !== " + first + " && !!document.querySelector('welcome-view button')");
    await call("Network.emulateNetworkConditions", { offline: true, latency: 0, downloadThroughput: 0, uploadThroughput: 0 });
    for (const lang of ["zh-CN", "en"]) {
      await js('import("./src/lib/db.js").then(db => db.prefs.save({uiLang:' + JSON.stringify(lang) + '}))');
      const previous = await js("performance.timeOrigin");
      await call("Page.reload", { ignoreCache: false });
      await wait("performance.timeOrigin !== " + previous + " && !!document.querySelector('welcome-view button')");
      await click("welcome-view button");
      await wait(exists("#coach-text"));
      await click('#bottom-nav a[href="#/home"]');
      await wait(exists("diary-view [data-week-pager] [aria-pressed=true]"));
      await click('#bottom-nav a[href="#/fitness"]');
      await wait(exists("fitness-plan-view #fitness-title"));
      assert.ok(await js("document.querySelector('#view').innerText.length > 5"));
      console.log(lang, "offline welcome, coach, home and fitness passed");
    }
  }, site);
} finally {
  await rm(site, { force: true, recursive: true, maxRetries: 3 });
}

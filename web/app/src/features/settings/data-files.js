// @ts-check
import {
  getDatabase, profile as profileStore, prefs, foodEntries, dailyNotes, goalJournal,
  untrackedDays, weights, bodyFat, measurements, bodyComposition,
} from "../../lib/db.js";
import { importRecords } from "../../lib/sync-storage.js";
import { dailyNoteIdFor } from "../../lib/chompass-core/models.js";
import { resolveNutritionDay } from "../fitness/history.js";
import { todayIso, shiftDate } from "../../lib/date.js";
import { t, getActiveLocale } from "../../lib/i18n/index.js";
import { downloadJson, downloadText } from "../../lib/download.js";
import { openConfirm } from "../../lib/ui/dialog.js";
import { diaryRows, prepareMealImport, describeImport } from "./meal-import.js";
import { exportDiary, importDiaryUntracked } from "../../lib/chompass-core/diary-format.js";
import { exportBodyMetrics, importBodyMetrics } from "../../lib/chompass-core/body-metrics-format.js";
import {
  exportDiaryMarkdown,
  exportDiaryCsv,
  exportBodyMetricsCsv,
} from "../../lib/chompass-core/export-text.js";

export async function exportDiaryFile(format = "json", range = "all") {
  const today = todayIso();
  const start = shiftDate(today, range === "month" ? -29 : range === "week" ? -6 : 0);
  const entries = range === "all" ? await foodEntries.all() : await foodEntries.between(start, today);
  const inRange = row => range === "all" || (row.date >= start && row.date <= today);
  const notes = format === "csv" ? [] : (await dailyNotes.all()).filter(inRange);
  const untracked = format === "json" ? (await untrackedDays.all()).filter(inRange) : [];
  const dateRange = { start: "", end: "" };
  for (const rows of [entries, notes, untracked]) {
    for (const { date } of rows) {
      if (!dateRange.start || date < dateRange.start) dateRange.start = date;
      if (date > dateRange.end) dateRange.end = date;
    }
  }
  if (format === "csv") {
    await downloadText(exportDiaryCsv(entries), `好好吃饭-Food-Diary-${dateRange.start}_to_${dateRange.end}.csv`, "text/csv");
    return;
  }
  const [prof, { versions }, journal] = await Promise.all([profileStore.load(), prefs.schedule(), goalJournal.all()]);
  /** @type {Record<string, import("../../lib/chompass-core/macro-plan.js").DayTargets>} */
  const targetsByDay = {};
  const dates = new Set([...entries, ...notes, ...untracked].map(row => row.date));
  for (const date of dates) {
    const { dayResolved } = resolveNutritionDay(versions, prof, journal, date, today);
    if (dayResolved) targetsByDay[date] = dayResolved.targets;
  }
  if (format === "md") {
    await downloadText(
      exportDiaryMarkdown(entries, dateRange, day => targetsByDay[day], notes),
      `好好吃饭-Food-Diary-${dateRange.start}_to_${dateRange.end}.md`,
      "text/markdown"
    );
    return;
  }
  const doc = exportDiary({ entries, targets: targetsByDay, dateRange, notes, untrackedDays: untracked });
  await downloadJson(doc, `好好吃饭-Food-Diary-${dateRange.start}_to_${dateRange.end}.json`);
}

export async function exportBodyFile(format = "json") {
  const [w, bf, m] = await Promise.all([weights.all(), bodyFat.all(), measurements.all()]);
  if (format === "csv") {
    await downloadText(exportBodyMetricsCsv({ weights: w, bodyFat: bf, measurements: m }), "好好吃饭-Body-Metrics.csv", "text/csv");
    return;
  }
  const doc = exportBodyMetrics({
    weights: w, bodyFat: bf, measurements: m, bodyComposition: await bodyComposition.all(),
  });
  await downloadJson(doc, `好好吃饭-Weight-Import.json`);
}

async function importFile(input, status, save) {
  const file = input.files?.[0];
  if (!file || input.disabled) return;
  input.disabled = true;
  try {
    const message = await save(JSON.parse(await file.text()));
    if (status) status.textContent = message;
  } catch (error) {
    const msg = error instanceof Error ? error.message : String(error);
    if (status) status.textContent = t("settings.data.import_failed_msg", { msg });
  } finally {
    input.value = "";
    input.disabled = false;
  }
}

export function importDiaryFile(input, status) {
  return importFile(input, status, async doc => {
    const db = await getDatabase();
    const entries = await diaryRows(doc);
    const { dates, kcalByDate } = importDiaryUntracked(doc);
    const notes = [];
    for (const { date, note } of doc.days ?? []) {
      if (typeof date !== "string" || !/^\d{4}-\d\d-\d\d$/.test(date) || shiftDate(date, 0) !== date) {
        throw new Error("Invalid diary date");
      }
      if (typeof note === "string" && note.trim()) {
        notes.push({ id: dailyNoteIdFor(date), date, text: note.trim().slice(0, 1000) });
      }
    }
    const plan = await prepareMealImport(db, entries);
    const zh = getActiveLocale().startsWith("zh");
    if ((plan.skipped || plan.conflicts) && !await openConfirm({
      title: zh ? "确认导入日记" : "Import diary?",
      message: describeImport(plan),
      confirmLabel: zh ? "确认导入" : "Import",
      cancelLabel: zh ? "取消" : "Cancel",
    })) return zh ? "已取消导入。" : "Import cancelled.";
    await importRecords(db, {
      foodEntries: plan.entries, dailyNotes: notes,
      untrackedDays: dates.map(date => ({ date, kcal: kcalByDate[date] ?? null })),
    }, undefined, plan);
    return zh ? '已写入 ' + plan.entries.length + ' 条，跳过 ' + plan.skipped + ' 条。' :
      t("settings.data.imported_entries", { count: plan.entries.length });
  });
}

export function importBodyFile(input, status) {
  return importFile(input, status, async doc => {
    const body = await importBodyMetrics(doc);
    await importRecords(await getDatabase(), body);
    return t("settings.data.imported_body", {
      weights: body.weights.length, bodyFat: body.bodyFat.length,
      measurements: body.measurements.length, composition: body.bodyComposition.length,
    });
  });
}

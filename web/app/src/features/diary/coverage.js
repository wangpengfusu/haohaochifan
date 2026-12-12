// @ts-check
import { getDatabase, rawStore } from "../../lib/db.js";
import { todayIso, shiftDate } from "../../lib/date.js";
import { commitAfterReads } from "../../../vendor/idb.js";

/** @param {string} date */
export async function coverageFor(date) {
  return (await rawStore("diaryCoverage")).get(date);
}

/** @param {string} date @param {string} status */
export async function markCoverage(date, status) {
  if (date > todayIso() || shiftDate(date, 0) !== date ||
      !["unknown", "complete", "partial", "fasted"].includes(status)) throw new Error("Invalid diary coverage");
  const tx = (await getDatabase()).transaction(["foodEntries", "diaryCoverage", "collectionEpochs", "mealTasks"], "readwrite");
  const epochs = tx.objectStore("collectionEpochs");
  return commitAfterReads(tx, [
    tx.objectStore("foodEntries").index("date").getAll(date), epochs.get("context"),
    tx.objectStore("mealTasks").index("date").getAll(date),
  ], (meals, current, tasks) => {
    if ((status === "complete" || status === "fasted") && tasks.some(task => task.stage === "note")) throw new Error("还有待补记录");
    const logged = meals.some(meal => !meal.planned);
    if ((logged && status === "fasted") || (!logged && status === "complete")) throw new Error("Diary changed");
    tx.objectStore("diaryCoverage").put({ date, status, source: "user", updatedAt: new Date().toISOString() });
    epochs.put({ ...current, scope: "context", epoch: (current?.epoch ?? 0) + 1 });
  });
}

/** @param {string} date @param {string} locale @param {boolean} logged @param {string} status */
export function coveragePicker(date, locale, logged, status) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) return "";
  const zh = locale.startsWith("zh");
  const labels = zh ? ["记录完整度", "未知", "部分记录", "记录完整", "全天禁食"] :
    ["Diary coverage", "Unknown", "Partial", "Complete", "Fasted"];
  const options = ["unknown", "partial", "complete", "fasted"].map((value, index) => {
    if (value === (logged ? "fasted" : "complete")) return "";
    return `<option value="${value}" ${value === status ? "selected" : ""}>${labels[index + 1]}</option>`;
  });
  return `<label class="settings-row">${labels[0]} <select data-coverage="${date}">${options.join("")}</select></label>`;
}

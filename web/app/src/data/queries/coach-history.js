// @ts-check
/** @param {IDBRequest<number>} request @returns {Promise<number>} */
function count(request) {
  return new Promise((resolve, reject) => {
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
}

/** @param {IDBIndex} index @returns {Promise<number>} */
function distinctDates(index) {
  const cursor = index.openKeyCursor(null, "nextunique");
  return new Promise((resolve, reject) => {
    let dates = 0;
    cursor.onsuccess = () => {
      if (!cursor.result) return resolve(dates);
      dates++;
      cursor.result.continue();
    };
    cursor.onerror = () => reject(cursor.error);
  });
}

/** @typedef {{date:string, weightKg?:number, bodyFatPercent?:number}} Measurement */

/** @param {IDBIndex} index @param {number} limit @returns {Promise<Measurement[]>} */
function latest(index, limit) {
  const cursor = index.openCursor(null, "prev");
  return new Promise((resolve, reject) => {
    /** @type {Measurement[]} */
    const entries = [];
    cursor.onsuccess = () => {
      if (!cursor.result) return resolve(entries);
      entries.push(cursor.result.value);
      if (entries.length >= limit) resolve(entries);
      else cursor.result.continue();
    };
    cursor.onerror = () => reject(cursor.error);
  });
}

/** @param {IDBDatabase} db @param {"weights"|"bodyFat"} name @param {number} limit */
export function recentMeasurements(db, name, limit) {
  const tx = db.transaction(name, "readonly");
  return latest(tx.objectStore(name).index("date"), Math.max(1, Math.min(100, Math.trunc(limit) || 30)));
}

/** All counts and the most recent weight belong to one read snapshot.
 * @param {IDBDatabase} db */
export async function historySummary(db) {
  const tx = db.transaction(["foodEntries", "weights", "bodyFat"], "readonly");
  const food = tx.objectStore("foodEntries");
  const weights = tx.objectStore("weights");
  const [diaryDays, foodEntries, weightEntries, bodyFatEntries, newest] = await Promise.all([
    distinctDates(food.index("date")), count(food.count()), count(weights.count()),
    count(tx.objectStore("bodyFat").count()), latest(weights.index("date"), 1),
  ]);
  return { diaryDays, foodEntries, weightEntries, bodyFatEntries, latestWeightKg: newest[0]?.weightKg ?? null };
}

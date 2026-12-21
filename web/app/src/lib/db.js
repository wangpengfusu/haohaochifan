// @ts-check
import { openDB, Store, commitAfterReads, wrapTransaction } from "../../vendor/idb.js";
import { migratePlans, readSchedule, saveVersion, setCompleted } from "../features/fitness/history.js";
import { migrateSyncStorage, writeTracked, writeBatch, clearTracked, readCollection, readVersioned, canonical } from "./sync-storage.js";
import {
  DEFAULT_OPTIONAL_NUTRIENT_GOALS,
  DEFAULT_HOME_TOP,
  DEFAULT_FOOD_CHIPS,
  DEFAULT_NUTRIENT_CARD_COUNT,
  DEFAULT_AVERAGES_SELECTION,
  ANDROID_PREF_DEFAULTS,
  migrateLegacyCaffeineLimit,
} from "./home-nutrients.js";

// Marketing hero (web/app/demo.html) runs the real app shell against a throwaway
// database (window.CHOMPASS_DEMO is set by demo.html before this module evaluates).
// Never seed demo data over real user data.
const DB_NAME =
  typeof window !== "undefined" && /** @type {any} */ (window).CHOMPASS_DEMO
    ? "chompass-pwa-demo"
    : "chompass-pwa";
const DB_VERSION = 15;

/** @type {Promise<IDBDatabase>|null} */
let dbPromise = null;

function openChompassDb() {
  return openDB(DB_NAME, DB_VERSION, (db, oldVersion, _newVersion, tx) => {
    if (oldVersion < 10) db.createObjectStore("coachMemory", { keyPath: "id" });
    if (oldVersion < 1) {
      db.createObjectStore("foodEntries", { keyPath: "id" }).createIndex("date", "date");
      db.createObjectStore("weights", { keyPath: "id" }).createIndex("date", "date");
      db.createObjectStore("bodyFat", { keyPath: "id" }).createIndex("date", "date");
      db.createObjectStore("measurements", { keyPath: "id" }).createIndex("date", "date");
      db.createObjectStore("water", { keyPath: "id" }).createIndex("date", "date");
      db.createObjectStore("profile", { keyPath: "id" });
      db.createObjectStore("keys", { keyPath: "id" });
    }
    if (oldVersion < 2) {
      if (!db.objectStoreNames.contains("prefs")) db.createObjectStore("prefs", { keyPath: "id" });
      if (!db.objectStoreNames.contains("chat")) db.createObjectStore("chat", { keyPath: "id" });
    }
    if (oldVersion < 3) {
      if (!db.objectStoreNames.contains("favorites")) db.createObjectStore("favorites", { keyPath: "id" });
      if (!db.objectStoreNames.contains("recipes")) db.createObjectStore("recipes", { keyPath: "id" });
    }
    if (oldVersion < 4) {
      if (!db.objectStoreNames.contains("dailyNotes")) {
        db.createObjectStore("dailyNotes", { keyPath: "id" }).createIndex("date", "date");
      }
      if (!db.objectStoreNames.contains("nicotine")) db.createObjectStore("nicotine", { keyPath: "id" }).createIndex("date", "date");
    }
    // Nicotine tracker landed after daily notes on the same DB version 4 (both
    // used v4 in their feature branches); devices already on v4 would skip the
    // upgrade block, so the nicotine store gets its own version bump.
    if (oldVersion < 5) {
      if (!db.objectStoreNames.contains("nicotine")) db.createObjectStore("nicotine", { keyPath: "id" }).createIndex("date", "date");
    }
    // Caffeine tracker (device-pass revision): own store, own version bump.
    if (oldVersion < 6) {
      if (!db.objectStoreNames.contains("caffeine")) db.createObjectStore("caffeine", { keyPath: "id" }).createIndex("date", "date");
    }
    // Per-day goal journal (Codeberg #60): entries keyed by ISO date, with the
    // deterministic per-day sync id (goalJournalIdFor) as `id` for sync merges.
    if (oldVersion < 7) {
      if (!db.objectStoreNames.contains("goalJournal")) {
        db.createObjectStore("goalJournal", { keyPath: "date" }).createIndex("date", "date");
      }
    }
    // Untracked days (#106): 5.2.0 shipped the store consumers without the
    // store or a version bump, so installs upgrading from v7 threw
    // NotFoundError on Home (#112). Own version bump, same pattern as
    // nicotine/caffeine above.
    if (oldVersion < 8) {
      if (!db.objectStoreNames.contains("untrackedDays")) {
        db.createObjectStore("untrackedDays", { keyPath: "date" }).createIndex("date", "date");
      }
    }
    // Scale composition metrics (bone / water / muscle / lean / visceral): own
    // store + own version bump, same pattern as the trackers above.
    if (oldVersion < 9) {
      if (!db.objectStoreNames.contains("bodyComposition")) {
        db.createObjectStore("bodyComposition", { keyPath: "id" }).createIndex("date", "date");
      }
    }
    if (oldVersion < 11) migrateSyncStorage(db, tx, oldVersion);
    if (oldVersion < 12) migratePlans(db, tx);
    if (oldVersion < 13) {
      db.createObjectStore("diaryCoverage", { keyPath: "date" });
      db.createObjectStore("contextManifests", { autoIncrement: true });
    }
    if (oldVersion < 15) {
      db.createObjectStore("mealTasks", { keyPath: "id" }).createIndex("date", "date");
      db.createObjectStore("trainingFeedback", { keyPath: "id" });
    }
    if (oldVersion < 14) {
      tx.objectStore("commandReceipts").createIndex("commandType", "receipt.commandType");
    }
  });
}

export async function getDatabase() {
  return db();
}

async function db() {
  if (!dbPromise) {
    dbPromise = openChompassDb().then(connection => {
      connection.onversionchange = () => {
        connection.close();
        dbPromise = null;
        window.dispatchEvent(new Event("chompass-upgrade"));
      };
      return connection;
    }).catch(error => {
      dbPromise = null;
      throw error;
    });
  }
  return dbPromise;
}

/** @param {string} storeName */
async function store(storeName) {
  return new Store(await db(), storeName);
}

/**
 * Raw access to a single object store's Store wrapper (bulk demo seeding,
 * diagnostics). Prefer the typed collections above in app code.
 * @param {string} storeName
 */
export async function rawStore(storeName) {
  return store(storeName);
}

export const foodEntries = {
  async readVersioned(id) {
    return readVersioned(await db(), "foodEntries", "food", id);
  },
  async putAll(entries, options = {}) {
    return writeBatch(await db(), "foodEntries", "food", entries.map(entry => ({ key: entry.id, entry })), options);
  },
  /** @param {import('./chompass-core/models.js').FoodEntry} entry */
  async put(entry, options = {}) {
    return writeTracked(await db(), "foodEntries", "food", entry.id, entry, options);
  },
  /** @param {string} id */
  async delete(id, options = {}) {
    return writeTracked(await db(), "foodEntries", "food", id, null, options);
  },
  /** @param {string} date ISO "YYYY-MM-DD" */
  async byDate(date) {
    return (await (await store("foodEntries")).getAllFromIndex("date", date)).filter(entry => !entry.planned);
  },
  /** @param {string} start @param {string} end */
  async between(start, end) {
    if (start > end) return [];
    return (await (await store("foodEntries")).getAllFromIndex("date", IDBKeyRange.bound(start, end))).filter(entry => !entry.planned);
  },
  /** Like all(), including planned rows and primary-key order for stable ties.
   * @param {IDBKeyRange} range */
  async allInDateRange(range) {
    const rows = await (await store("foodEntries")).getAllFromIndex("date", range);
    return rows.sort((a, b) => indexedDB.cmp(a.id, b.id));
  },
  /** @param {string} except @param {number} limit @returns {Promise<string[]>} */
  async recentDatesExcept(except, limit) {
    if (limit <= 0) return [];
    const tx = (await db()).transaction("foodEntries", "readonly");
    const request = tx.objectStore("foodEntries").index("date").openKeyCursor(null, "prevunique");
    const dates = [];
    request.onsuccess = () => {
      const cursor = request.result;
      if (!cursor) return;
      if (typeof cursor.key === "string" && cursor.key !== except) dates.push(cursor.key);
      if (dates.length < limit) cursor.continue();
    };
    await wrapTransaction(tx);
    return dates;
  },
  async all() {
    return (await store("foodEntries")).getAll();
  },
  async clear() {
    return clearTracked(await db(), "foodEntries", "food");
  },
};

export const favorites = {
  /** @param {import('./chompass-core/models.js').FoodEntry} entry */
  async put(entry) {
    return writeTracked(await db(), "favorites", "favorite", entry.id, entry);
  },
  /** @param {string} id */
  async delete(id) {
    return writeTracked(await db(), "favorites", "favorite", id);
  },
  async all() {
    return (await store("favorites")).getAll();
  },
  async clear() {
    return clearTracked(await db(), "favorites", "favorite");
  },
};

export const recipes = {
  /** @param {import('./chompass-core/models.js').Recipe} recipe */
  async put(recipe) {
    return writeTracked(await db(), "recipes", "recipe", recipe.id, recipe);
  },
  /** @param {string} id */
  async delete(id) {
    return writeTracked(await db(), "recipes", "recipe", id);
  },
  async all() {
    return (await store("recipes")).getAll();
  },
  /** @param {string} id */
  async get(id) {
    return (await store("recipes")).get(id);
  },
  async clear() {
    return clearTracked(await db(), "recipes", "recipe");
  },
};

export const weights = {
  async put(entry, options = {}) {
    return writeTracked(await db(), "weights", "weight", entry.id, entry, options);
  },
  async delete(id) {
    return writeTracked(await db(), "weights", "weight", id);
  },
  async all() {
    return (await store("weights")).getAll();
  },
  async clear() {
    return clearTracked(await db(), "weights", "weight");
  },
};

export const bodyFat = {
  async put(entry) {
    return writeTracked(await db(), "bodyFat", "bodyfat", entry.id, entry);
  },
  async delete(id) {
    return writeTracked(await db(), "bodyFat", "bodyfat", id);
  },
  async all() {
    return (await store("bodyFat")).getAll();
  },
  async clear() {
    return clearTracked(await db(), "bodyFat", "bodyfat");
  },
};

export const measurements = {
  async put(entry) {
    return writeTracked(await db(), "measurements", "measure", entry.id, entry);
  },
  async delete(id) {
    return writeTracked(await db(), "measurements", "measure", id);
  },
  async all() {
    return (await store("measurements")).getAll();
  },
  async clear() {
    return clearTracked(await db(), "measurements", "measure");
  },
};

export const bodyComposition = {
  /** @param {import("./chompass-core/models.js").BodyCompositionEntry} entry */
  async put(entry) {
    return writeTracked(await db(), "bodyComposition", "composition", entry.id, entry);
  },
  async delete(id) {
    return writeTracked(await db(), "bodyComposition", "composition", id);
  },
  async all() {
    return (await store("bodyComposition")).getAll();
  },
  async clear() {
    return clearTracked(await db(), "bodyComposition", "composition");
  },
};

export const water = {
  async put(entry, options = {}) {
    return writeTracked(await db(), "water", "water", entry.id, entry, options);
  },
  async delete(id) {
    return writeTracked(await db(), "water", "water", id);
  },
  /** @param {string} date */
  async byDate(date) {
    return (await store("water")).getAllFromIndex("date", date);
  },
  async all() {
    return (await store("water")).getAll();
  },
  async clear() {
    return clearTracked(await db(), "water", "water");
  },
};

export const nicotine = {
  /** @param {import("./chompass-core/models.js").NicotineEntry} entry */
  async put(entry) {
    return writeTracked(await db(), "nicotine", "nicotine", entry.id, entry);
  },
  async delete(id) {
    return writeTracked(await db(), "nicotine", "nicotine", id);
  },
  /** @param {string} date */
  async byDate(date) {
    return (await store("nicotine")).getAllFromIndex("date", date);
  },
  async all() {
    return (await store("nicotine")).getAll();
  },
  async clear() {
    return clearTracked(await db(), "nicotine", "nicotine");
  },
};

export const caffeine = {
  /** @param {import("./chompass-core/models.js").CaffeineEntry} entry */
  async put(entry) {
    return writeTracked(await db(), "caffeine", "caffeine", entry.id, entry);
  },
  async delete(id) {
    return writeTracked(await db(), "caffeine", "caffeine", id);
  },
  /** @param {string} date */
  async byDate(date) {
    return (await store("caffeine")).getAllFromIndex("date", date);
  },
  async all() {
    return (await store("caffeine")).getAll();
  },
  async clear() {
    return clearTracked(await db(), "caffeine", "caffeine");
  },
};

export const dailyNotes = {
  /** @param {import('./chompass-core/models.js').DailyNote} note */
  async put(note) {
    return writeTracked(await db(), "dailyNotes", "daily_note", note.id, note);
  },
  async delete(id) {
    return writeTracked(await db(), "dailyNotes", "daily_note", id);
  },
  /** @param {string} date */
  async byDate(date) {
    return (await store("dailyNotes")).getAllFromIndex("date", date);
  },
  async all() {
    return (await store("dailyNotes")).getAll();
  },
  async clear() {
    return clearTracked(await db(), "dailyNotes", "daily_note");
  },
};

/** Per-day goal journal (Codeberg #60). Entries carry both `date` (key)
 *  and the deterministic per-day sync id (goalJournalIdFor) for merges. */
export const goalJournal = {
  async snapshot() {
    return readCollection(await db(), "goalJournal", "goal_journal");
  },
  async replace(snapshot, updated) {
    const current = new Map(snapshot.rows.map(row => [row.date, row]));
    const next = new Map(updated.map(row => [row.date, row]));
    const changes = updated.filter(row => canonical(current.get(row.date)) !== canonical(row))
      .map(entry => ({ key: entry.date, entry }));
    for (const row of snapshot.rows) {
      if (!next.has(row.date)) changes.push({ key: row.date, entry: null });
    }
    return writeBatch(await db(), "goalJournal", "goal_journal", changes, { expectedEpoch: snapshot.epoch });
  },
  /** @param {import('./chompass-core/macro-plan.js').GoalJournalEntry & { id?: string }} entry */
  async put(entry) {
    return writeTracked(await db(), "goalJournal", "goal_journal", entry.date, entry);
  },
  async delete(id) {
    return writeTracked(await db(), "goalJournal", "goal_journal", id);
  },
  /** @returns {Promise<import('./chompass-core/macro-plan.js').GoalJournalEntry[]>} */
  async all() {
    return (await store("goalJournal")).getAll();
  },
  async clear() {
    return clearTracked(await db(), "goalJournal", "goal_journal");
  },
};

/** Per-day "not tracked" flags (#106). Rows carry the ISO `date` key and an
 *  optional rough `kcal` the user keeps for their own record. */
export const untrackedDays = {
  /** @param {{ date: string, kcal?: number|null }} row */
  async put(row) {
    return (await store("untrackedDays")).put(row);
  },
  /** @param {string} date */
  async delete(date) {
    return (await store("untrackedDays")).delete(date);
  },
  /** @returns {Promise<Array<{ date: string, kcal?: number|null }>>} */
  async all() {
    return (await store("untrackedDays")).getAll();
  },
  async clear() {
    return (await store("untrackedDays")).clear();
  },
};

const PROFILE_ID = "singleton";
const PREFS_ID = "singleton";
const CHAT_ID = "singleton";

async function writeProfile(value) {
  const tx = (await db()).transaction(["prefs", "profile"], "readwrite");
  const prefsStore = tx.objectStore("prefs");
  const body = tx.objectStore("profile");
  return commitAfterReads(tx, [prefsStore.get(PREFS_ID), body.get(PROFILE_ID)], (current, old) => {
    if (canonical(old) === canonical(value)) return;
    if (value) body.put(value);
    else body.delete(PROFILE_ID);
    prefsStore.put({ id: PREFS_ID, ...current, profileRevision: (current?.profileRevision ?? 0) + 1 });
  });
}

export const profile = {
  /** @param {import('./chompass-core/models.js').UserProfile} p */
  async save(p) {
    return writeProfile({ ...p, id: PROFILE_ID });
  },
  /** @returns {Promise<import('./chompass-core/models.js').UserProfile|undefined>} */
  async load() {
    return (await store("profile")).get(PROFILE_ID);
  },
  async clear() {
    return writeProfile(undefined);
  },
};

/**
 * @typedef {Object} OptionalNutrientGoals
 * @property {number|null} [sugarG]
 * @property {number|null} [addedSugarG]
 * @property {number|null} [fiberG]
 * @property {number|null} [saturatedFatG]
 * @property {number|null} [cholesterolMg]
 * @property {number|null} [sodiumMg]
 * @property {number|null} [potassiumMg]
 * @property {number|null} [transFatG]
 * @property {number|null} [calciumMg]
 * @property {number|null} [ironMg]
 * @property {number|null} [magnesiumMg]
 * @property {number|null} [zincMg]
 * @property {number|null} [vitaminAMcg]
 * @property {number|null} [vitaminCMg]
 * @property {number|null} [vitaminDMcg]
 * @property {number|null} [vitaminB12Mcg]
 * @property {number|null} [vitaminEMg]
 * @property {number|null} [vitaminKMcg]
 * @property {number|null} [folateMcg]
 * @property {number|null} [omega3G]
 * @property {number|null} [caffeineMg]
 */

/** @typedef {Object} AppPrefs
 * @property {boolean} [onboardingComplete]
 * @property {number} [planRevision]
 * @property {number} [profileRevision]
 * @property {{id: string, baseline: string, createdAt: string}|null} [planProposal]
 * @property {{stage:string,weightKg?:number|null,heightCm?:number|null,fatPercent?:number|null}} [coachGuide]
 * @property {{trainingDays:number[],sessionMinutes:number,paused?:boolean,title?:string,instructions?:string,nutrition?:import("./coach-plan.js").PlanNutrition|null}|null} [fitnessPlan]
 * @property {string[]} [fitnessCompletedDates]
 * @property {{trainingDays:number[],sessionMinutes:number,paused?:boolean,title:string,instructions:string,nutrition?:import("./coach-plan.js").PlanNutrition|null}|null} [coachPlanDraft]
 * @property {"system"|"light"|"dark"} [theme]
 * @property {string} [accent]
 * @property {"kg"|"lb"} [weightUnit]
 * @property {"cm"|"in"} [heightUnit]
 * @property {"kcal"|"kj"} [energyUnit] Display-only energy unit (Codeberg #100); storage stays kcal, never synced
 * @property {boolean} [showWater]
 * @property {boolean} [showNicotine]
 * @property {number} [nicotineDailyLimit]
 * @property {boolean} [showCaffeine]
 * @property {number} [caffeineDailyLimitMg] Legacy alias of `optionalNutrientGoals.caffeineMg` (pre-WS5); migrated once and never written again
 * @property {boolean} [showNotes]
 * @property {boolean} [coachTabEnabled] Hide the coach tab (Android parity; default true)
 * @property {boolean} [aiFeaturesEnabled] Master AI-features switch; off = no data to any LLM provider (default true)
 * @property {boolean} [allowInsecureHttp] Opt-in to send API keys over plain http:// to non-loopback custom endpoints (default false)
 * @property {"static"|"add_active"} [calorieGaugeMode]
 * @property {boolean} [calorieGaugeFullCredit] Add Active only: stack today's measured burn on the full goal instead of the sedentary split (off by default; Android parity)
 * @property {number} [waterGoalMl]
 * @property {boolean} [adaptiveGoals]
 * @property {"RECENTS"|"FREQUENT"|"FAVORITES"|"RECIPES"} [lastSavedMealsSegment]
 * @property {"recent"|"name"|"size"} [lastSavedMealsSort]
 * @property {boolean} [weekStartsOnMonday]
 * @property {"monday"|"sunday"|"saturday"} [weekStartDay]
 * @property {number} [mealBreakfastStart]
 * @property {number} [mealLunchStart]
 * @property {number} [mealDinnerStart]
 * @property {number} [mealSnackStart]
 * @property {{version?: number, meals?: Array<{id: string, label?: string, startMinutes?: number|null, enabled?: boolean}>}|null} [mealCatalog]
 * @property {number} [homeNutrientCardCount]
 * @property {string[]} [homeTopNutrients]
 * @property {string[]} [foodLogMacroChips]
 * @property {string[]} [caffeineQuickKinds] Diary caffeine +1 chips (unset = coffee/tea/energy)
 * @property {string[]} [nicotineQuickKinds] Diary nicotine +1 chips (unset = cigarette/vape/pouch)
 * @property {OptionalNutrientGoals} [optionalNutrientGoals]
 * @property {boolean} [foodCompanionEnabled] Send the last image separately for an optional Luli costume and origin story
 * @property {string} [userContext]
 * @property {boolean} [aiFallbackEnabled]
 * @property {string} [fallbackAiProvider]
 * @property {string} [fallbackAiModel]
 * @property {string} [primaryAiProvider]
 * @property {string} [openrouterReasoningEffort] "auto"|"low"|"medium"|"high" — OpenRouter thinking budget (auto = omit param)
 * @property {boolean} [mealConstituentsEnabled] Ask AI for optional meal ingredient rows (default true)
 * @property {boolean} [fillMissingRemindersEnabled] Show the fill-missing Home banner (default true)
 * @property {"gramsOnly"|"heuristic"|"aiCall"} [servingUnitInferenceMode] How to fill non-gram units when AI omits them
 * @property {Array<{id: string, date: string, name: string, calories: number}>} [manualActiveEntries] Local-only active burn logs
 * @property {boolean} [showFasting] Optional local-only intermittent-fasting timer (off by default)
 * @property {number} [fastingGoalHours] Goal fast length in hours; 16 by default (16:8 protocol), 0 = no goal
 * @property {number} [fastingEatHours] Eating-window length in hours; 8 by default (16:8 protocol), 0 = not configured
 * @property {boolean} [fastingAutoWindows] Auto-cycle: fast starts when the eating window closes, ends at the goal
 * @property {number} [fastingStartHour] Daily fast-start clock hour (0-23, default 20)
 * @property {number} [fastingStartMinute] Daily fast-start clock minute (0-59)
 * @property {boolean} [fastingAutoStarted] The running fast was started by the auto-cycle (no manual buttons)
 * @property {number|null} [fastingStartedAt] Epoch millis the running fast started; null = idle
 * @property {number|null} [fastingLastEndedAt] Epoch millis the last completed fast ended
 * @property {number|null} [fastingLastFastStartedAt] Epoch millis the last completed fast started
 * @property {boolean} [fastingGoalNotified] One-shot goal latch (alarm fire)
 * @property {string} [speechLang] BCP-47 tag for Web Speech (browser STT)
 * @property {string} [uiLang] UI locale id from locales.json (empty = auto-detect browser)
 * @property {string} [progressDefaultRangeId] Settings default Progress range (1W…All)
 * @property {boolean} [progressNutrientAverages] Progress nutrient averages (off by default)
 * @property {string[]} [progressNutrientAveragesSelection] Which non-macro nutrients Progress averages (#75)
 * @property {boolean} [progressShowGoalRule] Show the goal line in the Progress weight chart (on by default)
 * @property {string[]} [progressHiddenTrackedItems] Tracker rows hidden on Progress (#154)

 * @property {string} [progressRangeId] Last Progress range chip selection (unset until first pick)
 * @property {{ url?: string, username?: string, password?: string, etag?: string|null, lastSyncAt?: string|null, autoSync?: boolean, autoSyncDay?: string|null, pendingReason?: string|null, syncedEpoch?: number }} [webdav]
 */

export const DEFAULT_PREFS = /** @type {AppPrefs} */ ({
  onboardingComplete: false,
  fitnessPlan: null,
  fitnessCompletedDates: [],
  theme: "system",
  accent: "green",
  weightUnit: "kg",
  heightUnit: "cm",
  energyUnit: "kcal",
  showWater: ANDROID_PREF_DEFAULTS.showWater,
  showNicotine: ANDROID_PREF_DEFAULTS.showNicotine,
  nicotineDailyLimit: ANDROID_PREF_DEFAULTS.nicotineDailyLimit,
  showCaffeine: ANDROID_PREF_DEFAULTS.showCaffeine,
  showNotes: ANDROID_PREF_DEFAULTS.showNotes,
  coachTabEnabled: true,
  aiFeaturesEnabled: true,
  foodCompanionEnabled: false,
  allowInsecureHttp: ANDROID_PREF_DEFAULTS.allowInsecureHttp,
  calorieGaugeMode: "static",
  calorieGaugeFullCredit: false,
  waterGoalMl: ANDROID_PREF_DEFAULTS.waterGoalMl,
  adaptiveGoals: false,
  lastSavedMealsSegment: "RECENTS",
  lastSavedMealsSort: "recent",
  weekStartsOnMonday: true,
  weekStartDay: "monday",
  mealBreakfastStart: 5 * 60,
  mealLunchStart: 11 * 60,
  mealDinnerStart: 15 * 60,
  mealSnackStart: 21 * 60,
  mealCatalog: null,
  homeNutrientCardCount: DEFAULT_NUTRIENT_CARD_COUNT,
  homeTopNutrients: [...DEFAULT_HOME_TOP],
  foodLogMacroChips: [...DEFAULT_FOOD_CHIPS],
  optionalNutrientGoals: { ...DEFAULT_OPTIONAL_NUTRIENT_GOALS },
  userContext: "",
  aiFallbackEnabled: false,
  fallbackAiProvider: "",
  fallbackAiModel: ANDROID_PREF_DEFAULTS.fallbackAiModel,
  primaryAiProvider: "bailian",
  openrouterReasoningEffort: ANDROID_PREF_DEFAULTS.openrouterReasoningEffort,
  mealConstituentsEnabled: true,
  fillMissingRemindersEnabled: true,
  servingUnitInferenceMode: "gramsOnly",
  manualActiveEntries: [],
  showFasting: false,
  fastingGoalHours: 16,
  fastingEatHours: 8,
  fastingAutoWindows: true,
  fastingStartHour: 20,
  fastingStartMinute: 0,
  fastingAutoStarted: false,
  fastingStartedAt: null,
  fastingLastEndedAt: null,
  fastingLastFastStartedAt: null,
  fastingGoalNotified: false,
  speechLang: "",
  uiLang: "",
  progressNutrientAverages: false,
  progressDefaultRangeId: "1W",
  progressNutrientAveragesSelection: DEFAULT_AVERAGES_SELECTION,
  progressShowGoalRule: true,
  progressHiddenTrackedItems: [],


});

/** @returns {AppPrefs} */
function normalizePrefs(row) {
  if (!row) return { ...DEFAULT_PREFS, optionalNutrientGoals: { ...DEFAULT_OPTIONAL_NUTRIENT_GOALS } };
  const { id: _id, ...rest } = row;
  const merged = { ...DEFAULT_PREFS, ...rest, primaryAiProvider: "bailian", aiFallbackEnabled: false, fallbackAiProvider: "" };
  merged.optionalNutrientGoals = {
    ...DEFAULT_OPTIONAL_NUTRIENT_GOALS,
    ...(rest.optionalNutrientGoals || {}),
  };
  // WS5 one-time migration: the tracker's legacy daily-limit pref
  // (caffeineDailyLimitMg) was an alias of optionalNutrientGoals.caffeineMg
  // and the two could disagree. A customized legacy value wins once over the
  // still-default goal, then the key is dropped and never written again —
  // the Goals & Nutrition caffeine goal is the single daily-max knob.
  merged.optionalNutrientGoals = migrateLegacyCaffeineLimit(merged.optionalNutrientGoals, rest.caffeineDailyLimitMg);
  delete merged.caffeineDailyLimitMg;
  return merged;
}

/** @param {(current:AppPrefs, tx: IDBTransaction) => AppPrefs} update */
async function writePlanPrefs(update) {
  const tx = (await db()).transaction(["prefs", "planRevisions"], "readwrite");
  const preferences = tx.objectStore("prefs");
  return commitAfterReads(tx, [preferences.get(PREFS_ID)], raw => {
    const next = update(normalizePrefs(raw), tx);
    preferences.put({ ...next, id: PREFS_ID });
    return next;
  });
}

export const prefs = {
  async schedule() {
    return readSchedule(await db());
  },
  /** @returns {Promise<AppPrefs>} */
  async load() {
    const preferences = await store("prefs");
    const row = await preferences.get(PREFS_ID);
    if (row && Object.hasOwn(row, "caffeineDailyLimitMg")) {
      const updated = await preferences.update(PREFS_ID, latest => ({id: PREFS_ID, ...normalizePrefs(latest)}));
      return normalizePrefs(updated);
    }
    return normalizePrefs(row);
  },
  /** @param {NonNullable<AppPrefs["fitnessPlan"]>} defaultPlan */
  async completeWelcome(defaultPlan) {
    await writePlanPrefs((current, tx) => {
      const next = { ...current, onboardingComplete: true };
      if (!current.fitnessPlan && !current.onboardingComplete) {
        next.fitnessPlan = defaultPlan;
        next.planRevision = (current.planRevision ?? 0) + 1;
        saveVersion(tx, next, "welcome");
      }
      return next;
    });
  },
  /** @param {string} date @param {boolean} completed @param {number} [expectedRevision] */
  async setFitnessCompleted(date, completed, expectedRevision) {
    return setCompleted(await db(), date, completed, expectedRevision);
  },
  /**
   * @param {AppPrefs["fitnessPlan"]} expected
   * @param {{trainingDays: number[], sessionMinutes: number, title: string, instructions: string, through?:string, expectedRevision?:number}} changes
   */
  async updateFitnessPlan(expected, { trainingDays, sessionMinutes, title, instructions, through, expectedRevision }) {
    if (!trainingDays.length || new Set(trainingDays).size !== trainingDays.length ||
        trainingDays.some(day => !Number.isInteger(day) || day < 1 || day > 7) ||
        !Number.isInteger(sessionMinutes) || sessionMinutes < 10 || sessionMinutes > 180 ||
        !title.trim() || !instructions.trim() ||
        title.length > 100 || instructions.length > 5000) throw new Error("Invalid fitness plan");
    const row = await writePlanPrefs((current, tx) => {
      if (!current.fitnessPlan || canonical(current.fitnessPlan) !== canonical(expected) ||
          (expectedRevision !== undefined && expectedRevision !== (current.planRevision ?? 0))) {
        throw new Error("The plan changed. Reopen the editor to try again.");
      }
      const edited = { ...current.fitnessPlan, trainingDays: [...trainingDays].sort(), sessionMinutes,
        title: title.trim(), instructions: instructions.trim() };
      const next = { ...current, planRevision: (current.planRevision ?? 0) + 1 };
      if (through) {
        saveVersion(tx, next, "temporary", { ...edited, nutrition: null }, through);
      } else {
        if (canonical(edited) === canonical(current.fitnessPlan)) return current;
        next.fitnessPlan = edited;
        saveVersion(tx, next, "edit");
      }
      return next;
    });
    return row.fitnessPlan;
  },
  /** @param {Partial<AppPrefs>} patch */
  async save(patch) {
    await writePlanPrefs((current, tx) => {
      const next = { ...current, ...patch, primaryAiProvider: "bailian", aiFallbackEnabled: false, fallbackAiProvider: "" };
      next.planRevision = (current.planRevision ?? 0) + Number(canonical(next.fitnessPlan) !== canonical(current.fitnessPlan));
      if (next.planRevision !== (current.planRevision ?? 0)) saveVersion(tx, next, "settings");
      next.profileRevision = current.profileRevision;
      next.planProposal = current.planProposal;
      if (patch.optionalNutrientGoals) {
        next.optionalNutrientGoals = { ...current.optionalNutrientGoals, ...patch.optionalNutrientGoals };
      }
      return { id: PREFS_ID, ...next };
    });
  },
};

// The Web client retains the last 40 messages. Older singleton rows may lack
// identifiers, especially for assistant responses and plan receipts.
export const CHAT_LIMIT = 40;

/** @param {Array<{id?: string, role: string, text?: string}>} messages */
function identifyChatMessages(messages) {
  if (!Array.isArray(messages)) throw new Error("无法读取聊天记录。");
  const seen = new Set();
  return messages.map(message => {
    const id = message.id || crypto.randomUUID();
    if (typeof id !== "string" || seen.has(id)) throw new Error("聊天消息标识冲突。");
    seen.add(id);
    return { ...message, id };
  });
}

/** Synchronous transform for both single-store writes and plan-draft transactions. */
export function appendChatMessages(current, messages, expectedLastId = null) {
  const additions = identifyChatMessages(messages);
  const saved = identifyChatMessages(current ? current.messages : []);
  // Check the turn before deduplication. Other stores in this transaction
  // (such as the draft) must also reject a replay of an old response.
  if (expectedLastId !== null && saved.at(-1)?.id !== expectedLastId) {
    throw new Error("聊天记录已更新，请重新发送。");
  }
  for (const message of additions) {
    const existing = saved.find(item => item.id === message.id);
    if (existing) {
      if (canonical(existing) !== canonical(message)) throw new Error("聊天消息标识冲突。");
      continue;
    }
    saved.push(message);
  }
  return { ...current, id: CHAT_ID, messages: saved.slice(-CHAT_LIMIT) };
}

export const chat = {
  async load() {
    const history = await store("chat");
    const row = await history.get(CHAT_ID);
    if (!row) return [];
    if (row.messages.every(message => message.id)) return identifyChatMessages(row.messages);
    // Re-read under the write lock. Two tabs upgrading the same row must
    // observe the same generated IDs, including for repeated identical text.
    const migrated = await history.update(CHAT_ID, current => ({
      ...current, id: CHAT_ID, messages: identifyChatMessages(current ? current.messages : []),
    }));
    return migrated.messages;
  },
  /** @param {Parameters<typeof identifyChatMessages>[0]} messages */
  async save(messages) {
    return (await store("chat")).put({ id: CHAT_ID, messages: identifyChatMessages(messages) });
  },
  /** Append just this turn's additions to the latest committed history. */
  async append(messages, expectedLastId = null) {
    const row = await (await store("chat")).update(CHAT_ID, current =>
      appendChatMessages(current, messages, expectedLastId));
    return row.messages;
  },
  async clear() {
    const tx = (await db()).transaction(["chat", "contextManifests"], "readwrite");
    tx.objectStore("chat").delete(CHAT_ID);
    tx.objectStore("contextManifests").clear();
    await wrapTransaction(tx);
  },
};

/** Encrypted BYOK provider keys — see key-storage.js for the crypto. */
export const keys = {
  async put(record) {
    return (await store("keys")).put(record);
  },
  async get(id) {
    return (await store("keys")).get(id);
  },
  async delete(id) {
    return (await store("keys")).delete(id);
  },
  async all() {
    return (await store("keys")).getAll();
  },
  async clear() {
    return (await store("keys")).clear();
  },
};

export async function clearAllUserData() {
  const connection = await db();
  const names = Array.from(connection.objectStoreNames);
  const tx = connection.transaction(names, "readwrite");
  for (const name of names) tx.objectStore(name).clear();
  tx.objectStore("prefs").put({ id: PREFS_ID, onboardingComplete: false });
  await wrapTransaction(tx);
}

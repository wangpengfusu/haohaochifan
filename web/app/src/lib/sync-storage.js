// @ts-check
import { commitAfterReads } from "../../vendor/idb.js";
import { goalJournalIdFor, epochDayToIso } from "./chompass-core/macro-plan.js";
import * as format from "./chompass-core/sync-format.js";
import { mergeSyncDocuments, partitionLiveAndDeleted } from "./chompass-core/sync-merge.js";

// Store, revision kind, wire bucket, decoder. The wire format stays shared with Android.
/** @type {Array<[string, string, string, (rows: any[]) => any[]]>} */
const SYNC_COLLECTIONS = [
  ["foodEntries", "food", "food_entries", format.liveFoodEntriesFromSync],
  ["favorites", "favorite", "favorites", format.liveFoodEntriesFromSync],
  ["recipes", "recipe", "recipes", format.liveRecipesFromSync],
  ["weights", "weight", "weights", format.liveWeightsFromSync],
  ["bodyFat", "bodyfat", "body_fat", format.liveBodyFatFromSync],
  ["measurements", "measure", "measurements", format.liveMeasurementsFromSync],
  ["bodyComposition", "composition", "body_composition", format.liveBodyCompositionFromSync],
  ["water", "water", "water", format.liveWaterFromSync],
  ["dailyNotes", "daily_note", "daily_notes", format.liveDailyNotesFromSync],
  ["nicotine", "nicotine", "nicotine_entries", format.liveNicotineFromSync],
  ["caffeine", "caffeine", "caffeine_entries", format.liveCaffeineFromSync],
  ["goalJournal", "goal_journal", "goal_journal", format.liveGoalJournalFromSync],
];
const STORES = SYNC_COLLECTIONS.map(([name]) => name);
const SYNC_STORES = [...STORES, "entityRevisions", "collectionEpochs"];
const journal = "goal_journal";

export function canonical(value) {
  return JSON.stringify(value, (_, item) => {
    if (!item || typeof item !== "object" || Array.isArray(item)) return item;
    return Object.fromEntries(Object.keys(item).sort().map(key => [key, item[key]]));
  });
}

export async function payloadHash(value) {
  const data = new TextEncoder().encode(canonical(value));
  const hash = await crypto.subtle.digest("SHA-256", data);
  return Array.from(new Uint8Array(hash), byte => byte.toString(16).padStart(2, "0")).join("");
}

// Keep timestamps compatible with exportSyncDocument for pre-revision data.
function fallbackTime(kind, row) {
  switch (kind) {
    case "food":
    case "favorite": return row.date + "T" + row.time + ":00Z";
    case "weight":
    case "bodyfat":
    case "measure":
    case "composition": return row.date;
    case "recipe": return row.createdAt;
    case journal: return new Date(row.updatedAtMillis ?? 0).toISOString();
    default: return row.date + "T00:00:00Z";
  }
}

export function migrateSyncStorage(db, tx, sourceVersion) {
  const revisions = db.createObjectStore("entityRevisions", { keyPath: ["kind", "entityId"] });
  db.createObjectStore("collectionEpochs", { keyPath: "scope" });
  db.createObjectStore("commandReceipts", { keyPath: "operationId" });
  const migration = db.createObjectStore("migrationState", { keyPath: "migrationId" });
  const prefs = tx.objectStore("prefs");
  const read = prefs.get("singleton");
  read.onsuccess = () => {
    const known = new Map();
    for (const [key, old] of Object.entries(read.result?.syncRevisions ?? {})) {
      if (!old?.updatedAt) continue;
      const kind = old.kind ?? "food";
      const entityId = kind === journal && /^\d{4}-\d\d-\d\d$/.test(key) ? goalJournalIdFor(key) : key;
      const identity = kind + "/" + entityId;
      const previous = known.get(identity);
      if (!previous || old.updatedAt > previous.updatedAt ||
          (old.updatedAt === previous.updatedAt && old.deletedAt)) {
        known.set(identity, { ...old, kind, entityId, revision: 1 });
      }
    }
    for (const revision of known.values()) revisions.put(revision);
    if (read.result) {
      const { syncRevisions, ...remaining } = read.result;
      prefs.put(remaining);
    }
    let recovered = 0;
    let pending = SYNC_COLLECTIONS.length;
    for (const [name, kind] of SYNC_COLLECTIONS) {
      const store = tx.objectStore(name);
      const pageSize = 512;
      // Fetch bounded pages in primary-key order. Enqueue the next read inside
      // onsuccess to keep this entire migration in the upgrade transaction.
      function readPage(range) {
        const request = store.getAll(range, pageSize);
        request.onsuccess = () => {
          const rows = request.result;
          for (const row of rows) {
            const entityId = kind === journal ? goalJournalIdFor(row.date) : row.id;
            const existing = known.get(kind + "/" + entityId);
            if (!existing) {
              const updatedAt = fallbackTime(kind, row) ?? new Date(0).toISOString();
              revisions.put({ entityId, kind, revision: 1, updatedAt, deletedAt: null, recovered: true });
              recovered++;
            } else if (existing.deletedAt) {
              // Legacy journal rows are keyed by date, with UUID revisions.
              store.delete(kind === journal ? row.date : row.id);
            }
          }
          if (rows.length === pageSize) {
            const last = rows[rows.length - 1];
            readPage(IDBKeyRange.lowerBound(kind === journal ? last.date : last.id, true));
          } else if (--pending === 0) {
            migration.put({ migrationId: "sync-v11", sourceVersion, recovered, migrated: known.size, status: "completed" });
          }
        };
      }
      readPage(undefined);
    }
  };
}

export function bumpEpoch(store, previous, scope) {
  const epoch = (previous?.epoch ?? 0) + 1;
  store.put({ scope, epoch });
  return epoch;
}

export class WriteConflict extends Error {
  constructor() { super("记录已在其他页面修改，请重新打开后再保存。"); }
}

export function readVersioned(db, name, kind, key) {
  const tx = db.transaction([name, "entityRevisions"], "readonly");
  return commitAfterReads(tx, [
    tx.objectStore(name).get(key),
    tx.objectStore("entityRevisions").get([kind, key]),
  ], (entry, meta) => ({ entry, revision: meta?.revision ?? 0 }));
}

export function writeTracked(db, name, kind, key, entry = null, options = {}) {
  return writeBatch(db, name, kind, [{ key, entry, expectedRevision: options.expectedRevision }], options);
}

/** Hash before opening IndexedDB. A retry must use the same operationId and input. */
export async function writeBatch(db, name, kind, changes, options = {}) {
  if (!changes.length) return;
  const operationId = options.operationId ?? crypto.randomUUID();
  const inputs = structuredClone(changes);
  if (new Set(inputs.map(item => item.key)).size !== inputs.length) throw new Error("批次内有重复记录。");
  const hash = await payloadHash({ kind, inputs, expectedEpoch: options.expectedEpoch });
  const ids = inputs.map(item => kind === journal ? goalJournalIdFor(item.key) : item.key);
  const guard = options.guard;
  const stores = new Set([name, "entityRevisions", "collectionEpochs", "commandReceipts", ...(guard?.stores ?? [])]);
  const removed = new Set(inputs.filter(item => kind === "food" && !item.entry).map(item => item.key));
  if (kind === "food") stores.add("diaryCoverage");
  if (removed.size) stores.add("mealTasks");
  const tx = db.transaction([...stores], "readwrite");
  const revisions = tx.objectStore("entityRevisions");
  const epochs = tx.objectStore("collectionEpochs");
  const receipts = tx.objectStore("commandReceipts");
  const reads = [receipts.get(operationId), epochs.get(kind), epochs.get("sync"),
    ...ids.map(id => revisions.get([kind, id])), ...(guard?.reads(tx) ?? []),
    ...(kind === "food" ? ids.map(id => tx.objectStore(name).get(id)) : [])];
  return commitAfterReads(tx, reads, (prior, scope, sync, ...previous) => {
    if (prior) {
      if (prior.payloadHash !== hash) throw new WriteConflict();
      return prior.receipt;
    }
    if (kind === "food") {
      const coverage = tx.objectStore("diaryCoverage");
      const originals = previous.splice(-ids.length);
      inputs.forEach(({ entry }, index) => {
        const before = originals[index];
        if (before?.date) coverage.delete(before.date);
        if (entry?.date) coverage.delete(entry.date);
      });
    }
    guard?.verify(previous.slice(ids.length));
    if (options.expectedEpoch != null && (scope?.epoch ?? 0) !== options.expectedEpoch) throw new WriteConflict();
    const changed = inputs.map((input, index) =>
      writeChange(tx, name, kind, input, ids[index], previous[index]));
    if (removed.size) removeLinkedTasks(tx, removed, options.deletedTasks);
    guard?.afterWrite?.(tx, changed);
    bumpEpoch(epochs, scope, kind);
    bumpEpoch(epochs, sync, "sync");
    const receipt = { operationId, commandType: name, committedAt: new Date().toISOString(), changed };
    receipts.add({ operationId, payloadHash: hash, receipt });
    return receipt;
  });
}

// Scan only on deletion. The task date can differ from the edited diary date.
// Receipts retain only identifiers and a hash, so a delayed retry cannot recreate a deleted task.
function removeLinkedTasks(tx, deletedIds, undo) {
  const cursor = tx.objectStore("mealTasks").openCursor();
  cursor.onsuccess = () => {
    const row = cursor.result;
    if (!row) return;
    const task = row.value;
    if (task.stage === "eaten" && deletedIds.has(task.entryId)) {
      undo?.push(task);
      row.delete();
    }
    row.continue();
  };
}

export function writeChange(tx, name, kind, { key, entry, expectedRevision = undefined }, entityId, old) {
  if (expectedRevision != null && (old?.revision ?? 0) !== expectedRevision) throw new WriteConflict();
  const revision = (old?.revision ?? 0) + 1;
  const last = Date.parse(old?.updatedAt);
  const updatedAt = new Date(Math.max(Date.now(), Number.isFinite(last) ? last + 1 : 0)).toISOString();
  const store = tx.objectStore(name);
  if (entry == null) store.delete(key);
  else store.put(kind === journal ? { ...entry, id: entityId } : entry);
  tx.objectStore("entityRevisions").put({ kind, entityId, revision, updatedAt, deletedAt: entry == null ? updatedAt : null });
  return { kind, id: entityId, revision };
}

/** The settings file import must commit every collection, day flag and revision together. */
export async function importRecords(db, records, operationId = crypto.randomUUID(), foodPlan = null) {
  const input = structuredClone(records);
  const days = input.untrackedDays ?? [];
  const groups = [];
  const allowed = new Set(["foodEntries", "weights", "bodyFat", "measurements", "bodyComposition", "dailyNotes", "untrackedDays"]);
  if (Object.keys(input).some(name => !allowed.has(name))) throw new Error("Unsupported import collection");
  for (const [name, kind] of SYNC_COLLECTIONS) {
    if (!input[name]?.length) continue;
    // Old body files may repeat an ID. Preserve the last row, as sequential puts did.
    const rows = new Map(input[name].map(row => [row.id, row]));
    for (const key of rows.keys()) {
      if (typeof key !== "string" || !key) throw new Error("Missing record ID");
    }
    groups.push({ name, kind, rows });
  }
  if (!groups.length && !days.length && !foodPlan?.links.size) return;
  const hash = await payloadHash({ command: "import", input });
  const stores = ["entityRevisions", "collectionEpochs", "commandReceipts", ...groups.map(group => group.name)];
  if (days.length) stores.push("untrackedDays");
  if (input.foodEntries?.length) stores.push("diaryCoverage");
  const tx = db.transaction(stores, "readwrite");
  const revisions = tx.objectStore("entityRevisions");
  const epochs = tx.objectStore("collectionEpochs");
  const receipts = tx.objectStore("commandReceipts");
  const foodEpoch = foodPlan && epochs.get("food");
  const pending = groups.map(({ name, kind, rows }) => ({
    name, kind, scope: epochs.get(kind),
    changes: Array.from(rows, ([key, entry]) => ({ key, entry, old: revisions.get([kind, key]), before:kind === 'food' ? tx.objectStore(name).get(key) : null })),
  }));
  // These two requests run after all the revision reads, even on very large imports.
  return commitAfterReads(tx, [receipts.get(operationId), epochs.get("sync")], (prior, sync) => {
    if (prior) {
      if (prior.payloadHash !== hash) throw new WriteConflict();
      return prior.receipt;
    }
    const changed = [];
    if (foodPlan) {
      foodPlan.commit(tx, foodEpoch.result);
      if (foodPlan.links.size && !input.foodEntries?.length) bumpEpoch(epochs, foodEpoch.result, "food");
    }
    for (const { name, kind, scope, changes } of pending) {
      const count = changed.length;
      for (const { key, entry, old, before } of changes) {
        if (kind === "food") {
          if (before.result?.planned) throw new WriteConflict();
          const coverage = tx.objectStore("diaryCoverage");
          if (before.result?.date) coverage.delete(before.result.date);
          if (entry.date) coverage.delete(entry.date);
        }
        // Day notes have one deterministic ID per date. Keep existing notes and deletions.
        if (name === "dailyNotes" && old.result) continue;
        changed.push(writeChange(tx, name, kind, { key, entry }, key, old.result));
      }
      if (changed.length > count) bumpEpoch(epochs, scope.result, kind);
    }
    for (const day of days) tx.objectStore("untrackedDays").put(day);
    if (changed.length) bumpEpoch(epochs, sync, "sync");
    const receipt = { operationId, commandType: "import", committedAt: new Date().toISOString(), changed };
    receipts.add({ operationId, payloadHash: hash, receipt });
    return receipt;
  });
}

export function readCollection(db, name, kind) {
  const tx = db.transaction([name, "collectionEpochs"], "readonly");
  return commitAfterReads(tx, [tx.objectStore(name).getAll(), tx.objectStore("collectionEpochs").get(kind)],
    (rows, scope) => ({ rows, epoch: scope?.epoch ?? 0 }));
}

export async function clearTracked(db, name, kind) {
  const { rows, epoch } = await readCollection(db, name, kind);
  return writeBatch(db, name, kind, rows.map(row => ({ key: kind === journal ? row.date : row.id, entry: null })),
    { expectedEpoch: epoch });
}

function readSnapshot(tx, apply) {
  const reads = SYNC_STORES.map(name => tx.objectStore(name).getAll());
  return commitAfterReads(tx, reads, (...values) => {
    const rows = Object.fromEntries(SYNC_STORES.map((name, index) => [name, values[index]]));
    // Index once. Only deletions need a second pass to emit missing rows.
    const revisions = Object.create(null);
    const tombstones = Object.create(null);
    for (const revision of rows.entityRevisions) {
      const key = revision.kind + "/" + revision.entityId;
      revisions[key] = revision;
      if (revision.deletedAt) tombstones[key] = revision;
    }
    const doc = format.exportSyncDocument({ ...rows, revisions });
    format.appendTombstones(doc, tombstones);
    const epochs = Object.fromEntries(rows.collectionEpochs.map(row => [row.scope, row]));
    return apply(doc, revisions, epochs, rows.foodEntries);
  });
}

export function readSyncSnapshot(db) {
  const tx = db.transaction(SYNC_STORES, "readonly");
  return readSnapshot(tx, (document, _, epochs) => ({ document, epoch: epochs.sync?.epoch ?? 0 }));
}

/** Re-read and merge inside one write transaction. Skip local winners to preserve local-only fields. */
export function mergeRemoteSyncDocument(db, incoming) {
  format.parseSyncDocument(incoming);
  const tx = db.transaction([...SYNC_STORES, "diaryCoverage", "mealTasks"], "readwrite");
  return readSnapshot(tx, (local, revisions, epochs, foods) => {
    const existing = new Map(foods.map(row => [row.id,row]));
    const document = mergeSyncDocuments(local, incoming);
    const epochStore = tx.objectStore("collectionEpochs");
    let epoch = epochs.sync?.epoch ?? 0;
    let changed = false;
    for (const [name, kind, bucket, decode] of SYNC_COLLECTIONS) {
      const before = new Map(local[bucket].map(row => [row.id, row]));
      // Merging returns the winning input objects. A local winner needs no
      // serialization. Only equal clocks can have distinct but identical rows.
      const records = document[bucket].filter(row => {
        const previous = before.get(row.id);
        before.delete(row.id);
        if (previous === row) return false;
        return !previous || previous.updated_at !== row.updated_at || canonical(previous) !== canonical(row);
      });
      const removed = [...before.keys()];
      if (!records.length && !removed.length) continue;
      const { live, deletedIds } = partitionLiveAndDeleted(records);
      const store = tx.objectStore(name);
      for (const id of [...deletedIds, ...removed]) {
        const key = kind === journal ? dateForJournalId(id) : id;
        if (key == null) throw new Error("无效的目标日期。");
        store.delete(key);
      }
      const entries = decode(live);
      if (entries.length !== live.length) throw new Error("远端记录格式错误。");
      if (kind === "food") {
        const coverage = tx.objectStore("diaryCoverage");
        const deleted = new Set([...deletedIds, ...removed]);
        if (deleted.size) removeLinkedTasks(tx, deleted);
        for (const id of [...deletedIds,...removed,...entries.map(entry => entry.id)]) {
          const old = existing.get(id);
          if (old?.planned) throw new WriteConflict();
          if (old?.date) coverage.delete(old.date);
        }
        for (const food of entries) coverage.delete(food.date);
      }
      for (const entry of entries) store.put(kind === journal ? { ...entry, id: goalJournalIdFor(entry.date) } : entry);
      for (const row of records) {
        const old = revisions[kind + "/" + row.id];
        tx.objectStore("entityRevisions").put({
          kind, entityId: row.id, revision: (old?.revision ?? 0) + 1,
          updatedAt: row.updated_at, deletedAt: row.deleted_at ?? null,
        });
      }
      bumpEpoch(epochStore, epochs[kind], kind);
      changed = true;
    }
    if (changed) epoch = bumpEpoch(epochStore, epochs.sync, "sync");
    return { document, epoch };
  });
}

function dateForJournalId(id) {
  const hex = /-([0-9a-f]{12})$/.exec(String(id))?.[1];
  if (!hex) return null;
  const date = epochDayToIso(parseInt(hex, 16));
  return goalJournalIdFor(date) === id ? date : null;
}

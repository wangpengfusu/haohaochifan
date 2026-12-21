// @ts-check
import { commitAfterReads } from "../../../vendor/idb.js";
import { importDiary, itemToWire } from "../../lib/chompass-core/diary-format.js";
import { canonical, payloadHash, writeBatch, WriteConflict } from "../../lib/sync-storage.js";
import { getActiveLocale } from "../../lib/i18n/index.js";
import { openConfirm } from "../../lib/ui/dialog.js";

// A legacy file has no identity. Give every row its own reproducible UUID,
// including two visually identical portions in the same file.
export async function diaryRows(doc) {
  const hasLegacy = doc.days?.some(day => day.meals?.some(meal => meal.items?.some(item => !item.entry_id)));
  if (!hasLegacy) return importDiary(doc);
  const fingerprint = await payloadHash(doc);
  let index = 0;
  return importDiary(doc, () => {
    const suffix = (index++).toString(16).padStart(12, "0");
    return fingerprint.slice(0,8) + "-" + fingerprint.slice(8,12) + "-8" +
      fingerprint.slice(12,15) + "-a" + fingerprint.slice(15,18) + "-" + suffix;
  });
}

// Normalize only the shared diary representation. Never overwrite a richer
// local photo or task with the lossy JSON representation of the same meal.
function content(row) {
  const { entry_id, ...wire } = itemToWire(row);
  return canonical([row.date, row.mealType, wire]);
}

function candidateKey(row) {
  return canonical([row.date, row.time, row.mealType, String(row.name).trim(), Math.round(row.calories),
    row.quantityG ?? null, ...[row.proteinG, row.carbsG, row.fatG].map(n => Math.round(n * 10))]);
}

export async function chooseConflict({ kind, incoming, existing }) {
  const zh = getActiveLocale().startsWith("zh");
  const label = row => [row.date, row.time, row.name, row.calories + " kcal"].join(" · ");
  const question = {
    deleted: zh ? "本机已删除这餐，是否恢复？" : "Restore this previously deleted meal?",
    changed: zh ? "内容有变化，是否用备份替换本机记录？" : "Replace the edited entry with the backup?",
    similar: zh ? "这两条记录是同一餐吗？" : "Are these the same meal?",
  }[kind];
  return openConfirm({
    title: question,
    message: existing ? (zh ? "本机 " : "Local ") + label(existing) + " / " +
      (zh ? "备份 " : "Backup ") + label(incoming) : label(incoming),
    confirmLabel: kind === "similar" ? (zh ? "只保留一条" : "Use existing") : (zh ? "恢复备份" : "Restore"),
    cancelLabel: kind === "similar" ? (zh ? "分两次吃的" : "Keep both") : (zh ? "保留本机状态" : "Keep local"),
    danger: kind !== "similar",
  });
}

export function describeImport(plan) {
  const zh = getActiveLocale().startsWith("zh");
  const count = plan.entries.length;
  return zh ? `写入 ${count} 条，跳过 ${plan.skipped} 条，已核对 ${plan.conflicts} 条。` :
    `Write ${count}, skip ${plan.skipped}, reviewed ${plan.conflicts} conflicts.`;
}

// Both import directions use this preview. Each possible match can account
// for just one row. An explicit link is durable across retries and edits.
export async function prepareMealImport(db, rows, choose = chooseConflict) {
  const tx = db.transaction(["foodEntries", "entityRevisions", "collectionEpochs", "commandReceipts"], "readonly");
  const state = await commitAfterReads(tx, [
    tx.objectStore("foodEntries").getAll(),
    tx.objectStore("entityRevisions").getAll(),
    tx.objectStore("commandReceipts").index("commandType").getAll("diaryLink"),
    tx.objectStore("collectionEpochs").get("food"),
  ], (foods, revisions, links, epoch) => ({ foods, revisions, links, epoch }));
  const live = new Map(state.foods.map(row => [row.id, row]));
  const deleted = new Set(state.revisions.filter(r => r.kind === "food" && r.deletedAt).map(r => r.entityId));
  const previous = new Map(state.links.map(row => [row.receipt.source, row.receipt.target]));
  const reserved = new Set(rows.map(row => row.id));
  if (reserved.size !== rows.length) throw new WriteConflict();
  const byContent = new Map();
  for (const row of state.foods) {
    if (row.planned || reserved.has(row.id)) continue;
    const key = candidateKey(row);
    if (!byContent.has(key)) byContent.set(key, []);
    byContent.get(key).push(row);
  }

  const entries = [];
  const links = new Map();
  const skippedIds = new Set();
  let conflicts = 0;
  for (const incoming of rows) {
    let id = incoming.id;
    const linked = previous.get(id);
    if (linked && !live.has(id) && !reserved.has(linked) && (live.has(linked) || deleted.has(linked))) {
      id = linked;
      links.set(incoming.id, id);
      reserved.add(id);
    }
    const existing = live.get(id);
    if (existing?.planned) throw new WriteConflict();
    if (existing && content(existing) === content(incoming)) continue;
    if (existing || deleted.has(id)) {
      conflicts++;
      const kind = existing ? "changed" : "deleted";
      if (!await choose({ kind, incoming, existing })) {
        skippedIds.add(incoming.id);
        continue;
      }
    } else {
      const candidates = byContent.get(candidateKey(incoming));
      const match = candidates?.find(row => !reserved.has(row.id));
      if (match) {
        conflicts++;
        reserved.add(match.id);
        if (await choose({ kind: "similar", incoming, existing: match })) {
          links.set(incoming.id, match.id);
          continue;
        }
      }
    }
    entries.push({ ...existing, ...incoming, id });
  }
  return { entries, links, skippedIds, conflicts, skipped: rows.length - entries.length,
    commit(tx, epoch) {
      if ((state.epoch?.epoch ?? 0) !== (epoch?.epoch ?? 0)) throw new WriteConflict();
      for (const [source, target] of links) {
        const operationId = "diary-link:" + source;
        tx.objectStore("commandReceipts").put({
          operationId, receipt: { operationId, commandType: "diaryLink", source, target },
        });
      }
    },
  };
}

// A duplicate left by old imports often has a plain JSON copy and a richer
// copy linked to a meal task. Only offer to remove the plain copy.
export async function reviewDuplicates(db, zh, confirm = openConfirm) {
  const tx = db.transaction(["foodEntries", "mealTasks", "collectionEpochs"], "readonly");
  const { foods, linked, epoch } = await commitAfterReads(tx, [
    tx.objectStore("foodEntries").getAll(),
    tx.objectStore("mealTasks").getAll(),
    tx.objectStore("collectionEpochs").get("food"),
  ], (foods, tasks, version) => ({
    foods, linked: new Set(tasks.map(task => task.entryId)), epoch: version?.epoch ?? 0,
  }));
  const protectedRow = row => linked.has(row.id) || row.photos?.length || row.imageFilename;
  const keep = new Set();
  const changes = [];
  const candidates = foods.filter(row => !row.planned);
  candidates.sort((a, b) => Number(Boolean(protectedRow(b))) - Number(Boolean(protectedRow(a))));
  for (const row of candidates) {
    const key = content(row);
    if (!keep.has(key)) {
      keep.add(key);
      continue;
    }
    if (protectedRow(row)) continue;
    const ok = await confirm({
      title: zh ? "删除一条相同的餐食副本？" : "Remove one identical copy?",
      message: [row.date, row.time, row.name, row.calories + " kcal"].join(" · "),
      confirmLabel: zh ? "删除副本" : "Remove copy",
      cancelLabel: zh ? "都保留" : "Keep both",
      danger: true,
    });
    if (ok) changes.push({ key: row.id, entry: null });
  }
  if (changes.length) {
    const selected = new Set(changes.map(change => change.key));
    await writeBatch(db, "foodEntries", "food", changes, {
      expectedEpoch: epoch,
      guard: {
        stores: ["mealTasks"],
        reads: tx => [tx.objectStore("mealTasks").getAll()],
        verify([tasks]) {
          if (tasks.some(task => selected.has(task.entryId))) throw new WriteConflict();
        },
      },
    });
  }
  return changes.length;
}

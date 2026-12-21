// @ts-check
import { foodEntries } from "../../lib/db.js";
import { canonical, WriteConflict } from "../../lib/sync-storage.js";

/** @param {import('../../lib/chompass-core/models.js').FoodEntry} displayed */
export async function deleteMeal(displayed) {
  const { entry, revision } = await foodEntries.readVersioned(displayed.id);
  if (!entry || canonical(entry) !== canonical(displayed)) throw new WriteConflict();
  const deletedTasks = [];
  let mark;
  let expectedEpoch;
  let context;
  const receipt = await foodEntries.delete(entry.id, {
    expectedRevision: revision, deletedTasks,
    guard: {
      stores: [],
      reads: tx => [
        tx.objectStore("diaryCoverage").get(entry.date),
        tx.objectStore("collectionEpochs").get("food"),
        tx.objectStore("collectionEpochs").get("context"),
      ],
      verify([coverage, food, current]) {
        mark = coverage;
        expectedEpoch = (food?.epoch ?? 0) + 1;
        context = current;
      },
    },
  });
  const deletion = receipt.changed[0];
  // Each toast belongs to a particular deletion, even if another tab has since restored it.
  return () => foodEntries.put(entry, {
    expectedRevision: deletion.revision,
    guard: {
      stores: ["mealTasks"],
      reads: tx => [
        tx.objectStore("collectionEpochs").get("food"),
        tx.objectStore("collectionEpochs").get("context"),
        ...deletedTasks.map(task => tx.objectStore("mealTasks").get(task.id)),
      ],
      verify([food, current, ...tasks]) {
        if (tasks.some(Boolean) || current?.lineage !== context?.lineage) throw new WriteConflict();
        if (food?.epoch !== expectedEpoch || current?.epoch !== context?.epoch) mark = null;
      },
      afterWrite(tx, [restored]) {
        if (mark) tx.objectStore("diaryCoverage").put(mark);
        for (const task of deletedTasks) {
          tx.objectStore("mealTasks").add({ ...task, revision: task.revision + 1, entryRevision: restored.revision });
        }
      },
    },
  });
}

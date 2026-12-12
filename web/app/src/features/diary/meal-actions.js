// @ts-check
import { foodEntries } from "../../lib/db.js";
import { canonical, WriteConflict } from "../../lib/sync-storage.js";

/** @param {import('../../lib/chompass-core/models.js').FoodEntry} displayed */
export async function deleteMeal(displayed) {
  const { entry, revision } = await foodEntries.readVersioned(displayed.id);
  if (!entry || canonical(entry) !== canonical(displayed)) throw new WriteConflict();
  const receipt = await foodEntries.delete(entry.id, { expectedRevision: revision });
  const deletion = receipt.changed[0];
  // Each toast belongs to a particular deletion, even if another tab has since restored it.
  return () => foodEntries.put(entry, { expectedRevision: deletion.revision });
}

package app.chompass.data

import app.chompass.models.FoodEntry
import app.chompass.services.health.NutritionWriteGate
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Health Connect as the food log needs it. Kept as an interface so the retry
 * path can be exercised without a live Health Connect service.
 */
interface NutritionHealthSync {
    suspend fun writeGate(): NutritionWriteGate
    suspend fun write(entry: FoodEntry): Boolean

    /**
     * Delete-then-write on the entry's own clientRecordId. Used for every retry, so a
     * second attempt cannot duplicate a record that did land after all — the delete
     * targets that one entry, never the day or the whole log.
     */
    suspend fun update(entry: FoodEntry): Boolean

    /** Best-effort undo when a write completes after the local entry was removed. */
    suspend fun delete(entryId: UUID): Boolean
}

/** Room records actions in the diary transaction. Deliveries share one process mutex,
 * but release the diary writer during IPC so edits never wait on the remote service. */
internal interface NutritionSyncStore {
    val deliveryMutex: Mutex
    val healthConnectEnabled: Flow<Boolean>
    suspend fun pending(ids: Set<String>?, action: String?): List<NutritionEffect>
    suspend fun current(id: String): NutritionEffect?
    suspend fun complete(effect: NutritionEffect): Boolean
    suspend fun foodEntryById(id: UUID): FoodEntry?
}

internal class RoomNutritionOutbox(private val prefs: PreferencesStore) : NutritionSyncStore {
    override val deliveryMutex get() = prefs.foodPersistence.deliveryMutex
    override val healthConnectEnabled get() = prefs.healthConnectEnabled
    override suspend fun foodEntryById(id: UUID) = prefs.foodEntryById(id)

    override suspend fun pending(ids: Set<String>?, action: String?) = prefs.withFoodRead {
        val dao = prefs.diary.dao
        ids?.mapNotNull { dao.effect(it) } ?: dao.effects()
    }

    override suspend fun current(id: String) = prefs.withFoodRead { prefs.diary.dao.effect(id) }

    override suspend fun complete(effect: NutritionEffect) = prefs.withFoodRead {
        prefs.diary.dao.acknowledge(effect.entityId, effect.effectId) == 1
    }
}

internal class NutritionHealthRetry(
    private val store: NutritionSyncStore,
    private val health: NutritionHealthSync?,
) {
    suspend fun sync(entry: FoodEntry, isUpdate: Boolean): Boolean = syncAll(listOf(entry), isUpdate)

    suspend fun syncAll(entries: List<FoodEntry>, isUpdate: Boolean): Boolean =
        deliver(entries.mapTo(mutableSetOf()) { it.id.toString() }, if (isUpdate) "update" else "write")

    suspend fun delete(ids: Collection<UUID>) {
        deliver(ids.mapTo(mutableSetOf()) { it.toString() }, "delete")
    }

    suspend fun retryPending() {
        deliver(null, null)
    }

    suspend fun retainAll(ids: Collection<UUID>) = store.deliveryMutex.withLock {
        val keep = ids.mapTo(hashSetOf()) { it.toString() }
        store.pending(null, null).filter { it.entityId !in keep && it.action != "delete" }
            .forEach { store.complete(it) }
    }

    private suspend fun deliver(ids: Set<String>?, action: String?): Boolean {
        val adapter = health ?: return true
        if (ids?.isEmpty() == true) return true
        return store.deliveryMutex.withLock {
            val enabled = store.healthConnectEnabled.first()
            if (!enabled && action != null && action != "delete" && action != "update") return@withLock true
            val queue = store.pending(ids, action)
            if (queue.isEmpty()) return@withLock true
            val gate = if (enabled && queue.any { it.action != "delete" }) adapter.writeGate() else null
            var confirmed = true
            for (effect in queue) {
                val id = runCatching { UUID.fromString(effect.entityId) }.getOrNull()
                if (id == null) {
                    store.complete(effect)
                    continue
                }
                if (store.current(effect.entityId) != effect) continue
                if (effect.action == "delete") {
                    if (adapter.delete(id)) store.complete(effect) else confirmed = false
                    continue
                }
                if (!enabled) continue
                if (gate == NutritionWriteGate.DENIED) {
                    store.complete(effect)
                    continue
                }
                if (gate == NutritionWriteGate.UNKNOWN && action == null) continue
                val entry = store.foodEntryById(id)
                if (entry == null || entry.planned) {
                    store.complete(effect)
                    continue
                }
                // A resumed write might already have reached Health Connect.
                val insert = action == "write" && effect.action == "write"
                val ok = if (insert) adapter.write(entry) else adapter.update(entry)
                if (!ok) {
                    confirmed = false
                    continue
                }
                val acknowledged = store.complete(effect)
                val replacement = store.current(effect.entityId)
                if (replacement?.action == "delete") {
                    if (adapter.delete(id)) store.complete(replacement)
                } else if (replacement == null && (!acknowledged || store.foodEntryById(id) == null)) {
                    adapter.delete(id)
                }
            }
            confirmed
        }
    }
}

package app.chompass.data

import androidx.room.withTransaction
import app.chompass.models.DailyFoodTotals
import app.chompass.models.FoodEntry
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.encodeToString

// Keep food's historical UUID keys on the facade. Namespacing other kinds
// prevents a favorite and its source food from overwriting each other's clock.
internal fun revisionKey(kind: String, id: String) = if (kind == "food") id else "$kind:$id"

data class DiarySummary(val count: Int, val firstAt: Long?, val lastAt: Long?)

internal fun Map<String, SyncRevision>.toRows() = map { (key, value) ->
    RevisionRow(value.kind, key.removePrefix("${value.kind}:"), value.updatedAt, value.deletedAt)
}

internal class FoodStore(private val prefs: PreferencesStore, private val database: ChatDatabase) {
    val dao = database.food()
    private val json get() = prefs.json

    fun row(entry: FoodEntry, zone: ZoneId) = FoodRow(
        entry.id.toString(), entry.timestamp.toEpochMilli(),
        entry.timestamp.atZone(zone).toLocalDate().toString(), json.encodeToString(entry),
    )

    internal fun decode(row: FoodRow) = json.decodeFromString<FoodEntry>(row.content)
    suspend fun state() = checkNotNull(dao.state())
    suspend fun entry(id: String) = dao.entry(id)?.let(::decode)
    suspend fun all() = dao.all().map(::decode)
    suspend fun recent(from: Instant) = dao.recent(from.toEpochMilli()).map(::decode)
    suspend fun range(start: LocalDate, end: LocalDate) =
        dao.range(start.toString(), end.plusDays(1).toString()).map(::decode)

    suspend fun totals(start: LocalDate, end: LocalDate) =
        dao.totals(start.toString(), end.plusDays(1).toString()).map { json.decodeFromString<DailyFoodTotals>(it) }

    suspend fun month(month: YearMonth) = range(month.atDay(1), month.atEndOfMonth())
    suspend fun totals(month: YearMonth) = totals(month.atDay(1), month.atEndOfMonth())

    suspend fun revisions() = dao.revisions().associate { revisionKey(it.kind, it.entityId) to it.value() }

    suspend fun verifyRows(rows: List<FoodRow>) {
        rows.chunked(500).forEach { batch ->
            val saved = dao.entries(batch.map { it.id }).associateBy { it.id }
            check(batch.all { saved[it.id] == it }) { "Diary readback mismatch" }
        }
    }

    private suspend fun aggregate(days: Collection<String>, state: FoodState) {
        val zone = ZoneId.of(state.zone)
        for (day in days) {
            val entries = dao.day(day).map(::decode).filterNot { it.planned }
            if (entries.isEmpty()) {
                dao.deleteTotal(day)
            } else {
                val total = aggregateFoodEntriesByDay(entries, zone).single()
                check(total.date.toString() == day)
                dao.saveTotals(listOf(FoodTotal(day, zone.id, state.calculationVersion,
                    state.epoch, json.encodeToString(total))))
            }
        }
    }

    suspend fun rebuildTotals(state: FoodState) {
        dao.clearTotals()
        aggregate(dao.days(), state)
    }

    suspend fun reindex(active: FoodState, zone: ZoneId) = database.withTransaction {
        var cursor = 0L
        while (true) {
            val page = dao.scan(cursor)
            if (page.isEmpty()) break
            for (entry in page) {
                val day = Instant.ofEpochMilli(entry.occurredAt).atZone(zone).toLocalDate()
                dao.relabel(entry.id, day.toString())
            }
            cursor = page.last().position
        }
        val next = active.copy(zone = zone.id, calculationVersion = Keys.FOOD_AGGREGATES_SCHEMA_LATEST)
        rebuildTotals(next)
        dao.save(next)
    }

    private suspend fun persistEntries(command: FoodWriteCommand, next: FoodState) {
        val zone = ZoneId.of(next.zone)
        val changes = command.upserts.values.flatten().map { row(it, zone) }
        val removals = command.removals.values.flatten()
        val days = mutableSetOf<String>()
        if (command.replaceAll) {
            if (!command.resetSettings) {
                val incoming = changes.groupBy { it.localDate }
                val marks = database.evidence().coverage()
                val existing = if (marks.isEmpty()) emptyMap() else dao.all().groupBy { it.localDate }
                fun actual(rows: List<FoodRow>?) = rows.orEmpty().filterNot { decode(it).planned }.associateBy { it.id }
                for (coverage in marks) {
                    if (actual(existing[coverage.date]) != actual(incoming[coverage.date])) {
                        database.evidence().invalidate(coverage.date)
                    }
                }
            }
            dao.clearEntries()
            dao.clearTotals()
        } else {
            val ids = (removals + changes.map { it.id }).distinct()
            ids.chunked(500).forEach { batch ->
                dao.entries(batch).filterNot { decode(it).planned }.mapTo(days) { it.localDate }
            }
            removals.chunked(500).forEach { dao.remove(it) }
        }
        dao.put(changes)
        changes.filterNot { decode(it).planned }.mapTo(days) { it.localDate }
        for (month in command.upserts.keys + command.removals.keys) {
            prefs.foodPersistence.afterStage?.invoke("month:$month")
        }
        prefs.foodPersistence.afterStage?.invoke("food")
        val coverage = database.evidence()
        if (command.replaceAll) {
            if (command.resetSettings) coverage.clearCoverage()
        } else {
            days.forEach { coverage.invalidate(it) }
        }
        aggregate(days, next)
        prefs.foodPersistence.afterStage?.invoke("aggregates")
    }

    private suspend fun enqueue(command: FoodWriteCommand, rows: List<RevisionRow>, enabled: Boolean) {
        if (command.resetSettings) {
            dao.clearEffects()
            return
        }
        val pending = if (command.replaceAll) dao.effects().associateBy { it.entityId } else emptyMap()
        val planned = command.upserts.values.flatten().filter { it.planned }.mapTo(hashSetOf()) { it.id.toString() }
        val effects = rows.mapNotNull { row ->
            if (row.kind != "food") return@mapNotNull null
            val action = when {
                row.deletedAt != null -> "delete"
                row.entityId in planned -> if (command.nutritionAction == "update") "delete" else return@mapNotNull null
                command.nutritionAction == "update" && !enabled -> "delete"
                command.nutritionAction != null && enabled -> command.nutritionAction
                pending.containsKey(row.entityId) -> "update"
                else -> return@mapNotNull null
            }
            val effectId = "${command.operationId}:nutrition:${row.entityId}:${row.updatedAt}:$action"
            NutritionEffect(row.entityId, effectId, action, row.updatedAt)
        }
        dao.enqueue(effects)
    }

    // Once Room commits, a crash before journal removal re-enters here with
    // the same operation id. Only the final preferences acknowledgment remains.
    suspend fun apply(command: FoodWriteCommand, enabled: Boolean): FoodState = database.withTransaction {
        val old = state()
        val operation = requireNotNull(command.operationId)
        if (operation == old.lastOperation) return@withTransaction old
        val analysis = when {
            command.resetSettings -> null
            command.draft != null -> json.encodeToString(command.draft)
            command.clearDraft -> null
            else -> old.analysis
        }
        val next = old.copy(
            epoch = if (command.revisions.isEmpty() && !command.replaceRevisions && !command.resetSettings)
                old.epoch else old.epoch + 1,
            lastOperation = operation, analysis = analysis, input = old.input.takeUnless { command.resetSettings },
            token = UUID.randomUUID().toString(),
        )
        if (!command.metadataOnly) persistEntries(command, next)
        if (command.resetSettings || command.replaceRevisions) dao.clearRevisions()
        val rows = command.revisions.toRows()
        dao.saveRevisions(rows)
        if (!command.metadataOnly) enqueue(command, rows, enabled)
        val meals = database.meals()
        if (command.resetSettings) {
            meals.clearReceipts()
            meals.clear()
        }
        command.meal?.let { change ->
            meals.put(change.row)
            meals.receipt(change.receipt)
            change.invalidatedDates.forEach { database.evidence().invalidate(it) }
        }
        // A task-level undo has already returned its task to PLANNED/CLOSED.
        // Retain hash-only receipts to reject a replay of the deleted operation.
        if (command.replaceAll || command.removals.isNotEmpty()) meals.clearDeletedMeals()
        dao.save(next)
        prefs.foodPersistence.afterStage?.invoke("diary-transaction")
        next
    }
}

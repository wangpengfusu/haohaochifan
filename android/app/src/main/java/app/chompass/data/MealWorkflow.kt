package app.chompass.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import app.chompass.models.FoodEntry
import app.chompass.models.IngredientPreference
import app.chompass.models.MealType
import app.chompass.services.FoodImageStore
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
internal data class MenuItem(
    val name: String,
    val raw: String,
    val spec: String = "",
    val hot: Boolean? = null,
    val index: Int,
    val id: String = "",
    val evidence: String = "",
    val kind: String = "unknown",
    val coriander: String = "unknown",
    val checkedPrice: String? = null,
    val checkedAt: Long? = null,
    val priceSource: String? = null,
    val verified: Boolean = false,
    val ingredients: Map<String, String> = emptyMap(),
    val verifiedAt: Long? = null,
) {
    val label get() = listOf(name, spec).filter(String::isNotBlank).joinToString(" ")
}

@Serializable
internal data class MealDraft(
    val name: String = "",
    val editDay: String? = null,
    val keepPhoto: Boolean = false,
    val priceSource: String? = null,
    val verifiedAt: Long? = null,
    val menuMode: Boolean = false,
    val base: FoodEntry? = null,
    val time: String = LocalTime.now().withSecond(0).withNano(0).toString(),
    val mealType: String = MealType.currentMealId,
    val kcal: String = "",
    val protein: String = "",
    val carbs: String = "",
    val fat: String = "",
    val estimate: FoodEntry? = null,
    val menu: List<MenuItem> = emptyList(),
    val selected: Int = 0,
    val price: String = "",
    val priceConfirmed: Boolean = false,
    val budget: String = "",
    val hotOnly: Boolean = false,
    val overtime: Boolean = false,
    val pick: String? = null,
    val identity: String = "",
    val response: String = "",
    val preference: String? = null,
    val reference: String? = null,
    val memoryKey: String? = null,
    val sourceEpoch: Long? = null,
    val zone: String = ZoneId.systemDefault().id,
    val opened: String = LocalDate.now().toString(),
    val thisMeal: IngredientPreference? = null,
    val scene: String = "",
    val restaurant: String = "",
    val remindOnce: Boolean = false,
    val portionReviewed: Boolean = false,
)

@Serializable
internal enum class MealStage { DRAFT, PLANNED, NOTE, EATEN, CLOSED }

@Serializable
internal data class MealTask(
    val id: String = UUID.randomUUID().toString(),
    val revision: Long = 0,
    val day: String = LocalDate.now().toString(),
    val stage: MealStage = MealStage.DRAFT,
    val draft: MealDraft = MealDraft(),
    val planned: MealDraft? = null,
    val plannedDay: String? = null,
    val note: MealDraft? = null,
    val photo: String? = null,
    val entryId: String? = null,
    val entryDigest: String? = null,
    val generation: Int = 1,
    val shownAt: Long? = null,
    val recommended: String? = null,
    val offers: List<MenuOffer> = emptyList(),
    val selectedOffer: String? = null,
    val confirmedName: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "meal_tasks")
internal data class MealRow(
    @PrimaryKey val id: String, val revision: Long, val day: String,
    val stage: String, val photo: String?, val content: String, val entryId: String?,
) {
    fun task() = kotlinx.serialization.json.Json.decodeFromString<MealTask>(content)
}

private val mealCodec = kotlinx.serialization.json.Json { encodeDefaults = true }

internal fun MealTask.row() = MealRow(id, revision, day, stage.name, photo,
    mealCodec.encodeToString(this), entryId)

@Serializable
@Entity(tableName = "meal_receipts")
internal data class MealReceipt(
    @PrimaryKey val operationId: String, val taskId: String, val revision: Long,
    val payloadHash: String, val action: String, val entryId: String?, val at: Long,
)

@Serializable
internal data class MealChange(val row: MealRow, val receipt: MealReceipt, val invalidatedDates: List<String>)

@Dao
internal interface MealDao {
    @Query("SELECT * FROM meal_tasks WHERE id=:id")
    suspend fun get(id: String): MealRow?
    // Coach passes null to see open tasks from every day. Corrections follow the food's date.
    @Query("""SELECT * FROM meal_tasks WHERE (stage IN ('PLANNED','NOTE','DRAFT') AND (:date IS NULL OR day=:date))
        OR (stage='EATEN' AND entryId IN (SELECT id FROM food_entries WHERE localDate=:date))""")
    fun visible(date: String?): Flow<List<MealRow>>
    @Query("""SELECT * FROM meal_tasks WHERE stage='EATEN' AND entryId IN
        (SELECT id FROM food_entries WHERE localDate BETWEEN :start AND :end)""")
    suspend fun eatenBetween(start: String, end: String): List<MealRow>
    @Query("SELECT * FROM meal_tasks")
    suspend fun all(): List<MealRow>
    @Query("SELECT * FROM meal_receipts")
    suspend fun receipts(): List<MealReceipt>
    @Query("SELECT * FROM meal_receipts WHERE operationId=:id")
    suspend fun previous(id: String): MealReceipt?
    @Query("SELECT photo FROM meal_tasks WHERE photo IS NOT NULL")
    suspend fun photos(): List<String>
    @Query("SELECT EXISTS(SELECT 1 FROM meal_tasks WHERE stage='NOTE' AND day=:day)")
    suspend fun hasNote(day: String): Boolean
    @Query("SELECT DISTINCT day FROM meal_tasks WHERE stage='NOTE' AND day>=:start AND day<:end")
    suspend fun noteDates(start: String, end: String): List<String>
    @Upsert suspend fun put(row: MealRow)
    @Insert suspend fun receipt(receipt: MealReceipt)
    @Query("""DELETE FROM meal_tasks WHERE stage='EATEN' AND NOT EXISTS
        (SELECT 1 FROM food_entries WHERE id=meal_tasks.entryId)""")
    suspend fun clearDeletedMeals()
    @Query("DELETE FROM meal_tasks") suspend fun clear()
    @Query("DELETE FROM meal_receipts") suspend fun clearReceipts()
}

internal data class MealPhoto(val bytes: ByteArray, val store: FoodImageStore)

internal enum class MealAction { SAVE, RANK, PLAN, NOTE, CONFIRM, UNDO, CANCEL }
internal class MealConflict : IllegalStateException("记录或引用已变化，请重新核对。")

internal fun FoodEntry.mealDigest() = mealCodec.encodeToString(this).toByteArray().chatDigest()

/** Durable journal prepare is serialized with edits, sync, memory and recovery.
 * Its replay writes the task, receipt, diary and outbox in one Room transaction. */
internal suspend fun PreferencesStore.commitMeal(
    input: MealTask, action: MealAction, entry: FoodEntry? = null,
    operationId: String = "${input.id}:${input.revision}:$action",
    photo: MealPhoto? = null,
): MealTask = withCollectionLock {
    withFoodRead {
        val dao = chatStore.database.meals()
        val previous = dao.get(input.id)?.task()
        val foodHash = entry?.copy(id = UUID(0, 0), timestamp = Instant.EPOCH)?.mealDigest()
        val hash = (mealCodec.encodeToString(input) + action.name + foodHash + photo?.bytes?.chatDigest()).toByteArray().chatDigest()
        dao.previous(operationId)?.let {
            if (it.payloadHash != hash || it.taskId != input.id) throw MealConflict()
            return@withFoodRead previous ?: throw MealConflict()
        }
        // A pre-task diary row can be adopted exactly once, by ID and matching content.
        val legacy = if (previous == null && input.revision == 0L && input.id.startsWith("legacy:")) {
            val source = diary.entry(input.id.removePrefix("legacy:")) ?: throw MealConflict()
            if (source.mealDigest() != input.entryDigest || action != MealAction.CONFIRM ||
                input.stage != (if (source.planned) MealStage.PLANNED else MealStage.EATEN)) throw MealConflict()
            source
        } else null
        if (previous == null && legacy == null && (input.revision != 0L || input.stage != MealStage.DRAFT || input.entryId != null) || previous != null &&
            (input.revision != previous.revision || previous.stage != input.stage || previous.generation != input.generation)
        ) throw MealConflict()
        val old = previous ?: input
        val edit = old.stage == MealStage.EATEN
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val day = LocalDate.parse(if (action == MealAction.CANCEL || action == MealAction.UNDO) old.day else input.day)
        val draft = if (input.draft.response.isBlank()) input.draft else {
            val state = CoachMemoryRepository(this).current()
            val allowed = state.enabled && state.mealLearning != null && old.offer()?.learning == state.mealLearning
            if (!allowed || action == MealAction.CANCEL && input.draft.response != "miss") input.draft.copy(response = "", remindOnce = false)
            else input.draft
        }
        val touchEntry = action == MealAction.CONFIRM || action == MealAction.UNDO
        val changed = mutableSetOf<String>()
        var saved: FoodEntry? = null
        var removed: FoodEntry? = null
        if (action in listOf(MealAction.PLAN, MealAction.CONFIRM, MealAction.NOTE)) {
            if (draft.name.isBlank() || draft.name.length > 240) throw IllegalArgumentException("请填写餐食名称")
            if (draft.reference != null && (draft.opened != LocalDate.now().toString() || draft.zone != zone.id ||
                draft.sourceEpoch?.let { it != diary.state().epoch } == true ||
                draft.memoryKey?.let { it != CoachMemoryRepository(this).current().contextKey(now.toEpochMilli()) } == true)
            ) throw MealConflict()
            if (action != MealAction.PLAN) require(day <= LocalDate.now()) { "实吃时间不能在未来日期" }
        }
        val original = if (edit && touchEntry) {
            val current = old.entryId?.let { diary.entry(it) } ?: throw MealConflict()
            if (current.planned || current.mealDigest() != input.entryDigest || old.entryId != input.entryId) throw MealConflict()
            current
        } else null
        if (old.stage == MealStage.NOTE && action != MealAction.SAVE) changed += old.day
        if (draft.menu.isNotEmpty() && draft.selected !in draft.menu.indices) throw MealConflict()
        val clean = draft.copy(thisMeal = null, scene = "", restaurant = "", editDay = null, preference = null, base = draft.estimate, reference = null, sourceEpoch = null, memoryKey = null, menu = emptyList(),
            budget = "", hotOnly = false, overtime = false, price = draft.price.takeIf { draft.priceConfirmed }.orEmpty(),
            verifiedAt = draft.verifiedAt.takeIf { draft.priceConfirmed },
            priceSource = draft.priceSource.takeIf { draft.priceConfirmed })
        val selectedOffer = old.offers.firstOrNull { it.id == draft.pick }
        if (action == MealAction.PLAN && old.stage == MealStage.DRAFT && draft.pick != null) {
            val item = draft.menu.getOrNull(draft.selected) ?: throw MealConflict()
            if (selectedOffer == null || selectedOffer.candidateId != item.id || selectedOffer.day != input.day ||
                selectedOffer.mealType != draft.mealType || item.label != draft.name ||
                selectedOffer.memoryKey != CoachMemoryRepository(this).current().menuKey(now.toEpochMilli())) {
                throw MenuProblem("偏好或菜单有变化，请重新推荐或手选。")
            }
        }
        if (action in listOf(MealAction.CONFIRM, MealAction.NOTE) && old.selectedOffer != null &&
            (draft.identity !in setOf("same","changed") || (draft.identity == "same" && draft.pick != old.selectedOffer))) {
            throw MenuProblem("请先核对是否还是原来的菜。")
        }
        val next = when (action) {
            MealAction.RANK -> {
                require(old.stage == MealStage.DRAFT && draft.menuMode)
                val state = CoachMemoryRepository(this).current()
                val tasks = if (state.enabled && state.mealLearning != null) dao.all().map { it.task() } else emptyList()
                val linked = linkedMeals(tasks.filter { it.stage == MealStage.EATEN && it.offer()?.learning == state.mealLearning })
                val history = if (state.mealTrial != null && draft.overtime) {
                    mealComparison(tasks, linked, state, LocalDate.now())
                } else null
                val past = state.mealLearning?.let { pastOrders(tasks, it, linked) } ?: PastOrders()
                input.copy(offers = old.offers).rankMenu(state, history, now, past)
            }
            MealAction.SAVE -> {
                require(old.stage != MealStage.CLOSED)
                val stored = if (photo == null) input else input.copy(
                    photo = requireNotNull(photo.store.storeBytes(photo.bytes, UUID.randomUUID())))
                if (old.stage == MealStage.DRAFT) stored
                else stored.copy(day = old.day, draft = draft.copy(editDay = input.day))
            }
            MealAction.PLAN -> {
                require(old.stage == MealStage.DRAFT || old.stage == MealStage.PLANNED)
                val first = old.stage == MealStage.DRAFT
                input.copy(stage = MealStage.PLANNED, planned = clean.copy(response = ""), plannedDay = input.day,
                    draft = clean, selectedOffer = if (first) selectedOffer?.id else old.selectedOffer,
                    recommended = if (first && old.offers.isNotEmpty()) null else input.recommended)
            }
            MealAction.NOTE -> {
                require(!edit && old.stage != MealStage.CLOSED)
                changed += input.day
                input.copy(stage = MealStage.NOTE, draft = clean, note = clean, confirmedName = draft.name.trim())
            }
            MealAction.CONFIRM -> {
                require(old.stage != MealStage.CLOSED)
                val details = requireNotNull(entry)
                require(details.calories in 0..100000 && listOf(details.protein, details.carbs, details.fat).all { it in 0.0..10000.0 })
                val local = day.atTime(LocalTime.parse(draft.time))
                require(zone.rules.getValidOffsets(local).isNotEmpty()) { "该时间不存在，请重选" }
                val id = original?.id ?: legacy?.id ?: UUID.randomUUID()
                val eaten = details.constituents.filterNot {
                    it.servingSizeGrams == 0.0 && it.calories == 0 && it.protein == 0.0 && it.fat == 0.0 && it.carbs == 0.0
                }
                val record = details.copy(id = id, name = draft.name.trim(), mealType = draft.mealType, constituents = eaten,
                    timestamp = local.atZone(zone).toInstant(), planned = false, imageFilename = original?.imageFilename ?: legacy?.imageFilename ?: input.photo?.takeIf { draft.keepPhoto && !draft.menuMode })
                saved = record
                input.copy(stage = MealStage.EATEN, note = null, draft = clean.copy(estimate = null, base = null),
                    confirmedName = record.name, entryId = id.toString(), entryDigest = record.mealDigest(), photo = null)
            }
            MealAction.UNDO -> {
                require(edit || old.stage == MealStage.NOTE)
                removed = original
                old.copy(stage = if (old.planned != null) MealStage.PLANNED else MealStage.CLOSED,
                    day = old.plannedDay ?: old.day, draft = old.planned ?: MealDraft(),
                    entryId = null, entryDigest = null, confirmedName = null, note = null, generation = old.generation + 1, photo = null)
            }
            MealAction.CANCEL -> {
                require(old.stage in listOf(MealStage.PLANNED, MealStage.DRAFT))
                old.copy(stage = MealStage.CLOSED, draft = MealDraft(response = draft.response), planned = null, photo = null)
            }
        }.copy(revision = input.revision + 1, updatedAt = now.toEpochMilli())
        val receipt = MealReceipt(operationId, input.id, next.revision, hash, action.name, next.entryId, next.updatedAt)
        val mutations = MealChange(next.row(), receipt, changed.toList())
        val upserts = saved?.let { mapOf(YearMonth.from(day).toString() to listOf(it)) }.orEmpty()
        val removals = removed?.let { mapOf(YearMonth.from(it.timestamp.atZone(zone)).toString() to setOf(it.id.toString())) }.orEmpty()
        val revisions = (saved ?: removed)?.let {
            mapOf(it.id.toString() to SyncRevision(now.toString(), if (removed != null) now.toString() else null, "food"))
        }.orEmpty()
        executeFoodWriteLocked(FoodWriteCommand(upserts = upserts, removals = removals, revisions = revisions,
            localRevision = true, nutritionAction = saved?.let { if (edit) "update" else "write" }, meal = mutations))
        next
    }
}

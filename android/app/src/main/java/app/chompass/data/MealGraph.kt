package app.chompass.data

import app.chompass.models.CoachMemoryGraph
import app.chompass.models.CoachMemoryState
import app.chompass.models.FoodEntry
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable

internal fun moneyMinor(raw: String): Int? = raw.trim().takeIf { it.matches(Regex("[0-9]{1,6}([.][0-9]{1,2})?")) }
    ?.toBigDecimal()?.movePointRight(2)?.intValueExact()

internal fun CoachMemoryState.menuKey(at: Long): String {
    val zone = ZoneId.systemDefault()
    val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    return "$revision:$day:$zone:${active(at).size}"
}

internal fun MealDraft.choose(index: Int): MealDraft {
    val item = menu[index]
    val money = item.raw.trim().removePrefix("¥").removePrefix("￥").removeSuffix("元").trim()
    return copy(selected = index, name = item.label, pick = null, identity = "", response = "",
        priceSource = item.priceSource ?: "菜单第 ${item.index} 项", verifiedAt = item.checkedAt,
        price = item.checkedPrice ?: money.takeIf { moneyMinor(it) != null }.orEmpty(), priceConfirmed = item.checkedPrice != null,
        base = null, estimate = null, kcal = "", protein = "", carbs = "", fat = "")
}

internal class MenuProblem(message: String) : IllegalArgumentException(message)

// Only a deliberate recommendation creates an offer. Browsing a menu is not an impression.
@Serializable
internal data class MenuOffer(
    val id: String,
    val candidateId: String,
    val day: String,
    val mealType: String,
    val memoryKey: String,
    val preferSoup: Boolean,
    val avoid: Boolean,
    val remove: Boolean,
    val learning: String?,
    val trial: String?,
    val shownAt: Long,
) {
    fun explanation() = listOfNotNull(
        if (preferSoup) "符合你喜欢的汤面" else null,
        if (!avoid) null else if (remove) "点单请选去香菜（芫荽）" else "已核对默认不放香菜",
        if (trial != null) "加班试一次，优先免备注" else "同等条件按已核价、菜单顺序选",
    ).joinToString(" · ")
}

internal fun MealTask.offer() = offers.firstOrNull { it.id == selectedOffer }

internal fun MealTask.ateRecommendation(food: FoodEntry?): Boolean {
    val actual = when (stage) {
        MealStage.NOTE -> (note ?: draft).name.trim()
        MealStage.EATEN -> food?.takeUnless { it.planned }?.name
        else -> null
    } ?: return false
    if (offers.isEmpty()) return actual == recommended
    val recorded = note ?: draft
    return offer() != null && actual == confirmedName && recorded.pick == selectedOffer && recorded.identity == "same"
}

internal data class MealSample(val date: LocalDate, val remove: Boolean, val outcome: String, val reason: String)

internal data class MealComparison(val rows: List<MealSample>, val used: Boolean) {
    private val known = rows.filter { it.outcome == "done" || it.outcome == "miss" }
    private val direct = known.filterNot { it.remove }
    private val modify = known.filter { it.remove }
    private val directDone = direct.count { it.outcome == "done" }
    private val modifyDone = modify.count { it.outcome == "done" }
    private val unknown = rows.count { it.outcome == "unknown" }
    private val external = rows.count { it.outcome == "external" }
    private fun enough(group: List<MealSample>) = group.size >= 4 &&
        group.map { it.date.minusDays(it.date.dayOfWeek.value - 1L) }.distinct().size >= 2
    val eligible = enough(direct) && enough(modify) && directDone * modify.size > modifyDone * direct.size &&
        modify.any { it.reason == "forgot" || it.reason == "hard" }
    val key = "${direct.size}-$directDone-${modify.size}-$modifyDone-${known.maxOfOrNull { it.date }}"
    private fun ratio(done: Int, total: Int) = if (total == 0) "暂无" else "$done/$total"
    val summary = "近 28 天加班晚餐 · 汤面\n免备注照做 ${ratio(directDone, direct.size)} · " +
        "需备注 ${ratio(modifyDone, modify.size)} · 未知 $unknown · 门店原因 $external"

    fun available(state: CoachMemoryState) = eligible && state.mealDecision == key && !used && state.mealTrial != null
}

internal fun mealComparison(
    tasks: List<MealTask>, linked: Map<String, FoodEntry>, state: CoachMemoryState, today: LocalDate,
): MealComparison {
    val used = state.mealTrial != null && tasks.any { task -> task.offers.any { it.trial == state.mealTrial } }
    val rows = tasks.mapNotNull { task ->
        val offer = task.offer() ?: return@mapNotNull null
        if (!state.enabled || state.mealLearning == null || offer.learning != state.mealLearning) return@mapNotNull null
        val date = LocalDate.parse(offer.day)
        if (date < today.minusDays(27) || date > today) return@mapNotNull null
        val logged = task.note ?: task.draft
        val food = linked[task.entryId]
        val reason = if (task.stage == MealStage.PLANNED) "" else logged.response
        val outcome = when {
            task.stage == MealStage.CLOSED && reason == "miss" -> "miss"
            task.stage != MealStage.EATEN && task.stage != MealStage.NOTE -> "unknown"
            task.day != offer.day || logged.mealType != offer.mealType -> "unknown"
            task.stage == MealStage.EATEN && (food == null || food.planned || food.name != task.confirmedName ||
                food.mealType != offer.mealType || food.timestamp.atZone(ZoneId.systemDefault()).toLocalDate() != date) -> "unknown"
            reason == "sold" || reason == "kitchen" -> "external"
            !task.ateRecommendation(food) || reason == "forgot" || reason == "hard" -> "miss"
            !offer.remove || reason == "ok" -> "done"
            else -> "unknown"
        }
        MealSample(date, offer.remove, outcome, reason.takeUnless { outcome == "unknown" }.orEmpty())
    }
    return MealComparison(rows.sortedByDescending { it.date }, used)
}

internal suspend fun PreferencesStore.linkedMeals(tasks: List<MealTask>) =
    tasks.mapNotNull { it.entryId }.distinct().chunked(500)
        .flatMap { diary.dao.entries(it) }.associate { it.id to diary.decode(it) }

private data class Option(val index: Int, val price: Int?, val preferred: Boolean, val avoid: Boolean, val remove: Boolean)

internal fun MealTask.rankMenu(state: CoachMemoryState, history: MealComparison?, now: Instant): MealTask {
    val date = LocalDate.parse(day)
    val today = now.atZone(ZoneId.systemDefault()).toLocalDate()
    val budget = moneyMinor(draft.budget)
    if (draft.budget.isNotBlank() && budget == null) throw MenuProblem("请先核对预算。")
    val meal = mapOf("breakfast" to "早餐", "lunch" to "午餐", "dinner" to "晚餐")[draft.mealType].orEmpty()
    val period = if (date.dayOfWeek.value <= 5) "工作日" else "周末"
    val at = now.toEpochMilli()
    val active = state.active(at).filter { it.until == null || date == today }
    val query = (if (date == today) "今天" else "") + period + meal + "选餐"
    val general = CoachMemoryGraph.applicable(active, query, at)
    val noodles = CoachMemoryGraph.applicable(active, query + "点面", at)
    val legacy = active.any { it.key == "点面时的香菜" && it.value == "点面时不加香菜" && it.domain == "food" }
    val soup = noodles.firstOrNull { it.assertion?.concept == "soup_noodles" }?.assertion?.value
    val key = state.menuKey(at)
    val previous = offers.firstOrNull { it.id == draft.pick && it.memoryKey == key }
    var needsEvidence = false
    val choices = draft.menu.mapIndexedNotNull { index, item ->
        val price = item.checkedPrice?.let(::moneyMinor)
        if (!item.verified || item.id.isBlank() || item.id == previous?.candidateId ||
            item.kind !in setOf("soup", "noodles", "other") || (draft.hotOnly && item.hot != true) ||
            (budget != null && (price == null || price > budget))) return@mapIndexedNotNull null
        val isNoodle = item.kind == "soup" || item.kind == "noodles"
        if (item.kind == "soup" && soup == "avoid") return@mapIndexedNotNull null
        val rules = if (isNoodle) noodles else general
        val avoid = (isNoodle && legacy) || rules.any { it.assertion?.concept == "coriander_leaf" && it.assertion?.value == "avoid" }
        if (avoid && item.coriander !in setOf("none", "remove")) {
            if (item.coriander == "unknown") needsEvidence = true
            return@mapIndexedNotNull null
        }
        Option(index, price, item.kind == "soup" && soup == "prefer", avoid, avoid && item.coriander == "remove")
    }
    if (choices.isEmpty() && needsEvidence) throw MenuProblem("请核对这家店是否放香菜，能否去掉。")
    if (choices.isEmpty() && previous != null) throw MenuProblem("暂无其他已核对的匹配项，可改条件或手选。")
    if (choices.isEmpty()) throw MenuProblem("没有已核对的匹配项。请核对菜类、配料、冷热和预算，也可手选。")
    val peers = if (choices.any { it.preferred }) choices.filter { it.preferred } else choices
    val overtime = draft.overtime && draft.mealType == "dinner"
    val trial = state.mealTrial.takeIf {
        overtime && date == today && history?.available(state) == true &&
            peers.all { it.avoid && draft.menu[it.index].kind == "soup" } && peers.any { it.remove } && peers.any { !it.remove }
    }
    val best = peers.minWith(compareBy<Option> { trial != null && it.remove }.thenBy { it.price ?: Int.MAX_VALUE }.thenBy { it.index })
    val item = draft.menu[best.index]
    val learning = state.mealLearning.takeIf { state.enabled && overtime && item.kind == "soup" && best.avoid }
    val offer = MenuOffer(UUID.randomUUID().toString(), item.id, day, draft.mealType, key,
        best.preferred, best.avoid, best.remove, learning, trial, at)
    val chosen = if (draft.selected == best.index && draft.name == item.label) draft else draft.choose(best.index)
    return copy(draft = chosen.copy(pick = offer.id, identity = "same", response = ""),
        offers = offers + offer, shownAt = shownAt ?: at)
}

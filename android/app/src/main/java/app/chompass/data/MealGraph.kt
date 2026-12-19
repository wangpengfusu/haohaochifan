package app.chompass.data

import app.chompass.models.CoachMemoryGraph
import app.chompass.models.CoachMemoryState
import app.chompass.models.FoodEntry
import app.chompass.models.MemoryAssertion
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
    val removals: List<String> = emptyList(),
    val verifiedAbsent: List<String> = emptyList(),
    val restaurant: String = "",
    val dish: String = "",
    val reminderSource: String? = null,
    val classicTrial: Boolean = true,
) {
    fun explanation() = listOfNotNull(
        if (preferSoup) "符合你喜欢的汤面" else null,
        if (reminderSource != null) "上次你希望提醒一次，记得写备注" else null,
        if (removals.isNotEmpty()) "请备注不要" + removals.joinToString("、") else null,
        if (verifiedAbsent.isNotEmpty()) "已核对不含" + verifiedAbsent.joinToString("、") else null,
        if (!avoid || removals.isNotEmpty() || verifiedAbsent.isNotEmpty()) null else if (remove) "点单请选去香菜（芫荽）" else "已核对默认不放香菜",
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
        if (!offer.classicTrial) return@mapNotNull null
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

internal fun MealTask.menuRules(state: CoachMemoryState, now: Instant, noodles: Boolean): List<MemoryAssertion> {
    val date = LocalDate.parse(day)
    val today = now.atZone(ZoneId.systemDefault()).toLocalDate()
    val at = now.toEpochMilli()
    val active = state.active(at).filter { it.until == null || date == today }
    val meal = mapOf("breakfast" to "早餐", "lunch" to "午餐", "dinner" to "晚餐")[draft.mealType].orEmpty()
    val period = if (date.dayOfWeek.value <= 5) "工作日" else "周末"
    val query = (if (date == today) "今天" else "") + period + meal + "选餐" + if (noodles) "点面" else ""
    val rules = CoachMemoryGraph.applicable(active, query, at, draft.scene).mapNotNull { it.assertion }.toMutableList()
    if (noodles && active.any { it.key == "点面时的香菜" && it.value == "点面时不加香菜" && it.domain == "food" }) {
        rules.add(0, MemoryAssertion("coriander_leaf", "ingredient_choice", "avoid", "noodles", "legacy", at))
    }
    draft.thisMeal?.let { choice ->
        val until = choice.until
        if (until != null && (at >= until || date != today)) {
            throw MenuProblem("本餐要求仅限当天，请撤销后重新核对。")
        }
        if (choice.scene.isNotBlank() && choice.scene != draft.scene) throw MenuProblem("本餐要求与菜系不一致，请核对场景或撤销本餐要求。")
        val visible = if (state.enabled) state else CoachMemoryState(enabled = false)
        val temporary = CoachMemoryGraph.ingredientAssertion(visible, choice, id, at)
            ?: throw MenuProblem("本餐食材或别名有冲突，请重新核对。")
        rules.add(0, temporary)
    }
    if (rules.any { it.policyVersion != 1 || it.predicate !in setOf("ingredient_choice", "dish_choice", "spice_choice") ||
            it.predicate == "ingredient_choice" && (CoachMemoryGraph.names(it).isEmpty() || it.value !in setOf("avoid", "accept")) ||
            it.predicate == "dish_choice" && it.concept != "soup_noodles" ||
            it.predicate == "spice_choice" && it.concept != "spice" }) {
        throw MenuProblem("有尚未支持的偏好，请手选或更新版本。")
    }
    return rules.distinctBy { it.concept }
}

internal fun MenuItem.fact(concept: String): String =
    ingredients[concept] ?: if (concept == "coriander_leaf") coriander else "unknown"

private data class Option(
    val index: Int, val price: Int?, val preferred: Boolean, val score: Int,
    val removeNames: List<String>, val absent: List<String>, val classic: Boolean,
) {
    val remove get() = removeNames.isNotEmpty()
    val avoid get() = remove || absent.isNotEmpty()
}

internal data class PastOrders(
    val checkAgain: Map<Pair<String, String>, Long> = emptyMap(),
    val reminders: Map<String, List<String>> = emptyMap(),
)

internal fun pastOrders(tasks: List<MealTask>, learning: String, linked: Map<String, FoodEntry>): PastOrders {
    val used = tasks.flatMap { it.offers }.mapNotNull { it.reminderSource }.toSet()
    val failures = mutableMapOf<Pair<String, String>, Long>()
    val reminders = mutableMapOf<String, List<String>>()
    for (task in tasks) {
        val offer = task.offer() ?: continue
        if (offer.learning != learning || task.stage !in listOf(MealStage.NOTE, MealStage.EATEN)) continue
        val actual = task.note ?: task.draft
        if (!task.ateRecommendation(linked[task.entryId])) continue
        if (actual.response == "kitchen" && offer.restaurant.isNotEmpty()) {
            val key = offer.restaurant to offer.dish
            failures[key] = maxOf(failures[key] ?: 0, task.updatedAt)
        }
        if (actual.response == "forgot" && actual.remindOnce && offer.id !in used) reminders[offer.id] = offer.removals
    }
    return PastOrders(failures, reminders)
}

internal fun MealTask.rankMenu(
    state: CoachMemoryState, history: MealComparison?, now: Instant, past: PastOrders = PastOrders(),
): MealTask {
    val date = LocalDate.parse(day)
    val today = now.atZone(ZoneId.systemDefault()).toLocalDate()
    val budget = moneyMinor(draft.budget)
    if (draft.budget.isNotBlank() && budget == null) throw MenuProblem("请先核对预算。")
    val at = now.toEpochMilli()
    val general = menuRules(state, now, false)
    val noodles = menuRules(state, now, true)
    val soup = noodles.firstOrNull { it.concept == "soup_noodles" }?.value
    val key = state.menuKey(at)
    val previous = offers.firstOrNull { it.id == draft.pick && it.memoryKey == key }
    val unknown = linkedSetOf<String>()
    var recheck = false
    val choices = draft.menu.mapIndexedNotNull { index, item ->
        val price = item.checkedPrice?.let(::moneyMinor)
        if (!item.verified || item.id.isBlank() || item.id == previous?.candidateId ||
            item.kind !in setOf("soup", "noodles", "other") || (draft.hotOnly && item.hot != true) ||
            (budget != null && (price == null || price > budget))) return@mapIndexedNotNull null
        val isNoodle = item.kind == "soup" || item.kind == "noodles"
        if (item.kind == "soup" && soup == "avoid") return@mapIndexedNotNull null
        val rules = if (isNoodle) noodles else general
        val failure = past.checkAgain[draft.restaurant.trim() to item.label]
        if (failure != null && (item.verifiedAt ?: 0L) <= failure) {
            recheck = true
            return@mapIndexedNotNull null
        }
        val ingredients = rules.filter { it.predicate == "ingredient_choice" }
        val avoid = ingredients.filter { it.value == "avoid" }
        if (avoid.any { item.fact(it.concept) == "contains" }) return@mapIndexedNotNull null
        val missing = avoid.filter { item.fact(it.concept) !in setOf("none", "remove") }
        if (missing.isNotEmpty()) {
            missing.mapTo(unknown, CoachMemoryGraph::key)
            return@mapIndexedNotNull null
        }
        val (remove, absent) = avoid.partition { item.fact(it.concept) == "remove" }
        val liked = ingredients.count { it.value == "accept" && item.fact(it.concept) in setOf("contains", "remove") }
        val classic = avoid.singleOrNull()?.concept == "coriander_leaf" && item.kind == "soup" &&
            draft.overtime && draft.mealType == "dinner" && state.mealLearning != null
        Option(index, price, item.kind == "soup" && soup == "prefer", liked,
            remove.map(CoachMemoryGraph::key), absent.map(CoachMemoryGraph::key), classic)
    }
    if (choices.isEmpty() && unknown.isNotEmpty()) throw MenuProblem("请核对是否放${unknown.first()}，能否去掉。")
    if (choices.isEmpty() && recheck) throw MenuProblem("这家店上次没有按要求做，请重新核对这道菜。")
    if (choices.isEmpty() && previous != null) throw MenuProblem("暂无其他已核对的匹配项，可改条件或手选。")
    if (choices.isEmpty()) throw MenuProblem("没有已核对的匹配项。请核对菜类、配料、冷热和预算，也可手选。")
    val classic = choices.filter { it.preferred }.ifEmpty { choices }.all { it.classic }
    val peers = if (classic && choices.any { it.preferred }) choices.filter { it.preferred } else choices
    val trial = state.mealTrial.takeIf {
        classic && date == today && history?.available(state) == true &&
            peers.any { it.remove } && peers.any { !it.remove }
    }
    val best = peers.minWith(compareBy<Option> { (!classic || trial != null) && it.remove }
        .thenByDescending { it.score + if (it.preferred) 1 else 0 }
        .thenBy { it.price ?: Int.MAX_VALUE }.thenBy { it.index })
    val item = draft.menu[best.index]
    val reminder = past.reminders.entries.firstOrNull { (_, names) -> names.any { it in best.removeNames } }
    val offer = MenuOffer(UUID.randomUUID().toString(), item.id, day, draft.mealType, key,
        best.preferred, best.avoid, best.remove, state.mealLearning.takeIf { state.enabled }, trial, at,
        best.removeNames, best.absent, draft.restaurant.trim(), item.label, reminder?.key, best.classic)
    val chosen = if (draft.selected == best.index && draft.name == item.label) draft else draft.choose(best.index)
    return copy(draft = chosen.copy(pick = offer.id, identity = "same", response = ""),
        offers = offers + offer, shownAt = shownAt ?: at)
}

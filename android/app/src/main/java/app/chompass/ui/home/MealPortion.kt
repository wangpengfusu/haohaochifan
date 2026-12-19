package app.chompass.ui.home

import app.chompass.data.*
import app.chompass.models.*
import app.chompass.services.ai.ConstituentReconcile
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

internal fun MealDraft.withFood(food: FoodEntry) = copy(
    name = food.name, estimate = food, base = food, portionReviewed = false,
    kcal = food.calories.toString(), protein = food.protein.toString(),
    carbs = food.carbs.toString(), fat = food.fat.toString(),
)

internal fun MealDraft.record(): FoodEntry? {
    val energy = kcal.toIntOrNull()?.takeIf { it in 0..100000 } ?: return null
    fun macro(text: String) = text.toDoubleOrNull()?.takeIf { it in 0.0..10000.0 }
    val p = macro(protein) ?: return null
    val c = macro(carbs) ?: return null
    val f = macro(fat) ?: return null
    if (estimate != null && estimate.calories == energy && estimate.protein == p &&
        estimate.carbs == c && estimate.fat == f) return estimate
    return FoodEntry(name = name, calories = energy, protein = p, carbs = c, fat = f,
        source = FoodSource.MANUAL, mealType = mealType)
}

internal fun FoodEntry.withLines(lines: List<FoodConstituent>): FoodEntry {
    val total = requireNotNull(ConstituentReconcile.aggregatesFrom(lines))
    val micros = lines.map { MicronutrientValues.from(it) }
    var values = MicronutrientValues()
    for (key in MicronutrientField.entries) {
        val known = micros.mapNotNull { it[key] }
        if (known.size == lines.size) values = values.with(key, known.sum())
    }
    return values.applyTo(copy(constituents = lines, calories = total.calories, protein = total.protein,
        carbs = total.carbs, fat = total.fat, servingSizeGrams = total.servingSizeGrams,
        microsCompositionSignature = null, selectedServingQuantity = null, selectedServingUnit = null))
}

internal fun FoodEntry.portion(factor: Double): FoodEntry {
    require(factor > 0 && factor.isFinite())
    if (constituents.isNotEmpty()) return withLines(ConstituentReconcile.scaleAll(constituents, factor))
    fun scaled(n: Double) = (n * factor * 10).roundToInt() / 10.0
    return MicronutrientValues.from(this).scaled(factor).applyTo(copy(
        servingSizeGrams = servingSizeGrams?.let(::scaled), calories = (calories * factor).roundToInt(),
        protein = scaled(protein), carbs = scaled(carbs), fat = scaled(fat),
        selectedServingQuantity = selectedServingQuantity?.times(factor)))
}

internal fun MealDraft.portionQuestion(): Int? {
    val original = base ?: return null
    if (portionReviewed || original.source == FoodSource.MANUAL ||
        Regex("半碗|一半|半份|没吃|[0-9]+ *(克|g)").containsMatchIn(name)) return null
    return original.constituents.indices.filter { index ->
        val line = original.constituents[index]
        line.calories >= 160 && !Regex("油|酱料|汤底|调料").containsMatchIn(line.name)
    }.maxByOrNull { original.constituents[it].calories }
}

internal fun MealDraft.scale(index: Int?, factor: Double): MealDraft {
    val original = base ?: record() ?: return this
    val food = if (index == null) original.portion(factor) else {
        val rows = (estimate ?: original).constituents.toMutableList()
        rows[index] = original.constituents[index].scaled(factor)
        original.withLines(rows)
    }
    return withFood(food).copy(base = original, name = name, portionReviewed = true)
}

internal fun legacyMeal(entry: FoodEntry): MealTask {
    val date = entry.timestamp.atZone(ZoneId.systemDefault())
    val draft = MealDraft(time = date.toLocalTime().withNano(0).withSecond(0).toString(),
        mealType = entry.mealType).withFood(entry)
    return MealTask(id = "legacy:${entry.id}", day = date.toLocalDate().toString(),
        stage = if (entry.planned) MealStage.PLANNED else MealStage.EATEN, draft = draft,
        planned = draft.takeIf { entry.planned }, plannedDay = date.toLocalDate().toString().takeIf { entry.planned },
        entryId = entry.id.toString().takeUnless { entry.planned }, entryDigest = entry.mealDigest(),
        updatedAt = entry.timestamp.toEpochMilli())
}

internal fun mealMessage(text: String): Boolean = Regex(
    "早餐照旧|早饭照旧|刚才.{0,10}(半份|一半)|(?:昨晚|昨天|刚刚|刚才|今天).{0,12}吃了|家里?.{0,4}一碗.{0,3}米饭|帮我记一[下餐].{0,10}(餐|饭|吃)|菜单.{0,12}(挑|选|推荐)"
).containsMatchIn(text) && !Regex("朋友|如果|假如|他吃|她吃|要是|过敏|医嘱|[?？]").containsMatchIn(text)

internal suspend fun PreferencesStore.mealFromText(text: String, today: LocalDate = LocalDate.now()): List<MealTask> {
    val yesterday = text.contains("昨")
    val target = if (yesterday) today.minusDays(1) else today
    val pieces = text.split(Regex("[。；！]|[，,](?=以后)"))
    val preference = Regex("以后(?:我)?(?:点|吃)(?:汤面|面条|面)(?:时)?(?:都)?(?:别放|不放|不要放?|不加)(?:香菜|芫荽)$")
    val pref = "点面时不加香菜".takeIf { pieces.any { preference.containsMatchIn(it.trim()) } }
    val home = "家" in text && "一碗" in text && "米饭" in text && "外卖" !in text && "生米" !in text
    val grams = Regex("([0-9]{1,4})\\s*(?:克|g)").find(text)?.groupValues?.get(1)
    val memory = if (home) CoachMemoryRepository(this).current() else null
    val usual = memory?.active(System.currentTimeMillis())?.firstOrNull { it.key == "家里一碗熟米饭" }
    val meal = when {
        text.contains("早餐") || text.contains("早饭") -> "breakfast"
        text.contains("午") -> "lunch"
        text.contains("晚") -> "dinner"
        else -> MealType.currentMealId
    }
    val hour = Regex("([0-9]{1,2}|[一二三四五六七八九十])点").find(text)?.groupValues?.get(1)
    val h = hour?.let { it.toIntOrNull() ?: ("一二三四五六七八九十".indexOf(it) + 1) }
    val time = when {
        h != null && h in 0..23 -> java.time.LocalTime.of(if (h < 12 && text.contains("晚")) h + 12 else h, 0)
        yesterday -> java.time.LocalTime.of(if (meal == "dinner") 19 else 12, 0)
        else -> java.time.LocalTime.now().withSecond(0).withNano(0)
    }
    val draft = MealDraft(name = pieces.first().substringAfter("吃了").removePrefix("帮我记一下").trim('，', ' '),
        time = time.toString(), mealType = meal, preference = pref, reference = if (yesterday) "昨天 · 请核对时间" else null)
    if (home) {
        val amount = grams?.let { "${it}克" } ?: usual?.value.orEmpty()
        return listOf(MealTask(day = target.toString(), draft = draft.copy(name = "家里一碗熟米饭 $amount",
            preference = grams?.let { "家里一碗熟米饭 $amount" }, reference = if (grams == null && usual != null) "家里的常用份量" else null,
            memoryKey = if (grams == null && usual != null) memory.contextKey(System.currentTimeMillis()) else null)))
    }
    val half = text.contains("刚才") && ("一半" in text || "半份" in text)
    if (!half && "照旧" !in text) return listOf(MealTask(day = target.toString(), draft = draft))
    return withFoodRead {
        val epoch = diary.state().epoch
        val start = today.minusDays(90)
        val rows = diary.range(start, today).filterNot { it.planned }
        if (half) {
            val records = rows.associateBy { it.id.toString() }
            val tasks = chatStore.database.meals().eatenBetween(start.toString(), today.toString())
                .filter { it.entryId in records }.map { it.task() }.sortedByDescending { it.updatedAt }
                .take(5)
            val earlier = rows.asReversed().asSequence()
                .filterNot { row -> tasks.any { it.entryId == row.id.toString() } }
                .take(5 - tasks.size).map(::legacyMeal)
            return@withFoodRead (tasks + earlier).map { task ->
                val record = records.getValue(requireNotNull(task.entryId))
                val local = record.timestamp.atZone(ZoneId.systemDefault())
                task.copy(day = local.toLocalDate().toString(), entryDigest = record.mealDigest(),
                    draft = draft.copy(pick = task.draft.pick, response = task.draft.response,
                        identity = if (task.confirmedName == record.name) task.draft.identity else "",
                        mealType = record.mealType, time = local.toLocalTime().withSecond(0).withNano(0).toString(),
                        reference = "更正原记录 · ${record.calories} kcal", sourceEpoch = epoch).withFood(record).scale(null, 0.5))
            }
        }
        val templates = rows.filter { it.mealType == meal }.sortedByDescending { it.timestamp }.distinctBy { it.name }
        templates.take(5).map { old ->
            val date = old.timestamp.atZone(ZoneId.systemDefault()).toLocalDate()
            val source = old.duplicatedForLogging(java.time.Instant.now(), meal).copy(imageFilename = null, photoFilenames = emptyList())
            val food = if ("蛋" in text && "加" in text) {
                val lines = source.constituents.ifEmpty { listOf(FoodConstituent(source.name, source.calories, source.protein,
                    source.carbs, source.fat, source.servingSizeGrams ?: 0.0)) }
                source.withLines(lines + FoodConstituent("鸡蛋（估算）", 70, 6.3, 0.4, 4.8, 50.0))
                    .copy(name = source.name + " ＋ 鸡蛋")
            } else source
            MealTask(day = target.toString(), draft = draft.withFood(food).copy(reference = "沿用 $date · ${old.name}", sourceEpoch = epoch))
        }
    }
}

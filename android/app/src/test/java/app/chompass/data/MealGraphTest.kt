package app.chompass.data

import app.chompass.models.CoachMemoryCommand
import app.chompass.models.CoachMemoryGraph
import app.chompass.models.CoachMemoryState
import app.chompass.models.MemoryGraphDraft
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class MealGraphTest {
    private val monday = LocalDate.parse("2026-12-07")
    private val zone = ZoneId.systemDefault()
    private val now = monday.atTime(18, 0).atZone(zone).toInstant()
    private val menu = listOf(
        MenuItem("牛肉面", "24", index = 1, id = "beef", kind = "soup", coriander = "remove", checkedPrice = "24", verified = true),
        MenuItem("鸡蛋面", "26", index = 2, id = "egg", kind = "soup", coriander = "none", checkedPrice = "26", verified = true),
        MenuItem("豆腐饭", "22", index = 3, id = "rice", kind = "other", checkedPrice = "22", verified = true),
    )
    private val draft = MealDraft(menuMode = true, menu = menu, mealType = "dinner", overtime = true)
    private val task = MealTask(day = monday.toString(), draft = draft)

    private fun settings(preferences: List<String> = listOf("工作日晚餐喜欢汤面", "点面时别放芫荽")): CoachMemoryState {
        var state = CoachMemoryState()
        val at = now.toEpochMilli()
        for (text in preferences) {
            val source = MemoryGraphDraft(text, "settings-" + state.revision, at, zone.id)
            val decision = requireNotNull(CoachMemoryGraph.resolve(state, source, at))
            state = state.apply(CoachMemoryCommand("id-" + state.revision, state.revision, "confirm_graph",
                draft = source, graphOutcome = decision.outcome), at)
        }
        return state.apply(CoachMemoryCommand("learning", state.revision, "meal_learning"), at)
    }

    @Test fun matchScopesAndRequireThisMenusEvidence() {
        val state = settings()
        val first = task.rankMenu(state, null, now)
        assertEquals("牛肉面", first.draft.name)
        val excludeSoup = settings(listOf("点面时不吃汤面"))
        val soupOnly = task.copy(draft = draft.copy(menu = menu.take(2)))
        assertThrows(MenuProblem::class.java) { soupOnly.rankMenu(excludeSoup, null, now) }
        assertTrue(first.offers.single().remove)
        assertEquals("鸡蛋面", first.rankMenu(state, null, now).draft.name)
        assertEquals("豆腐饭", task.copy(day = monday.minusDays(1).toString()).rankMenu(state, null, now).draft.name)
        assertEquals("豆腐饭", task.rankMenu(state.copy(enabled = false), null, now).draft.name)
        val unknown = draft.copy(menu = listOf(menu.first().copy(coriander = "unknown")))
        assertThrows(MenuProblem::class.java) { task.copy(draft = unknown).rankMenu(state, null, now) }
        assertTrue(CoachMemoryGraph.applicable(state.active(now.toEpochMilli()), "点面包吃", now.toEpochMilli()).isEmpty())
    }

    @Test fun compareKnownOutcomesAcrossWeeksAndTryOnlyOnceInsideBudget() {
        val state = settings()
        fun sample(i: Int, remove: Boolean, reason: String): MealTask {
            val day = monday.minusDays(i.toLong()).toString()
            val offer = MenuOffer(day, "item", day, "dinner", "", true, true, remove, "learning", null, 0)
            val logged = MealDraft(name = "面", mealType = "dinner", pick = day,
                identity = if (reason == "cost") "changed" else "same", response = reason)
            return MealTask(day = day, stage = MealStage.NOTE, note = logged, draft = logged, offers = listOf(offer),
                selectedOffer = day, confirmedName = "面")
        }
        val samples = listOf(1, 2, 8, 9).flatMap { i ->
            listOf(sample(i, false, if (i == 1) "cost" else "ok"), sample(i, true, if (i == 1) "ok" else "forgot"))
        } + sample(4, true, "kitchen") + sample(5, true, "") + sample(28, true, "forgot")
        fun compare(tasks: List<MealTask>, memory: CoachMemoryState) = mealComparison(tasks, emptyMap(), memory, monday)
        val stats = compare(samples, state)
        assertTrue(stats.eligible)
        assertTrue(stats.directRatio == "3/4" && stats.modifyRatio == "1/4")
        assertTrue(stats.unknown == 1 && stats.external == 1)
        assertFalse(compare(samples.drop(1), state).eligible)
        val trial = state.apply(CoachMemoryCommand("one", state.revision, "meal_trial", value = stats.key), now.toEpochMilli())
        val limited = task.copy(draft = draft.copy(budget = "22")).rankMenu(trial, stats, now)
        assertEquals("豆腐饭", limited.draft.name)
        assertNull(limited.offers.single().trial)
        val first = task.rankMenu(trial, compare(samples + limited, trial), now)
        assertEquals("鸡蛋面", first.draft.name)
        assertEquals("牛肉面", task.rankMenu(trial, compare(samples + first, trial), now).draft.name)
        assertTrue(compare(samples, trial.copy(mealLearning = "new")).rows.isEmpty())
    }
}

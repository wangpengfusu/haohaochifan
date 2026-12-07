package app.chompass.ui.home

import app.chompass.models.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalTime
import java.time.LocalDate
import app.chompass.R
import java.time.Instant
import java.time.ZoneOffset
import java.util.TimeZone

class DiaryMealTimingTest {
    @Test fun clockBoundariesAndExplicitSnackAreConsistent() {
        mapOf("00:00" to "late_snack", "04:59" to "late_snack", "05:00" to "breakfast",
            "10:59" to "breakfast", "11:00" to "lunch", "13:59" to "lunch", "14:00" to "snack",
            "16:59" to "snack", "17:00" to "dinner", "20:59" to "dinner", "21:00" to "late_snack",
            "23:59" to "late_snack").forEach { (time, kind) ->
                assertEquals(time, kind, DiaryMealTiming.classify(LocalTime.parse(time)))
                assertEquals("snack", DiaryMealTiming.classify(LocalTime.parse(time), true))
            }
    }
    @Test fun groupsUseActualTimeAndKeepOriginalRecordsForEditing() {
        val oldZone=TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val food=FoodEntry(name="燕麦鸡蛋",calories=300,protein=14.0,carbs=40.0,fat=9.0,
                timestamp=Instant.parse("2026-12-07T12:25:00Z"), source=FoodSource.MANUAL,mealType="breakfast")
            val group=foodLogMealGroups(listOf(food),FoodLogSortOrder.STANDARD).single()
            assertEquals("lunch",group.meal)
            assertSame(food,group.entries.single())
            assertEquals("12:25",DiaryMealTiming.range(group.entries,ZoneOffset.UTC))
            assertEquals("late_snack",foodLogMealGroups(listOf(food.copy(timestamp=Instant.parse("2026-12-07T22:10:00Z"))),FoodLogSortOrder.LATEST_MEALS_FIRST).single().meal)
        } finally { TimeZone.setDefault(oldZone) }
    }
    @Test fun autoAfternoonSnackDoesNotBecomeAPermanentOverride() {
        val stored=DiaryMealTiming.forStorage(LocalTime.of(15,0))
        assertEquals("other",stored)
        assertEquals("dinner",DiaryMealTiming.classify(LocalTime.of(18,0),stored=="snack"))
        assertEquals("snack",DiaryMealTiming.forStorage(LocalTime.of(18,0),true))
    }
    @Test fun snackIsNotTurnedIntoDinnerAndLabelsHaveEvidence() {
        val food=FoodEntry(name="零食",calories=100,protein=1.0,carbs=10.0,fat=5.0,
            timestamp=Instant.parse("2026-12-07T18:00:00Z"),source=FoodSource.MANUAL,mealType="snack")
        assertEquals("snack",DiaryMealTiming.meal(food,ZoneOffset.UTC))
        assertTrue(DiaryMealTiming.encouragement("燕麦",5.0).contains("优质碳水"))
        assertFalse(DiaryMealTiming.encouragement("燕麦饼干",5.0).contains("优质碳水"))
        assertEquals(listOf("认真吃饭了"),DiaryMealTiming.encouragement("不明食物",0.0))
    }
    @Test fun mealSupportUsesCurrentConfirmedScheduleAndRecordedNutrients() {
        val today = LocalDate.parse("2026-12-07")
        val plan = FitnessPlan(trainingDays = listOf(1), sessionMinutes = 45)
        val food = FoodEntry(name = "Lunch", calories = 250, protein = 15.0, carbs = 25.0, fat = 5.0,
            timestamp = Instant.parse("2026-12-07T12:00:00Z"), source = FoodSource.MANUAL)
        assertEquals(R.string.home_luli_training_both, mealPlanSupport(plan, today, today, listOf(food)))
        assertEquals(R.string.home_luli_training_carbs, mealPlanSupport(plan, today, today, listOf(food.copy(protein = 0.0))))
        assertEquals(R.string.home_luli_rest_protein, mealPlanSupport(plan.copy(trainingDays = listOf(2)), today, today, listOf(food)))
        assertNull(mealPlanSupport(plan.copy(paused = true), today, today, listOf(food)))
        assertNull(mealPlanSupport(plan, today.minusDays(1), today, listOf(food)))
        assertNull(mealPlanSupport(null, today, today, listOf(food)))
    }
}

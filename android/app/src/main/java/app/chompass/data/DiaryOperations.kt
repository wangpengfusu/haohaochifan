package app.chompass.data

import app.chompass.models.DailyFoodTotals
import app.chompass.models.FoodEntry
import app.chompass.models.PendingFoodAnalysisDraft
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

interface DiaryQuery {
    fun entriesForDate(date: LocalDate): Flow<List<FoodEntry>>
    fun entriesBetween(start: LocalDate, end: LocalDate): Flow<List<FoodEntry>>
    fun dailyTotalsBetween(start: LocalDate, end: LocalDate): Flow<List<DailyFoodTotals>>
}

interface MealWriter {
    suspend fun addEntry(
        entry: FoodEntry,
        draft: PendingFoodAnalysisDraft? = null,
        clearDraft: Boolean = false,
        writeHealth: Boolean = true,
        expected: PlanBaseline? = null,
    )
    suspend fun addEntries(entries: List<FoodEntry>, writeHealth: Boolean = true)
    suspend fun updateEntry(original: FoodEntry, updated: FoodEntry)
    suspend fun deleteEntry(entry: FoodEntry)
}

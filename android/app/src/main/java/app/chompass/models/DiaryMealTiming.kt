package app.chompass.models

import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Display and logging share the same local-clock windows; snack is an explicit override. */
object DiaryMealTiming {
    val order = listOf("breakfast", "lunch", "dinner", "late_snack", "snack")
    const val guidance = "早餐 05:00–10:59 · 午餐 11:00–13:59 · 晚餐 17:00–20:59 · 夜宵 21:00–04:59；其余时段为零食，也可手动标记零食。"
    fun classify(time: LocalTime, snack: Boolean = false): String = when {
        snack -> "snack"
        time.hour in 5..10 -> "breakfast"
        time.hour in 11..13 -> "lunch"
        time.hour in 17..20 -> "dinner"
        time.hour >= 21 || time.hour < 5 -> "late_snack"
        else -> "snack"
    }
    // "other" remains clock-derived; "snack" is reserved for an explicit snack override.
    fun forStorage(time: LocalTime, snack: Boolean = false): String =
        classify(time, snack).let { if (it == "snack" && !snack) "other" else it }
    fun meal(entry: FoodEntry, zone: ZoneId = ZoneId.systemDefault()): String =
        classify(entry.timestamp.atZone(zone).toLocalTime(), entry.mealType == "snack")
    fun range(entries: List<FoodEntry>, zone: ZoneId = ZoneId.systemDefault()): String {
        val times = entries.map { it.timestamp.atZone(zone).toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm")) }.distinct().sorted()
        if (times.size <= 1) return times.firstOrNull().orEmpty()
        val gap = java.time.Duration.between(LocalTime.parse(times.first()), LocalTime.parse(times.last())).toMinutes()
        return if (gap <= 90) "${times.first()}–${times.last()}" else times.take(3).joinToString(" · ") + if (times.size > 3) " …" else ""
    }
    fun encouragement(name: String, protein: Double): List<String> {
        val result = mutableListOf<String>()
        if (Regex("燕麦|糙米|全麦|杂粮|藜麦|荞麦|红薯|玉米").containsMatchIn(name) &&
            !Regex("饼干|曲奇|蛋糕|糖|油炸|爆米花").containsMatchIn(name)) result += "优质碳水"
        if (protein >= 10 && Regex("蛋|豆|鱼|虾|牛肉|鸡肉|鸡胸|奶").containsMatchIn(name)) result += "补充蛋白质"
        if (Regex("蔬菜|青菜|菠菜|西兰花|生菜|番茄|胡萝卜").containsMatchIn(name)) result += "吃到蔬菜啦"
        return result.take(2).ifEmpty { listOf("认真吃饭了") }
    }
}

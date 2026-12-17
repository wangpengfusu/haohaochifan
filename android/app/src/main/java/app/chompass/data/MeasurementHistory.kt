package app.chompass.data

import java.time.Instant

/** Only the pre-import snapshot participates in cross-ID duplicate detection.
 * Keep the original order for ID upserts, even for unsorted legacy buckets. */
internal class MeasurementHistory<T>(private val existing: List<T>, private val date: (T) -> Instant) {
    private val ordered by lazy(LazyThreadSafetyMode.NONE) {
        if ((1 until existing.size).all { date(existing[it - 1]) <= date(existing[it]) }) existing
        else existing.sortedBy(date)
    }

    fun anyWithinMinute(at: Instant, matches: (T) -> Boolean): Boolean {
        // Both timestamps are truncated to milliseconds before the strict 60 s comparison.
        if (existing.isEmpty()) return false
        val rounded = Instant.ofEpochMilli(at.toEpochMilli())
        return anyBetween(rounded.minusMillis(59_999), rounded.plusSeconds(60).minusNanos(1), matches)
    }

    fun anyBetween(start: Instant, end: Instant, matches: (T) -> Boolean): Boolean {
        val rows = ordered
        var low = 0
        var high = rows.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (date(rows[mid]) < start) low = mid + 1 else high = mid
        }
        while (low < rows.size && date(rows[low]) <= end) {
            if (matches(rows[low])) return true
            low++
        }
        return false
    }
}

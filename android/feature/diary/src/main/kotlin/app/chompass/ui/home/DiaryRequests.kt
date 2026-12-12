package app.chompass.ui.home

/**
 * Last-requested-wins guard for activity snapshot refreshes.
 * Health Connect reads are slow and day-dependent (one aggregate call per day
 * back), so an older day's read can land after a newer one and overwrite the
 * snapshot — the "active calories of the previous day stick" bug (Codeberg
 * #22). Each refresh calls [begin]; only the read holding the current token
 * may write the snapshot ([isCurrent]). Mirrors the generation idiom used for food
 * analysis ([AnalysisRunGate]).
 */
class ActivitySnapshotRefreshGuard {
    private var generation = 0

    /** Claims the current generation for a new refresh; invalidates prior ones. */
    fun begin(): Int = ++generation

    /** True only for the most recently begun refresh. */
    fun isCurrent(gen: Int): Boolean = gen == generation
}

/**
 * Live-run slot for food analysis (Codeberg #136). Generation-gated like
 * [ActivitySnapshotRefreshGuard], but also tracks whether a run currently
 * holds the slot: only a genuinely in-flight run refuses a new one, so a
 * stale busy flag can no longer wedge every later run.
 */
class AnalysisRunGate {
    private val lock = Any()
    private var inFlight = false
    private var generation = 0

    /** Begins a run unless one is in flight; returns the new generation or null. */
    fun tryBegin(): Int? = synchronized(lock) {
        if (inFlight) return null
        inFlight = true
        ++generation
    }

    /** Cheap pre-probe for UI affordances; [tryBegin] stays authoritative. */
    fun canBegin(): Boolean = synchronized(lock) { !inFlight }

    /** Supersedes the current run: bumps the generation and releases the slot. */
    fun invalidate() = synchronized(lock) {
        ++generation
        inFlight = false
    }

    /** Releases the slot only if [gen] is still the current run. */
    fun end(gen: Int) = synchronized(lock) { if (gen == generation) inFlight = false }

    /** Callback guard: true while [gen] is the current run. */
    fun isCurrent(gen: Int) = synchronized(lock) { gen == generation }
}

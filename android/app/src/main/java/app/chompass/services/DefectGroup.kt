package app.chompass.services

/**
 * Defect families the debug seeder can install (one launch flag each). `ALL`
 * is what the umbrella `seed_defects` extra runs; groups are applied in
 * declaration order.
 */
internal enum class DefectGroup { GAPS, STALE_MICROS, LEGACY, DAYS, METRICS, TRACKERS }

package app.chompass.services.ai

/**
 * Small-cloud-model detection (goal-recalc SAFE tier + macros-only
 * constituent rows). Matches the lite/nano/haiku/mini tier of each vendor's
 * catalog (plus OpenRouter's free endpoint); everything else counts as a
 * capable cloud model. PWA twin: chompass-core/weak-model.js.
 */
fun isSmallCloudModel(model: String): Boolean {
    val m = model.lowercase()
    // "mini" only matches as trailing "-mini" — a bare "mini-" would hit
    // every "gemini-*" id.
    return listOf("flash-lite", "nano", "haiku", "-mini", "/free").any { m.contains(it) }
}

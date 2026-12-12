package app.chompass.services.ai

import app.chompass.data.responseCapFor
import app.chompass.models.AIProvider
import app.chompass.models.FoodEntry
import app.chompass.models.GapMacroField
import app.chompass.models.GapGroup
import app.chompass.models.gapReport
import app.chompass.services.InputSanitizer
import org.json.JSONObject

// Shared lines of the entry-analysis prompts ("lean" wording, A/B-validated in
// docs/benchmarks/food_accuracy — lean_units2 variant). Keep in sync with the
// production_* builders in docs/benchmarks/food_accuracy/prompts.py.
private const val ENTRY_JSON_SCHEMA_MEAL =
    """{"name":"...","calories":0,"protein":0.0,"carbs":0.0,"fat":0.0,"serving_size_grams":0.0,"emoji":"<single specific food emoji>","sugar":0.0,"added_sugar":0.0,"fiber":0.0,"saturated_fat":0.0,"monounsaturated_fat":0.0,"polyunsaturated_fat":0.0,"cholesterol":0.0,"sodium":0.0,"potassium":0.0,"trans_fat":0.0,"calcium":0.0,"iron":0.0,"magnesium":0.0,"zinc":0.0,"vitamin_a":0.0,"vitamin_c":0.0,"vitamin_d":0.0,"vitamin_b12":0.0,"vitamin_e":0.0,"vitamin_k":0.0,"folate":0.0,"omega_3":0.0,"caffeine":0.0,"unit_options":[]"""

private const val CONSTITUENT_ROW_MACROS =
    """{"name":"...","calories":0,"protein":0.0,"carbs":0.0,"fat":0.0,"serving_size_grams":0.0,"emoji":"...","unit_options":[]}"""

private const val CONSTITUENT_ROW_MICROS =
    """{"name":"...","calories":0,"protein":0.0,"carbs":0.0,"fat":0.0,"serving_size_grams":0.0,"emoji":"...","sugar":0.0,"added_sugar":0.0,"fiber":0.0,"saturated_fat":0.0,"monounsaturated_fat":0.0,"polyunsaturated_fat":0.0,"cholesterol":0.0,"sodium":0.0,"potassium":0.0,"trans_fat":0.0,"calcium":0.0,"iron":0.0,"magnesium":0.0,"zinc":0.0,"vitamin_a":0.0,"vitamin_c":0.0,"vitamin_d":0.0,"vitamin_b12":0.0,"vitamin_e":0.0,"vitamin_k":0.0,"folate":0.0,"omega_3":0.0,"unit_options":[]}"""

private const val ENTRY_JSON_SCHEMA = "$ENTRY_JSON_SCHEMA_MEAL}"

/**
 * #68: on-device entry schema — core fields only (8 vs 34). The 21-micro
 * meal schema pushes E2B replies past the litertlm output cap (truncated
 * JSON → InvalidResponse); micros are a cloud-only ask there. Parse side
 * is unchanged: missing keys parse as null micros.
 */
private const val ENTRY_JSON_SCHEMA_LEAN =
    """{"name":"...","calories":0,"protein":0.0,"carbs":0.0,"fat":0.0,"serving_size_grams":0.0,"emoji":"<single specific food emoji>","unit_options":[]}"""

private const val ENTRY_JSON_SCHEMA_WITH_CONSTITUENT_MACROS =
    """$ENTRY_JSON_SCHEMA_MEAL,"constituents":[$CONSTITUENT_ROW_MACROS]}"""

private const val ENTRY_JSON_SCHEMA_WITH_CONSTITUENTS =
    """$ENTRY_JSON_SCHEMA_MEAL,"constituents":[$CONSTITUENT_ROW_MICROS]}"""

private const val ENTRY_NUTRIENT_UNITS =
    "Calories are integers; other nutrients are numbers (grams for protein/carbs/fat/sugars/fiber/fats/omega-3; " +
        "mg for cholesterol, sodium, potassium, calcium, iron, magnesium, zinc, vitamin C, vitamin E; " +
        "mcg for vitamins A, D, B12, K and folate). serving_size_grams is the estimated total weight in grams."

private const val ENTRY_NUTRIENT_UNITS_LEAN =
    "Calories are integers; protein/carbs/fat are grams. " +
        "serving_size_grams is the estimated total weight in grams."

internal const val ENTRY_UNIT_OPTIONS_RULE =
    """unit_options entries look like {"unit":"slice","quantity":2,"grams_per_unit":180}: """ +
        "the natural non-gram unit (slice, piece, cup, ml, tbsp, can) with quantity covering " +
        "the whole analyzed amount and its weight per unit. Use [] only when no non-gram unit " +
        "fits; never use g/grams as a unit."

/** Fill/reestimate payload cap (R11): unbounded Mealie imports stress small local models. */
internal const val MAX_FILL_CONSTITUENT_ROWS = 40

private const val ENTRY_CONSTITUENTS_RULE =
    "constituents is optional. For multi-item meals, list each distinct edible item " +
        "(egg, toast, butter, drink, side) with its own macros, serving_size_grams, and " +
        "unit_options when a non-gram unit is obvious. Keep top-level fields as the meal total. " +
        "Constituent grams MUST sum to serving_size_grams within ±5%. Constituent " +
        "calories/protein/carbs/fat MUST each sum to the matching meal total within ±5%. " +
        "Include every named or clearly implied edible item; do not invent extras. Use [] " +
        "for a single undivided food."

private const val ENTRY_CONSTITUENTS_MICROS_RULE =
    "Each constituent also includes the same micronutrient fields as the meal level " +
        "(sugars, fiber, fats, cholesterol, sodium, potassium, calcium, iron, magnesium, " +
        "zinc, vitamins A/C/D/E/K/B12, folate, omega-3). Each constituent micronutrient " +
        "MUST sum to the matching meal total within ±20%."

/** Response-token cap via [responseCapFor]: 16384 for requests that may think
 *  (reasoning effort on for OpenAI-compatible providers, any Gemini — thinking
 *  counts inside the cap), flat 4096 otherwise. Not user-settable. */

/** Entry ops whose prompt embeds the constituents schema. */
internal val ENTRY_CONSTITUENT_OPS = setOf("analyzeText", "analyzeAuto", "analyzeFood", "analyzeFoodMulti", "fillEntry", "reestimateEntry")

/** #97 A5: items per auto-split batch once the entry recovery ladder is exhausted. */
internal const val ENTRY_SPLIT_BATCH_ITEMS = 4

/** #97 A5: hard cap on auto-split batches (≤16 items); longer lists fail unchanged. */
internal const val ENTRY_SPLIT_MAX_BATCHES = 4

/** Constituents JSON requested for one dispatch leg (provider + model on the wire). */
internal enum class EntryConstituentPromptKind { NONE, MACROS, MICROS, LEAN }

/**
 * Small-cloud-model detection (goal-recalc SAFE tier + macros-only
 * constituent rows). Matches the lite/nano/haiku/mini tier of each vendor's
 * catalog (plus OpenRouter's free endpoint); everything else counts as a
 * capable cloud model. PWA twin: chompass-core/weak-model.js.
 */
internal fun isSmallCloudModel(model: String): Boolean {
    val m = model.lowercase()
    // "mini" only matches as trailing "-mini" — a bare "mini-" would hit
    // every "gemini-*" id.
    return listOf("flash-lite", "nano", "haiku", "-mini", "/free").any { m.contains(it) }
}

/**
 * On-device always gets the lean entry schema (#68) — the constituents
 * toggle does not apply there. Cloud keeps [EntryConstituentPromptKind.NONE]
 * as the toggle-off full-micro schema.
 */
internal fun entryConstituentPromptKind(
    constituentsEnabled: Boolean,
    provider: AIProvider,
    model: String,
): EntryConstituentPromptKind {
    if (provider == AIProvider.ON_DEVICE) return EntryConstituentPromptKind.LEAN
    if (!constituentsEnabled) return EntryConstituentPromptKind.NONE
    return if (isSmallCloudModel(model)) EntryConstituentPromptKind.MACROS
    else EntryConstituentPromptKind.MICROS
}

internal fun entryJsonSchemaFor(kind: EntryConstituentPromptKind): String = when (kind) {
    EntryConstituentPromptKind.NONE -> ENTRY_JSON_SCHEMA
    EntryConstituentPromptKind.MACROS -> ENTRY_JSON_SCHEMA_WITH_CONSTITUENT_MACROS
    EntryConstituentPromptKind.MICROS -> ENTRY_JSON_SCHEMA_WITH_CONSTITUENTS
    EntryConstituentPromptKind.LEAN -> ENTRY_JSON_SCHEMA_LEAN
}

internal fun entryConstituentsRuleFor(kind: EntryConstituentPromptKind): String = when (kind) {
    EntryConstituentPromptKind.NONE -> ""
    EntryConstituentPromptKind.MACROS -> ENTRY_CONSTITUENTS_RULE
    EntryConstituentPromptKind.MICROS -> "$ENTRY_CONSTITUENTS_RULE $ENTRY_CONSTITUENTS_MICROS_RULE"
    EntryConstituentPromptKind.LEAN -> ""
}

/** #68: the lean schema has no micro fields, so no mg/mcg units sentence. */
internal fun entryNutrientUnitsFor(kind: EntryConstituentPromptKind): String =
    if (kind == EntryConstituentPromptKind.LEAN) ENTRY_NUTRIENT_UNITS_LEAN else ENTRY_NUTRIENT_UNITS

/**
 * Missing-field keys for the fill prompt, in stable display order. Micro
 * jsonKeys are listed only when the reply schema actually carries them —
 * MACROS (small cloud models) and LEAN (on-device) would leave those asks
 * unanswerable, and the model fills them with hallucinated zeros/nulls.
 *
 * [focus] (per-nutrient fill focus, WP6) narrows the ask: macro keys only
 * for focused groups, micro keys only when MICROS is focused, and the
 * ingredient-row ask only when every macro group is focused (constituent
 * rows carry all four macros). The default — every group — keeps the full
 * ask.
 */
internal fun fillEntryMissingKeys(
    entry: FoodEntry,
    kind: EntryConstituentPromptKind,
    focus: Set<GapGroup> = GapGroup.entries.toSet(),
): String {
    val gaps = entry.gapReport()
    val schemaCarriesMicros = kind == EntryConstituentPromptKind.NONE || kind == EntryConstituentPromptKind.MICROS
    val schemaCarriesConstituents = kind == EntryConstituentPromptKind.MACROS || kind == EntryConstituentPromptKind.MICROS
    return buildList {
        if (GapGroup.CALORIES in focus && GapMacroField.CALORIES in gaps.missingMacros) add("calories")
        if (GapGroup.PROTEIN in focus && GapMacroField.PROTEIN in gaps.missingMacros) add("protein")
        if (GapGroup.CARBS in focus && GapMacroField.CARBS in gaps.missingMacros) add("carbs")
        if (GapGroup.FAT in focus && GapMacroField.FAT in gaps.missingMacros) add("fat")
        if (schemaCarriesMicros && GapGroup.MICROS in focus) gaps.missingMicros.forEach { add(it.jsonKey) }
        if (schemaCarriesConstituents && focus.containsAll(GapGroup.MACRO_GROUPS) && gaps.zeroMacroConstituents.isNotEmpty()) {
            add("macros for each logged ingredient row")
        }
    }.joinToString(", ")
}

/**
 * True when the fill reply schema carries constituents and the entry still
 * has unanswered all-zero ingredient rows — the prompt then asks for the
 * rows' macros and pins exact name reuse so the merge's name matching hits.
 * The ask needs all four macro groups focused: constituent rows carry all
 * four macros.
 */
internal fun fillAsksConstituentMacros(
    entry: FoodEntry,
    kind: EntryConstituentPromptKind,
    focus: Set<GapGroup> = GapGroup.entries.toSet(),
): Boolean =
    (kind == EntryConstituentPromptKind.MACROS || kind == EntryConstituentPromptKind.MICROS) &&
        focus.containsAll(GapGroup.MACRO_GROUPS) &&
        entry.gapReport().zeroMacroConstituents.isNotEmpty()

/**
 * Fill grams fix: the entry parser defaults a missing serving_size_grams to
 * 100.0, which would scale a 400 g entry's fills ×4 in
 * [app.chompass.models.fillMissingFrom]. When the reply carries no usable
 * grams, trust the logged entry instead (null stays null → merge factor
 * 1.0, values treated as entry-total, matching the prompt's serving line).
 */
internal fun adaptFillServingGrams(analysis: FoodAnalysis, replyHasGrams: Boolean, entryGrams: Double?): FoodAnalysis =
    if (replyHasGrams) analysis else analysis.copy(servingSizeGrams = entryGrams)

/** True when the reply's serving_size_grams would survive the parse-time sanitizer. */
internal fun replyHasServingGrams(json: JSONObject): Boolean =
    !json.isNull("serving_size_grams") && InputSanitizer.servingGrams(json.optDouble("serving_size_grams")) != null

internal const val ENTRY_EMOJI_NULL_RULE =
    "For \"emoji\" pick the single most specific food emoji for this dish. " +
        "Use null for any nutrient you cannot estimate."

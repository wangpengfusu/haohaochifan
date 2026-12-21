package app.chompass.data

import app.chompass.models.CalorieSafety
import app.chompass.models.ChatMessage
import app.chompass.models.CoachGuide
import app.chompass.models.FitnessPlan
import app.chompass.models.applyTo
import app.chompass.models.UserProfile
import app.chompass.models.validatedDraft
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
data class PlanBaseline(
    val planRevision: Long,
    val profileRevision: Long,
    val planHash: String,
    val profileHash: String,
    val lineage: String = "",
    val dependencies: CoachDependencies? = null,
)

@Serializable
internal data class Proposal(val id: String, val baseline: PlanBaseline)

data class PlanPreview(val plan: FitnessPlan, val id: String?, val needsReview: Boolean)

internal class PlanTargetError(message: String) : IllegalArgumentException(message)

private fun PreferencesStore.checkPlanTarget(state: PlanState, plan: FitnessPlan) {
    val nutrition = plan.nutrition ?: return
    nutrition.validated()
    val profile = state.profile?.let { json.decodeFromString<UserProfile>(it) } ?: return
    val floor = CalorieSafety.floorKcal(profile.bmr)
    val ceiling = CalorieSafety.ceilingKcal(profile.tdee, floor)
    if (floor > CalorieSafety.PARSER_CEILING_KCAL) throw PlanTargetError("身体资料超出可计算范围，请先核对资料。")
    if (nutrition.calories !in floor..ceiling) {
        throw PlanTargetError("按当前身体资料，每日目标应为 $floor–$ceiling kcal，请修改后确认。")
    }
}

class PlanConflict : IllegalStateException("相关记录已更新，请重新预览草案。")

private inline fun <reified T> PreferencesStore.field(crossinline select: (PlanState) -> String?): Flow<T?> =
    plans.states.map { state ->
        select(state)?.let { raw ->
            try {
                json.decodeFromString<T>(raw)
            } catch (_: IllegalArgumentException) {
                // A damaged pre-migration field is unavailable until the original data is repaired.
                null
            }
        }
    }.distinctUntilChanged()

internal val PreferencesStore.userProfileImpl: Flow<UserProfile?> get() = field { it.profile }
internal val PreferencesStore.fitnessPlanImpl: Flow<FitnessPlan?> get() = field { it.plan }
val PreferencesStore.coachPlanDraft: Flow<FitnessPlan?> get() = field { it.draft }
val PreferencesStore.coachGuide: Flow<CoachGuide>
    get() = field<CoachGuide> { it.guide }.map { it ?: CoachGuide() }
val PreferencesStore.fitnessCompletedDates: Flow<Set<String>> get() = plans.completed

internal suspend fun PreferencesStore.setUserProfileImpl(profile: UserProfile) =
    plans.write("profile") { it.withProfile(json.encodeToString(profile)) }

internal suspend fun PreferencesStore.setFitnessPlanImpl(plan: FitnessPlan?) =
    plans.write("edit") { state ->
        plan?.nutrition?.validated()
        state.withPlan(plan?.let { json.encodeToString(it.normalized()) })
    }

suspend fun PreferencesStore.setFitnessCompleted(date: String, completed: Boolean, expectedToken: String? = null) =
    plans.setCompleted(date, completed, expectedToken)

internal suspend fun PreferencesStore.completeWelcome(defaultPlan: FitnessPlan) {
    plans.write("welcome") { state ->
        val start = if (!state.onboarded && state.plan == null) {
            state.withPlan(json.encodeToString(defaultPlan))
        } else state
        start.copy(onboarded = true)
    }
}

suspend fun PreferencesStore.updateFitnessPlan(
    expected: FitnessPlan,
    days: List<Int>,
    minutes: Int,
    title: String,
    instructions: String,
    temporaryThrough: LocalDate? = null,
    expectedToken: String? = null,
    temporaryFrom: LocalDate = LocalDate.now(),
    singleSessionId: String? = null,
) {
    // A training-only edit cannot activate or replace a legacy nutrition target.
    val updated = expected.copy(trainingDays = days, sessionMinutes = minutes, title = title,
        instructions = instructions, nutrition = null).validatedDraft().copy(nutrition = expected.nutrition)
    plans.write("edit") { state ->
        if (state.plan?.let { json.decodeFromString<FitnessPlan>(it) } != expected) throw PlanConflict()
        if (expectedToken != null && expectedToken != state.token) throw PlanConflict()
        if (temporaryThrough == null) {
            state.withPlan(json.encodeToString(updated))
        } else {
            require(temporaryFrom >= LocalDate.now() && temporaryThrough >= temporaryFrom && temporaryThrough < LocalDate.of(9999, 12, 31))
            if (singleSessionId != null) {
                val current = trainingDay(plans.prescriptions(), temporaryFrom).current
                if (temporaryThrough != temporaryFrom || current?.id != singleSessionId ||
                    plans.dao.isCompleted(temporaryFrom.toString()) ||
                    plans.dao.feedback().any { it.id == singleSessionId && it.outcome.isNotEmpty() }) throw PlanConflict()
            }
            val revision = state.planRevision + 1
            val temporary = PlanVersion.current(state, if (singleSessionId == null) "temporary" else "single").copy(
                validFrom = temporaryFrom.toString(),
                revision = revision, basedOn = state.planRevision,
                content = json.encodeToString(updated.copy(nutrition = null)),
                validTo = temporaryThrough.plusDays(1).toString(),
            )
            plans.dao.insertVersions(listOf(temporary))
            state.copy(planRevision = revision)
        }
    }
}

suspend fun PreferencesStore.saveCoachGuide(value: CoachGuide) =
    plans.write("guide") { it.copy(guide = json.encodeToString(value)) }

suspend fun PreferencesStore.planBaseline() = plans.read { it.baseline() }

val PreferencesStore.planPreview: Flow<PlanPreview?>
    get() = combine(plans.states, foodPersistence.commits, CoachMemoryRepository(this).changes.distinctUntilChanged(), untrackedDays) { state, _, _, _ ->
        val draft = state.draft ?: return@combine null
        try {
            val plan = json.decodeFromString<FitnessPlan>(draft)
            val proposal = state.proposal?.let { json.decodeFromString<Proposal>(it) }
            val current = if (proposal?.baseline?.dependencies == null) state.baseline() else coachBaseline()
            PlanPreview(plan, proposal?.id, proposal?.baseline != current)
        } catch (_: IllegalArgumentException) {
            null
        }
    }.distinctUntilChanged()

internal suspend fun PreferencesStore.propose(
    state: PlanState,
    plan: FitnessPlan?,
    baseline: PlanBaseline?,
    refresh: PlanPreview?,
): PlanState {
    if (plan == null) return state.copy(draft = null, proposal = null)
    val current = state.baseline()
    if (baseline != null) requireCurrent(state, baseline)
    if (refresh != null) {
        val id = state.proposal?.let { json.decodeFromString<Proposal>(it).id }
        val saved = state.draft?.let { json.decodeFromString<FitnessPlan>(it) }
        if (refresh.id != id || saved != refresh.plan) throw PlanConflict()
    }
    // A restored draft may need editing before it can be confirmed.
    val draft = if (refresh != null) {
        plan.copy(nutrition = null).validatedDraft().copy(nutrition = plan.nutrition)
    } else {
        checkPlanTarget(state, plan)
        plan.validatedDraft()
    }
    val proposal = Proposal(UUID.randomUUID().toString(), baseline ?: current)
    return state.copy(draft = json.encodeToString(draft), proposal = json.encodeToString(proposal))
}

suspend fun PreferencesStore.storeCoachPlanDraft(
    plan: FitnessPlan?,
    baseline: PlanBaseline? = null,
    refresh: PlanPreview? = null,
) {
    val expected = if (refresh != null) coachBaseline() else baseline
    plans.write("draft") { propose(it, plan, expected, refresh) }
}

suspend fun PreferencesStore.confirmCoachPlan(
    expected: FitnessPlan,
    edited: FitnessPlan,
    operationId: String? = null,
    message: ChatMessage? = null,
    nutritionThrough: LocalDate? = null,
): PlanReceipt {
    val validated = edited.validatedDraft()
    val content = json.encodeToString(listOf(expected, validated))
    val payload = (content + (nutritionThrough?.let { ":nutrition:$it" } ?: "")).toByteArray().chatDigest()
    lateinit var receipt: PlanReceipt
    suspend fun confirm(state: PlanState): PlanState {
        val proposal = state.proposal?.let { json.decodeFromString<Proposal>(it) }
        val id = operationId ?: proposal?.id ?: throw PlanConflict()
        plans.dao.receipt(id)?.let {
            if (it.payloadHash != payload) throw PlanConflict()
            receipt = it
            return state
        }
        val draft = state.draft?.let { json.decodeFromString<FitnessPlan>(it) }
        if (draft != expected || proposal?.id != id) throw PlanConflict()
        requireCurrent(state, proposal.baseline)
        checkPlanTarget(state, validated)
        val previous = state.plan?.let { json.decodeFromString<FitnessPlan>(it) }
        val nutrition = validated.nutrition?.copy(effectiveFrom = LocalDate.now().toString())
        val plan = validated.copy(nutrition = nutrition ?: previous?.nutrition)
        val guide = state.guide?.let { json.decodeFromString<CoachGuide>(it) } ?: CoachGuide()
        var next = if (nutritionThrough != null) {
            requireNotNull(previous) { "请先确认长期计划。" }
            requireNotNull(nutrition) { "请填写饮食目标。" }
            require(nutritionThrough >= LocalDate.now() && nutritionThrough < LocalDate.of(9999, 12, 31)) {
                "请检查饮食截止日期。"
            }
            val version = PlanVersion.current(state, "nutrition").copy(
                revision = state.planRevision + 1, basedOn = state.planRevision,
                content = json.encodeToString(previous.copy(nutrition = nutrition)),
                validTo = nutritionThrough.plusDays(1).toString(),
            )
            plans.dao.insertVersions(listOf(version))
            state.copy(planRevision = version.revision)
        } else state.withPlan(json.encodeToString(plan))
        if (nutritionThrough == null && nutrition != null && state.profile != null) {
            val profile = json.decodeFromString<UserProfile>(state.profile)
            next = next.withProfile(json.encodeToString(nutrition.applyTo(profile)))
        }
        receipt = PlanReceipt(id, payload, next.planRevision)
        plans.dao.insertReceipts(listOf(receipt))
        return next.copy(draft = null, proposal = null,
            guide = json.encodeToString(guide.copy(stage = CoachGuide.Stage.DONE)))
    }
    if (message == null) {
        plans.write("coach", ::confirm)
    } else {
        chatStore.access(this) { chat -> plans.withChat(chat, message, ::confirm) }
    }
    return receipt
}

suspend fun PreferencesStore.confirmCoachDetails(patch: CoachGuide, expected: PlanBaseline? = null) {
    plans.write("guide") { state ->
        if (expected != null) requireCurrent(state, expected)
        val old = state.guide?.let { json.decodeFromString<CoachGuide>(it) } ?: CoachGuide()
        val guide = old.copy(
            stage = if (old.stage == CoachGuide.Stage.DONE) old.stage else CoachGuide.Stage.PLAN,
            heightCm = patch.heightCm ?: old.heightCm,
            weightKg = patch.weightKg ?: old.weightKg,
            fatPercent = patch.fatPercent ?: old.fatPercent,
        )
        val next = state.copy(guide = json.encodeToString(guide))
        val previous = state.profile?.let { json.decodeFromString<UserProfile>(it) } ?: return@write next
        next.withProfile(json.encodeToString(previous.copy(
            heightCm = patch.heightCm ?: previous.heightCm,
            weightKg = patch.weightKg ?: previous.weightKg,
            bodyFatPercentage = patch.fatPercent?.div(100) ?: previous.bodyFatPercentage,
            bodyFatUpdatedAt = if (patch.fatPercent != null) Instant.now() else previous.bodyFatUpdatedAt,
        )))
    }
}

package app.chompass.ui.coach

import app.chompass.data.coachPlanDraft
import app.chompass.data.planPreview
import app.chompass.data.coachBaseline
import app.chompass.data.PlanTargetError
import app.chompass.data.planHistory
import app.chompass.services.ai.coachContext
import app.chompass.services.WeightForecast
import app.chompass.data.PlanPreview
import app.chompass.data.PlanConflict
import app.chompass.data.confirmCoachDetails
import app.chompass.data.confirmCoachPlan
import app.chompass.data.storeCoachPlanDraft
import app.chompass.models.CoachGuide
import app.chompass.models.FitnessPlan
import app.chompass.models.PlanNutrition
import app.chompass.data.coachGuide
import app.chompass.models.Bailian
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.chompass.AppContainer
import app.chompass.R
import app.chompass.data.disambiguateFoodName
import app.chompass.models.ChatMessage
import app.chompass.data.ChatCursor
import app.chompass.data.ChatChanged
import app.chompass.models.CoachMemoryCommand
import app.chompass.models.CoachMemoryGraph
import app.chompass.models.MemoryGraphDecision
import app.chompass.models.MemoryGraphDraft
import app.chompass.models.IngredientPreference
import app.chompass.models.memoryHistoryKey
import app.chompass.models.isPlanConfirmation
import app.chompass.models.planConfirmationReceipt
import app.chompass.models.CoachQuickPromptEntry
import app.chompass.models.CoachQuickPrompts
import app.chompass.models.EnergyFormat
import app.chompass.models.EnergyUnit
import app.chompass.models.FoodEntry
import app.chompass.models.LocaleFormat
import app.chompass.models.WaterEntry
import app.chompass.models.WeightEntry
import app.chompass.models.WeightGoal
import app.chompass.BuildConfig
import app.chompass.services.ai.AiError
import app.chompass.services.ai.userMessage
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.util.Base64
import java.util.UUID
import java.time.ZoneId

/**
 * Sealed wrapper around chip text — either a resource (for our preset chips,
 * so they translate) or a literal string (for user-typed sends, which already
 * go through the localized input path).
 */
sealed class CoachError {
    data class FromResource(val resId: Int) : CoachError()
    data class Literal(val message: String) : CoachError()
}

data class CoachUiState(
    val pendingDetails: CoachGuide? = null,
    val pendingBaseline: app.chompass.data.PlanBaseline? = null,
    val savedNotice: String? = null,
    val connected: Boolean = false,
    val messages: List<ChatMessage> = emptyList(),
    val hasEarlierMessages: Boolean = false,
    val historyLoading: Boolean = true,
    val historyFailed: Boolean = false,
    val sending: Boolean = false,
    val memorySources: List<app.chompass.models.CoachMemory> = emptyList(),
    val memoryProposal: CoachMemoryProposal? = null,
    val memorySaved: Boolean = false,
    val error: String? = null,
    val errorRes: Int? = null,
    val suggestions: List<CoachPromptChip> = emptyList(),
    /** A write action the coach proposed, awaiting explicit user confirmation.
     *  At most one of these is non-null at a time. */
    val pendingFood: FoodEntry? = null,
    val pendingWeight: WeightEntry? = null,
    val pendingWater: WaterEntry? = null,
)

data class CoachMemoryProposal(val command: CoachMemoryCommand, val decision: MemoryGraphDecision)

/**
 * One coach quick-prompt chip (Codeberg #155): a builtin (resource-backed,
 * translates) or a custom entry (user label + prompt).
 */
sealed interface CoachPromptChip {
    data class Builtin(val id: String, @StringRes val labelRes: Int) : CoachPromptChip
    data class Custom(val id: String, val label: String, val prompt: String) : CoachPromptChip
}

/** Stable builtin chip ids (snake case of the string-key suffix) → label resource. */
internal val CoachBuiltinPromptLabels: Map<String, Int> = mapOf(
    "predict_30_days" to R.string.coach_chip_predict_30_days,
    "lose_faster" to R.string.coach_chip_lose_faster,
    "eating_too_much" to R.string.coach_chip_eating_too_much,
    "what_dinner" to R.string.coach_chip_what_dinner,
    "gain_healthy" to R.string.coach_chip_gain_healthy,
    "eating_enough" to R.string.coach_chip_eating_enough,
    "high_protein" to R.string.coach_chip_high_protein,
    "holding_weight" to R.string.coach_chip_holding_weight,
    "average_intake" to R.string.coach_chip_average_intake,
    "macro_suggestions" to R.string.coach_chip_macro_suggestions,
    "trend" to R.string.coach_chip_trend,
    "doing_this_week" to R.string.coach_chip_doing_this_week,
    "log_advice" to R.string.coach_chip_log_advice,
)

/** Goal defaults as builtin ids; null storage falls back to these. */
internal fun coachBuiltinDefaultIds(goal: WeightGoal?): List<String> = when (goal) {
    WeightGoal.LOSE -> listOf("predict_30_days", "lose_faster", "eating_too_much", "what_dinner")
    WeightGoal.GAIN -> listOf("predict_30_days", "gain_healthy", "eating_enough", "high_protein")
    WeightGoal.MAINTAIN -> listOf("holding_weight", "average_intake", "macro_suggestions", "trend")
    else -> listOf("doing_this_week", "predict_30_days", "log_advice")
}

class CoachViewModel(private val container: AppContainer) : ViewModel() {
    private val _ui = MutableStateFlow(CoachUiState())
    val ui: StateFlow<CoachUiState> = _ui.asStateFlow()

    internal val composer = CoachComposerDraft()
    internal fun loadPhoto(read: () -> ByteArray) { if (!_ui.value.sending) composer.load(viewModelScope, read) }

    private var retryMessage: ChatMessage? = null
    private var retryImage: ByteArray? = null
    private var earlier: ChatCursor? = null
    private var generation: String? = null
    private var historyJob: kotlinx.coroutines.Job? = null

    init {
        viewModelScope.launch {
            refreshConnection()
        }
        observeHistory()

        container.coachMemoryRepository.state
            .map { it.revision }
            .distinctUntilChanged()
            .drop(1)
            .onEach { clearMemorySources() }
            .catch { clearMemorySources() }
            .launchIn(viewModelScope)

        // Live-subscribe: chips update when the goal changes in Settings or the
        // quick-prompt selection changes (#155). Null storage falls back to the
        // goal defaults; a present-but-empty selection hides the strip.
        combine(container.profileRepository.profile, container.prefs.coachQuickPrompts) { p, stored ->
            promptChipsFor(p?.goal, stored)
        }
            .onEach { chips -> _ui.value = _ui.value.copy(suggestions = chips) }
            .launchIn(viewModelScope)
    }

    private fun promptChipsFor(goal: WeightGoal?, stored: CoachQuickPrompts?): List<CoachPromptChip> {
        val defaults = coachBuiltinDefaultIds(goal).map { CoachQuickPromptEntry(id = it) }
        val entries = stored?.resolveFor(defaults) ?: defaults
        return entries.mapNotNull { entry ->
            when {
                entry.isBuiltin -> CoachBuiltinPromptLabels[entry.id]?.let {
                    CoachPromptChip.Builtin(entry.id, it)
                }
                entry.label != null && entry.prompt != null ->
                    CoachPromptChip.Custom(entry.id, entry.label, entry.prompt)
                else -> null
            }
        }
    }

    fun observeHistory() {
        historyJob?.cancel()
        earlier = null
        _ui.value = _ui.value.copy(historyLoading = true, historyFailed = false, hasEarlierMessages = false)
        historyJob = container.chatRepository.recent()
            .onEach { page ->
                if (generation != null && generation != page.generation) {
                    retryMessage = null
                    retryImage = null
                    _ui.value = _ui.value.copy(
                        pendingFood = null, pendingWeight = null, pendingWater = null, pendingDetails = null,
                        memoryProposal = null, memorySources = emptyList(), memorySaved = false, savedNotice = null,
                    )
                }
                generation = page.generation
                earlier = page.older
                _ui.value = _ui.value.copy(
                    messages = page.messages, hasEarlierMessages = earlier != null,
                    historyLoading = false, historyFailed = false,
                )
            }
            .catch { error ->
                logFailure(error)
                earlier = null
                _ui.value = _ui.value.copy(
                    messages = emptyList(), hasEarlierMessages = false,
                    historyLoading = false, historyFailed = true,
                )
            }
            .launchIn(viewModelScope)
    }

    fun loadEarlier() {
        val cursor = earlier ?: return
        if (_ui.value.historyLoading) return
        _ui.value = _ui.value.copy(historyLoading = true, historyFailed = false)
        viewModelScope.launch {
            try {
                val page = container.chatRepository.older(cursor) ?: return@launch
                if (earlier != cursor) return@launch
                earlier = page.older
                _ui.value = _ui.value.copy(
                    messages = page.messages + _ui.value.messages,
                    hasEarlierMessages = earlier != null, historyLoading = false,
                )
            } catch (error: Exception) {
                ensureActive()
                logFailure(error)
                if (earlier == cursor) _ui.value = _ui.value.copy(historyFailed = true)
            } finally {
                if (earlier == cursor) _ui.value = _ui.value.copy(historyLoading = false)
            }
        }
    }

    fun send(userText: String, imageBytes: ByteArray? = null, thumbnailBytes: ByteArray? = null, onComplete: (Boolean) -> Unit = {}) {
        val trimmed = userText.trim()
        if ((trimmed.isBlank() && imageBytes == null) || _ui.value.sending) return
        if (bailianKey.matches(trimmed)) {
            _ui.value = _ui.value.copy(sending = true, error = null, errorRes = null)
            viewModelScope.launch {
                try {
                    connectCoachKey(container, trimmed)
                    _ui.value = _ui.value.copy(sending = false, connected = true)
                } catch (e: Exception) {
                    ensureActive()
                    _ui.value = _ui.value.copy(sending = false, error = "连接失败，请检查北京百炼 Key 后再发一次。")
                }
            }
            return
        }
        if (!_ui.value.connected || trimmed.contains("sk-", ignoreCase = true)) {
            _ui.value = _ui.value.copy(error = "请单独发我百炼 Key。", errorRes = null)
            return
        }
        imageBytes?.let { container.foodAnalysis.updateFoodCompanion(it) }
        val text = trimmed.ifEmpty { container.appContext.getString(R.string.coach_image_only_message) }
        _ui.value = _ui.value.copy(sending = true, error = null, errorRes = null, savedNotice = null, memoryProposal = null,
            memorySaved = false)
        viewModelScope.launch {
          try {
            val memory = container.coachMemoryRepository.current()
            val memoryContextAt = System.currentTimeMillis()
            val contextKey = memory.contextKey(memoryContextAt)
            val memorySelection = memory.selectForContext(text, memoryContextAt)
            val historyKey = memoryHistoryKey(contextKey, memorySelection)
            val userMsg = ChatMessage(
                role = ChatMessage.Role.USER,
                content = text,
                memoryContextKey = historyKey,
                attachmentImageBase64 = thumbnailBytes?.let { Base64.getEncoder().encodeToString(it) }
            )
            val draft = MemoryGraphDraft(trimmed, userMsg.id.toString(), memoryContextAt, ZoneId.systemDefault().id)
            val local = if (imageBytes == null) CoachMemoryGraph.resolve(memory, draft, memoryContextAt) else null
            val plain = IngredientPreference.local(trimmed)
            val dynamic = plain?.let { CoachMemoryGraph.ingredientAssertion(memory, it, draft.evidenceId, memoryContextAt) }
            val tryIngredient = local == null || trimmed.startsWith("记住我的口味") || dynamic?.concept?.startsWith("ingredient:") == true
            val suggestion = if (imageBytes == null && memory.enabled && tryIngredient && IngredientPreference.canExtract(trimmed)) {
                val extracted = try {
                    kotlinx.coroutines.withTimeoutOrNull(6000) { container.foodAnalysis.extractIngredient(trimmed) }
                } catch (_: Exception) {
                    ensureActive()
                    null
                }
                extracted ?: plain ?: IngredientPreference("")
            } else null
            val proposed = draft.copy(ingredient = suggestion)
            val decision = if (suggestion == null) local else CoachMemoryGraph.resolve(memory, proposed, memoryContextAt)
            if (decision != null) {
                container.chatRepository.append(userMsg.copy(localOnly = true))
                val command = CoachMemoryCommand(UUID.randomUUID().toString(), memory.revision, "confirm_graph",
                    draft = proposed, graphOutcome = decision.outcome, graphTargets = decision.assertion?.targets.orEmpty(),
                    graphUntil = decision.until)
                _ui.value = _ui.value.copy(sending = false, memorySources = emptyList(),
                    memoryProposal = CoachMemoryProposal(command, decision), pendingDetails = null,
                    pendingFood = null, pendingWeight = null, pendingWater = null)
                retryMessage = null
                retryImage = null
                onComplete(true)
                return@launch
            }
            val retry = retryMessage
            val sameRetry = retry != null && retry.content == text && retry.memoryContextKey == historyKey &&
                ((retryImage == null && imageBytes == null) || (retryImage != null && imageBytes != null && retryImage!!.contentEquals(imageBytes))) &&
                container.chatRepository.lastMessageId() == retry.id.toString()
            if (!sameRetry) container.chatRepository.append(userMsg)
            retryMessage = if (sameRetry) retry else userMsg
            retryImage = imageBytes
            val pendingPlan = container.prefs.planPreview.first()
            if (imageBytes == null && isPlanConfirmation(trimmed) && pendingPlan != null) {
                if (pendingPlan.needsReview) throw PlanConflict()
                val receipt = planConfirmationReceipt(pendingPlan.plan)
                container.prefs.confirmCoachPlan(pendingPlan.plan, pendingPlan.plan, pendingPlan.id,
                    ChatMessage(role = ChatMessage.Role.ASSISTANT, content = receipt, memoryContextKey = historyKey))
                retryMessage = null
                retryImage = null
                _ui.value = _ui.value.copy(sending = false, savedNotice = receipt)
                onComplete(true)
                return@launch
            }
            _ui.value = _ui.value.copy(sending = true, error = null, errorRes = null)
                val turn = container.chatRepository.turn(if (sameRetry) checkNotNull(retry).id else userMsg.id, historyKey)
                val baseline = container.prefs.coachBaseline()
                val today = java.time.LocalDate.parse(requireNotNull(baseline.dependencies).day)
                val profile = container.profileRepository.current()
                val weights = container.weightRepository.entries.first()
                val bodyFats = container.bodyFatRepository.entries.first()
                val measurements = container.bodyMeasurementRepository.entries.first()
                val foods = container.diaryQuery.entriesBetween(
                    today.minusDays(WeightForecast.MAX_LOOKBACK_DAYS.toLong()), today,
                ).first().filterNot { it.planned }
                val context = container.prefs.coachContext(text,
                    (if (sameRetry) checkNotNull(retry).id else userMsg.id).toString(),
                    foods, baseline, memorySelection.map { it.id })
                val heightMetric = container.prefs.heightUnit.first() == "cm"
                val weightMetric = container.prefs.weightUnit.first() == "kg"

                val currentPlan = container.prefs.planHistory.first().on(today)
                val activeNutrition = currentPlan?.nutrition?.takeIf { it.calories in PlanNutrition.CALORIE_RANGE }
                val result = container.chatService.sendMessage(
                    history = turn.history,
                    newUserMessage = text,
                    profile = profile,
                    weights = weights,
                    bodyFats = bodyFats,
                    measurements = measurements,
                    foods = foods,
                    heightMetric = heightMetric,
                    weightMetric = weightMetric,
                    imageBytes = imageBytes,
                    context = context,
                    memoryData = listOf(context.prompt, memory.promptRows(memorySelection),
                        container.prefs.coachGuide.first().facts(),
                        "Current fitness plan DATA: " + currentPlan?.copy(nutrition = activeNutrition).toString(),
                        "Current fitness draft DATA: " + container.prefs.coachPlanDraft.first().toString()
                    ).filter(String::isNotBlank).joinToString("\n"),
                    assertMemoryContext = {
                        container.chatRepository.checkTurn(turn)
                        if (container.prefs.coachBaseline() != baseline) throw PlanConflict()
                        val current = container.coachMemoryRepository.current()
                        val now = System.currentTimeMillis()
                        check(memoryHistoryKey(current.contextKey(now), current.selectForContext(text, now)) == historyKey) { "Memory changed" }
                    },
                )
                val reply = ChatMessage(role = ChatMessage.Role.ASSISTANT, content = result.reply.trim(), memoryContextKey = historyKey)
                container.chatRepository.appendReply(turn, reply, result.proposedPlan, baseline)
                _ui.value = _ui.value.copy(
                    sending = false,
                    memorySources = memorySelection,
                    pendingBaseline = baseline,
                    pendingDetails = result.proposedDetails,
                    pendingFood = result.proposedFood,
                    pendingWeight = result.proposedWeight,
                    pendingWater = result.proposedWater,
                )
                retryMessage = null
                retryImage = null
                onComplete(true)
            } catch (_: ChatChanged) {
                _ui.value = _ui.value.copy(sending = false, error = null, errorRes = R.string.coach_history_changed)
                onComplete(false)
            } catch (e: PlanTargetError) {
                _ui.value = _ui.value.copy(sending = false, error = e.message, errorRes = null)
                onComplete(false)
            } catch (e: PlanConflict) {
                _ui.value = _ui.value.copy(sending = false, error = e.message, errorRes = null)
                onComplete(false)
            } catch (e: AiError) {
                logFailure(e)
                _ui.value = _ui.value.copy(sending = false, error = e.userMessage(container.appContext))
                onComplete(false)
            } catch (e: Throwable) {
                // Leaving the screen cancels the send; that is not a chat failure.
                ensureActive()
                logFailure(e)
                _ui.value = _ui.value.copy(
                    sending = false,
                    error = if (BuildConfig.DEBUG) e.javaClass.simpleName else null,
                    errorRes = R.string.coach_chat_failed,
                )
                onComplete(false)
            }
        }
    }

    fun confirmMemoryProposal(edited: CoachMemoryCommand? = null) {
        if (_ui.value.sending) return
        val proposal = _ui.value.memoryProposal ?: return
        if (edited == null && !proposal.decision.saveable) return
        _ui.value = _ui.value.copy(sending = true, memoryProposal = null, error = null)
        viewModelScope.launch {
            try {
                container.coachMemoryRepository.commit(edited ?: proposal.command)
                _ui.value = _ui.value.copy(memorySaved = true)
            } catch (_: Exception) {
                ensureActive()
                _ui.value = _ui.value.copy(error = "记忆未保存。资料可能已变化或安排已过期，请重新提出。")
            } finally {
                _ui.value = _ui.value.copy(sending = false)
            }
        }
    }

    fun dismissMemoryProposal() {
        _ui.value = _ui.value.copy(memoryProposal = null)
    }

    suspend fun refreshConnection() {
        val keyPresent = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            !container.keyStore.profileApiKey(Bailian.PROFILE_ID).isNullOrBlank()
        }
        _ui.value = _ui.value.copy(connected = keyPresent && container.prefs.aiFeaturesEnabled.first())
    }

    fun confirmPendingFood() {
        val entry = _ui.value.pendingFood ?: return
        confirmPending({ it.copy(pendingFood = null) }) { expected ->
            val unique = entry.copy(
                name = disambiguateFoodName(
                    entry.name,
                    container.foodRepository.existingFoodIdentityKeys(),
                )
            )
            val unit = EnergyUnit.fromStorage(container.prefs.energyUnit.first())
            val ctx = container.appContext
            val unitLabel = ctx.getString(if (unit == EnergyUnit.KJ) R.string.unit_kj else R.string.unit_kcal)
            val receipt = ctx.getString(
                R.string.coach_logged_food,
                unique.name,
                EnergyFormat.quantity(unique.calories, unit).toString(),
                unitLabel,
            )
            container.mealWriter.addEntry(unique, expected = expected)
            receipt
        }
    }

    fun confirmPendingWeight() {
        val entry = _ui.value.pendingWeight ?: return
        confirmPending({ it.copy(pendingWeight = null) }) { expected ->
            val receipt = container.appContext.getString(
                R.string.coach_logged_weight,
                LocaleFormat.decimal(entry.weightKg, 1),
            )
            container.weightRepository.addEntry(entry, expected)
            receipt
        }
    }

    fun confirmPendingWater() {
        val entry = _ui.value.pendingWater ?: return
        confirmPending({ it.copy(pendingWater = null) }) { expected ->
            val receipt = container.appContext.getString(R.string.coach_logged_water, entry.milliliters)
            container.waterRepository.add(entry, expected)
            receipt
        }
    }

    private fun confirmPending(clear: (CoachUiState) -> CoachUiState, commit: suspend (app.chompass.data.PlanBaseline) -> String) {
        if (_ui.value.sending) return
        _ui.value = _ui.value.copy(sending = true, error = null, errorRes = null)
        viewModelScope.launch {
            try {
                val receipt = commit(_ui.value.pendingBaseline ?: throw PlanConflict())
                _ui.value = clear(_ui.value)
                runCatching { container.chatRepository.append(ChatMessage(role = ChatMessage.Role.ASSISTANT, content = receipt)) }
            } catch (e: Exception) {
                ensureActive()
                logFailure(e)
                _ui.value = _ui.value.copy(error = if (e is PlanConflict) e.message else "保存失败，请重试。")
            } finally {
                _ui.value = _ui.value.copy(sending = false)
            }
        }
    }

    /** Discards whichever pending proposal is currently set. */
    fun discardPending() {
        if (_ui.value.sending || (_ui.value.pendingFood == null && _ui.value.pendingWeight == null && _ui.value.pendingWater == null)) return
        _ui.value = _ui.value.copy(pendingFood = null, pendingWeight = null, pendingWater = null)
        viewModelScope.launch {
            runCatching { container.chatRepository.append(
                ChatMessage(
                    role = ChatMessage.Role.ASSISTANT,
                    content = container.appContext.getString(R.string.coach_logged_discard),
                )
            ) }
        }
    }

    fun confirmDetails(details: CoachGuide) {
        saveConfirmed("已确认，我的健身计划里的个人信息已更新。") {
            val expected = _ui.value.takeIf { it.pendingDetails != null }?.pendingBaseline
            container.prefs.confirmCoachDetails(details, expected)
            _ui.value = _ui.value.copy(pendingDetails = null)
        }
    }

    fun reviewPlan(preview: PlanPreview) {
        saveConfirmed("请重新核对草案内容。") {
            container.prefs.storeCoachPlanDraft(preview.plan, refresh = preview)
        }
    }

    fun confirmPlan(expected: PlanPreview, edited: FitnessPlan, nutritionThrough: java.time.LocalDate? = null) {
        val receipt = if (nutritionThrough == null) planConfirmationReceipt(edited)
            else "已确认临时饮食目标，执行至 $nutritionThrough（含当天），到期恢复当时的长期目标。"
        saveConfirmed(receipt) {
            val message = ChatMessage(role = ChatMessage.Role.ASSISTANT, content = receipt,
                memoryContextKey = container.coachMemoryRepository.current().contextKey(System.currentTimeMillis()))
            container.prefs.confirmCoachPlan(expected.plan, edited, expected.id ?: throw PlanConflict(), message, nutritionThrough)
        }
    }

    fun dismissDetails() { _ui.value = _ui.value.copy(pendingDetails = null) }

    private fun saveConfirmed(receipt: String, action: suspend () -> Unit) {
        if (_ui.value.sending) return
        _ui.value = _ui.value.copy(sending = true, error = null)
        viewModelScope.launch {
            try {
                action()
                _ui.value = _ui.value.copy(savedNotice = receipt)
            } catch (e: Exception) {
                ensureActive()
                _ui.value = _ui.value.copy(error = if (e is PlanConflict || e is PlanTargetError) e.message else "保存失败，请重新确认。")
            } finally { _ui.value = _ui.value.copy(sending = false) }
        }
    }

    fun resetConversation() {
        if (_ui.value.sending || composer.loading) return
        _ui.value = _ui.value.copy(sending = true, error = null, errorRes = null)
        viewModelScope.launch {
            try {
                container.chatRepository.clearWithDraft()
                retryMessage = null
                retryImage = null
                composer.sent()
                _ui.value = _ui.value.copy(
                    pendingDetails = null, pendingFood = null, pendingWeight = null, pendingWater = null,
                    memorySources = emptyList(), memoryProposal = null, memorySaved = false, savedNotice = null,
                )
            } catch (e: Exception) {
                ensureActive()
                logFailure(e)
                _ui.value = _ui.value.copy(error = "清除失败，请重试。")
            } finally {
                _ui.value = _ui.value.copy(sending = false)
            }
        }
    }

    private fun clearMemorySources() { _ui.value = _ui.value.copy(memorySources = emptyList()) }

    fun dismissError() { _ui.value = _ui.value.copy(error = null, errorRes = null) }

    private fun logFailure(error: Throwable) {
        // Log is a stub in JVM unit tests; logging must never change the send's outcome.
        runCatching { Log.w(TAG, "Coach chat failed: ${coachFailureSummary(error)}") }
    }

    private companion object {
        const val TAG = "ChompassCoach"
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            CoachViewModel(container) as T
    }
}

/**
 * Why a send failed, for Logcat: exception types (with causes) and the top code locations.
 * Messages are left out because provider/HTTP errors can carry URLs, response text or keys.
 */
internal fun coachFailureSummary(error: Throwable): String {
    val causes = generateSequence(error) { it.cause }.take(5).joinToString(" <- ") { it.javaClass.name }
    val frames = error.stackTrace.take(3).joinToString(" | ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
    return if (frames.isEmpty()) causes else "$causes at $frames"
}

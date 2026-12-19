package app.chompass.models

import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.Serializable

@Serializable
data class MemoryAssertion(
    val concept: String,
    val predicate: String,
    val value: String,
    val scope: String = "any",
    val evidenceId: String,
    val validFrom: Long,
    val zone: String? = null,
    val relation: String = "add",
    val targets: List<String> = emptyList(),
    val policyVersion: Int = 1,
    val aliases: List<String> = emptyList(),
)

data class MemoryGraphDraft(
    val text: String,
    val evidenceId: String,
    val openedAt: Long,
    val zone: String,
    val ingredient: IngredientPreference? = null,
)

data class MemoryGraphDecision(
    val outcome: String,
    val message: String,
    val assertion: MemoryAssertion? = null,
    val until: Long? = null,
) {
    val saveable get() = outcome in setOf("add", "coexist", "replace", "override", "phase")
}

object CoachMemoryGraph {
    private data class Concept(val id: String, val label: String, val aliases: List<String>)

    private val foods = listOf(
        Concept("coriander_leaf", "香菜", listOf("香菜", "芫荽")),
        Concept("scallion", "葱", listOf("葱", "青葱", "小葱")),
        Concept("soup_noodles", "汤面", listOf("汤面")),
        Concept("ginger", "姜", listOf("姜", "生姜")),
    )
    private val subjects = Regex("^(?:请)?(?:帮我)?(?:记住|记一下)[：:，, ]*")
    private val expression = Regex("^(?!我我)(?:我)?(今天|今晚|以后|从今以后|最近|这几天)?(工作日晚餐|工作日晚饭|点面时|点面|工作日|周末|早餐|早饭|午餐|午饭|晚餐|晚饭)?(?:我)?(?:都)?(别放|不要放|不放|不加|不喜欢|喜欢吃|喜欢|不吃|想吃|可以吃)([\\p{IsHan}]{1,12})[。！!]?$")
    private val risk = Regex("过敏|医嘱|医生.{0,6}(不让|要求|建议|说)|不能吃|忌口|allerg", RegexOption.IGNORE_CASE)
    private val futureQuery = Regex("明天|后天|下[周星期月]|未来|以后|昨天|前天|上[周星期月]|过去|直到|\\d{1,4}[-月/]")
    private val foodQuery = Regex("吃|餐|饭|食|菜|外卖|辣|营养|口味|芫荽|葱|姜|点面|汤面|面条|牛肉面|鸡蛋面|拌面|炒面|拉面")

    fun resolve(state: CoachMemoryState, draft: MemoryGraphDraft, now: Long): MemoryGraphDecision? {
        if (draft.text.length > 400 || draft.evidenceId.isBlank() || draft.evidenceId.length > 80) return null
        val raw = draft.text.trim()
        val directive = subjects.containsMatchIn(raw)
        val text = raw.replaceFirst(subjects, "").replace(" ", "")
        if (risk.containsMatchIn(text) && (directive || text.startsWith("我"))) {
            return MemoryGraphDecision("safety", "这可能涉及健康限制。Luli 不会把它当作普通偏好保存，也不会用一次想吃的说法撤销已有约束。")
        }
        draft.ingredient?.let { choice ->
            if (!choice.valid()) return unclear()
            if (choice.until != null || IngredientPreference.temporary(text)) {
                return MemoryGraphDecision("turn", "这项要求只用于本餐。")
            }
            val ingredient = ingredientAssertion(state, choice, draft.evidenceId, draft.openedAt) ?: return unclear()
            return decide(state, draft, now, ingredient, null, false, false, true)
        }
        val match = expression.matchEntire(text) ?: return if (directive) unclear() else null
        val (time, scopeText, action, target) = match.destructured
        val food = foods.firstOrNull { target in it.aliases }
        if (food == null && target !in legacyLabels("spice") && !directive && scopeText.isEmpty() && time !in setOf("今晚", "今天")) {
            IngredientPreference.local(text)?.let { choice ->
                val fact = ingredientAssertion(state, choice, draft.evidenceId, draft.openedAt) ?: return unclear()
                return decide(state, draft, now, fact, null, false, false, permanent = time.isNotEmpty())
            }
        }
        val allowedLevel = when (target) {
            "辣" -> "none"
            "微辣" -> "mild"
            "中辣" -> "medium"
            "重辣" -> "hot"
            else -> null
        }
        val removal = action in setOf("别放", "不要放", "不放", "不加")
        if (removal && (food == null || food.id == "soup_noodles")) return if (directive) unclear() else null
        val value = when {
            food?.id == "soup_noodles" && action in setOf("喜欢", "喜欢吃", "想吃") -> "prefer"
            food != null && (removal || action in setOf("不喜欢", "不吃")) -> "avoid"
            food != null && action in setOf("喜欢", "喜欢吃", "想吃", "可以吃") -> "accept"
            target == "辣" && action in setOf("不吃", "不喜欢") -> "none"
            allowedLevel != null && allowedLevel != "none" && action in setOf("想吃", "可以吃", "喜欢", "喜欢吃") -> allowedLevel
            else -> return if (directive) unclear() else null
        }
        val short = time in setOf("今天", "今晚")
        if (!directive && !text.startsWith("我") && !short && scopeText !in setOf("工作日晚餐", "工作日晚饭", "点面", "点面时") && time !in setOf("以后", "从今以后")) return null
        val unclearTime = time in setOf("最近", "这几天")
        val intention = action in setOf("想吃", "可以吃")
        val permanent = time in setOf("以后", "从今以后")
        val scope = if (scopeText.isEmpty() && time == "今晚") "dinner" else scopeId(scopeText)
        if ((time == "今晚" && scope != "dinner") ||
            (short && scope in setOf("weekdays", "weekends", "weekday_dinner"))) return unclear()
        val zone = runCatching { ZoneId.of(draft.zone) }.getOrNull() ?: return unclear()
        val until = if (short) Instant.ofEpochMilli(draft.openedAt).atZone(zone).toLocalDate().plusDays(1)
            .atStartOfDay(zone).toInstant().toEpochMilli() else null
        val predicate = when (food?.id) {
            null -> "spice_choice"
            "soup_noodles" -> "dish_choice"
            else -> "ingredient_choice"
        }
        val concept = food?.id ?: "spice"
        val candidate = MemoryAssertion(concept, predicate, value, scope, draft.evidenceId, draft.openedAt, zone.id.takeIf { short })
        return decide(state, draft, now, candidate, until, unclearTime, intention, permanent)
    }

    fun ingredientAssertion(
        state: CoachMemoryState, choice: IngredientPreference, source: String, at: Long,
    ): MemoryAssertion? {
        if (!choice.valid()) return null
        val known = foods.filter { food -> choice.names.any { it in food.aliases } }
        if (known.any { it.id == "soup_noodles" } || choice.names.any { it in legacyLabels("spice") }) return null
        val matches = state.records.filter { it.status == "active" && (it.until == null || it.until > at) }
            .mapNotNull { it.assertion }.filter { existing ->
                existing.predicate == "ingredient_choice" && names(existing).any { it in choice.names }
            }
        val ids = (known.map { it.id } + matches.map { it.concept }).distinct()
        if (ids.size > 1) return null
        val id = ids.singleOrNull() ?: "ingredient:" + choice.name
        val aliases = (matches.flatMap(::names) + choice.names).distinct() - legacyLabels(id).toSet()
        if (aliases.size > 6) return null
        return MemoryAssertion(id, "ingredient_choice", if (choice.avoid) "avoid" else "accept",
            if (choice.scene.isBlank()) "any" else "scene:" + choice.scene, source, at, aliases = aliases)
    }

    fun names(assertion: MemoryAssertion) = (legacyLabels(assertion.concept) + assertion.aliases).distinct()

    private fun decide(
        state: CoachMemoryState, draft: MemoryGraphDraft, now: Long, candidate: MemoryAssertion,
        until: Long?, unclearTime: Boolean, intention: Boolean, permanent: Boolean,
    ): MemoryGraphDecision {
        val (concept, predicate, value, scope) = candidate
        val zone = runCatching { ZoneId.of(draft.zone) }.getOrNull() ?: return unclear()
        val short = until != null
        if (!state.enabled || now < draft.openedAt || (until != null && until <= now)) {
            return MemoryGraphDecision("unavailable", "记忆引用已关闭或这条安排已过期，没有保存。")
        }
        val lines = label(candidate)
        val related = state.records.filter { row ->
            row.status == "active" && (row.until == null || row.until > now) &&
                row.assertion?.let { it.concept == concept && it.predicate == predicate } == true
        }
        if (state.records.any { row ->
            row.status == "active" && row.assertion == null && (row.until == null || row.until > now) &&
                legacyOverlap(candidate, row.key, row.value, row.domain)
        }) return MemoryGraphDecision("clarify", "已有同主题的旧版手动记忆。请先到「设置 → 记忆管理」核对。")
        val overlapping = related.mapNotNull { row ->
            row.assertion?.takeIf { overlaps(it.scope, scope) }?.let { row to it }
        }
        val conflicting = overlapping.filter { (_, assertion) ->
            (assertion.value != value || (assertion.scope == scope && !names(assertion).containsAll(names(candidate)))) &&
                !(scope.startsWith("scene:") && assertion.scope == "any" && assertion.zone == null)
        }
        val differentScope = conflicting.any { (_, assertion) -> assertion.scope != scope }
        val blocked = overlapping.any { (row, _) -> row.paused }
        val matchingPhase = overlapping.any { (row, _) -> row.kind == "phase" }
        if (unclearTime) return MemoryGraphDecision("clarify", "「最近」没有明确结束日期。你是只想这次参考，还是要保存到某一天？")
        if (!short && intention && !permanent) return MemoryGraphDecision("turn", "这可以作为本轮意向，不会更改长期记忆。")
        if (blocked) return MemoryGraphDecision("clarify", "存在已暂停的同主题记忆。请到「设置 → 记忆管理」核对。")
        if (short && conflicting.any { (row, _) -> row.kind == "phase" }) return unclear()
        if (!short && conflicting.isNotEmpty() && (!permanent || differentScope || matchingPhase)) {
            return MemoryGraphDecision("clarify", "新说法与已有偏好不同。若要长期修改，请明确说「以后」，并使用一致的餐次或场景；否则不会改写。")
        }
        val sameKind = if (short) "phase" else "preference"
        if (overlapping.any { (row, assertion) -> row.kind == sameKind && assertion.scope == scope &&
                assertion.value == value && row.until == until && names(assertion).containsAll(names(candidate)) }) {
            return MemoryGraphDecision("duplicate", "这条偏好已存在，不重复保存。")
        }
        val relation = when {
            short && conflicting.isNotEmpty() -> "override"
            short -> "phase"
            conflicting.isNotEmpty() -> "replace"
            related.isNotEmpty() -> "coexist"
            else -> "add"
        }
        val reason = when (relation) {
            "override" -> "仅在以下范围临时覆盖，期满后恢复仍有效的长期偏好："
            "replace" -> "确认后长期替代旧偏好："
            "phase" -> "确认后仅当天有效："
            else -> "确认后保存为长期偏好："
        }
        val deadline = until?.let { "\n适用至 ${Instant.ofEpochMilli(it - 1).atZone(zone).toLocalDate()} 当天结束（${zone.id}）" }.orEmpty()
        val before = if (conflicting.isEmpty()) "" else "\n已有：${conflicting.joinToString("；") { (row, _) -> row.value }}"
        return MemoryGraphDecision(relation, reason + lines + before + deadline,
            candidate.copy(relation = relation, targets = conflicting.map { (row, _) -> row.id }.sorted()), until)
    }

    fun containsHealthLanguage(text: String) = risk.containsMatchIn(text)

    fun manualOverlap(rows: List<CoachMemory>, key: String, value: String, domain: String, now: Long) =
        rows.any { row ->
            val assertion = row.assertion
            row.status == "active" && (row.until == null || row.until > now) &&
                assertion != null && legacyOverlap(assertion, key, value, domain)
        }

    private fun legacyOverlap(assertion: MemoryAssertion, key: String, value: String, domain: String): Boolean {
        if (domain !in setOf("food", "general")) return false
        if (assertion.concept == "spice" && containsHealthLanguage("$key $value") && "辣" in "$key $value") return true
        val labels = names(assertion)
        return labels.any { label ->
            val oneCharacter = label.length == 1
            key.trim() == label || (!oneCharacter && (label in key || label in value)) ||
                expression.matchEntire(value.trim())?.groupValues?.get(4) == label
        }
    }

    fun label(assertion: MemoryAssertion): String {
        val prefix = when (assertion.scope) {
            "weekday_dinner" -> "工作日晚餐"
            "noodles" -> "点面时"
            "weekdays" -> "周一至周五"
            "weekends" -> "周六和周日"
            "breakfast" -> "早餐"
            "lunch" -> "午餐"
            "dinner" -> "晚餐"
            else -> if (assertion.scope.startsWith("scene:")) assertion.scope.removePrefix("scene:") + "时" else ""
        }
        val body = when (assertion.value) {
            "prefer" -> "喜欢"
            "none" -> "不吃辣"
            "mild" -> "接受微辣"
            "medium" -> "接受中辣"
            "hot" -> "接受重辣"
            else -> if (assertion.value == "avoid") "避免" else "接受"
        }
        val target = if (assertion.concept == "spice") "" else key(assertion)
        val alias = assertion.aliases.takeIf { it.isNotEmpty() }?.joinToString("、", "（含别名 ", "）").orEmpty()
        return prefix + body + target + alias
    }

    fun key(assertion: MemoryAssertion) = if (assertion.concept == "spice") "辣度"
        else foods.firstOrNull { it.id == assertion.concept }?.label ?: assertion.concept.removePrefix("ingredient:")

    fun applicable(rows: List<CoachMemory>, query: String, now: Long, scene: String? = null): List<CoachMemory> {
        val queryScopes = listOf("工作日", "周末", "早餐", "早饭", "午餐", "午饭", "晚餐", "晚饭", "今晚")
            .filter { it in query }.map { if (it == "今晚") "dinner" else scopeId(it) }.toMutableSet()
        if (queryScopes.count { it in setOf("breakfast", "lunch", "dinner") } > 1 ||
            ("weekdays" in queryScopes && "weekends" in queryScopes)) return emptyList()
        if ("weekdays" in queryScopes && "dinner" in queryScopes) queryScopes += "weekday_dinner"
        if (Regex("(?:点面|汤面|面条|牛肉面|鸡蛋面|拌面|炒面|拉面)(?!包|粉|团)").containsMatchIn(query)) queryScopes += "noodles"
        val applicable = rows.filter { row ->
            val assertion = row.assertion ?: return@filter false
            assertion.validFrom <= now && (foodQuery.containsMatchIn(query) || names(assertion).any { it in query }) &&
                (assertion.scope == "any" || assertion.scope in queryScopes ||
                    (assertion.scope.startsWith("scene:") && if (scene == null) assertion.scope.removePrefix("scene:") in query else assertion.scope == "scene:$scene")) &&
                (row.kind != "phase" || (("今天" in query || "今晚" in query) &&
                    !futureQuery.containsMatchIn(query) && assertion.zone == ZoneId.systemDefault().id))
        }
        return applicable.filterNot { row ->
            row.kind == "preference" && applicable.any { phase ->
                (phase.kind == "phase" && phase.assertion?.targets?.contains(row.id) == true) ||
                    (row.assertion?.scope == "any" && phase.assertion?.scope?.startsWith("scene:") == true &&
                        phase.assertion.concept == row.assertion.concept)
            }
        }.sortedWith(compareByDescending<CoachMemory> { it.kind == "phase" }.thenBy { it.id })
    }

    private fun unclear() = MemoryGraphDecision("clarify", "我还不能确定这条偏好的对象、范围或期限。可以试试「我不吃香菜」「以后晚饭可以吃微辣」或「今晚想吃微辣」。")
    private fun scopeId(text: String) = when (text) {
        "工作日晚餐", "工作日晚饭" -> "weekday_dinner"
        "点面", "点面时" -> "noodles"
        "工作日" -> "weekdays"
        "周末" -> "weekends"
        "早餐", "早饭" -> "breakfast"
        "午餐", "午饭" -> "lunch"
        "晚餐", "晚饭" -> "dinner"
        else -> "any"
    }

    private fun overlaps(left: String, right: String) = left == right || left == "any" || right == "any" ||
        left == "noodles" || right == "noodles" || when {
            left == "weekday_dinner" -> right in setOf("weekdays", "dinner")
            right == "weekday_dinner" -> left in setOf("weekdays", "dinner")
            else -> (left in setOf("weekdays", "weekends")) != (right in setOf("weekdays", "weekends"))
        }

    private fun legacyLabels(concept: String) = when {
        concept.startsWith("ingredient:") -> listOf(concept.removePrefix("ingredient:"))
        concept == "spice" -> listOf("辣度", "辣", "微辣", "中辣", "重辣")
        else -> foods.firstOrNull { it.id == concept }?.aliases.orEmpty()
    }
}

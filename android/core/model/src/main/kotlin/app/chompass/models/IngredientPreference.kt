package app.chompass.models

import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Editable candidate. A model response alone never authorizes persistence. */
@Serializable
data class IngredientPreference(
    val name: String,
    val alias: String = "",
    val scene: String = "",
    val avoid: Boolean = true,
    val until: Long? = null,
) {
    fun valid(): Boolean = listOf(name, alias, scene).all { part ->
        (part.isEmpty() || word.matches(part)) && !CoachMemoryGraph.containsHealthLanguage(part)
    } && name.isNotEmpty() && name != alias && !name.contains(ambiguous)

    val names get() = listOf(name, alias).filter { it.isNotEmpty() }

    fun forMeal(source: MemoryGraphDraft): IngredientPreference {
        if (!today.containsMatchIn(source.text)) return this
        val zone = ZoneId.of(source.zone)
        val nextDay = Instant.ofEpochMilli(source.openedAt).atZone(zone).toLocalDate().plusDays(1)
        return copy(until = nextDay.atStartOfDay(zone).toInstant().toEpochMilli())
    }

    companion object {
        private val today = Regex("今天|今晚|今儿")
        fun temporary(text: String) = today.containsMatchIn(text) || Regex("这顿|这餐|这次|这一餐|这一顿").containsMatchIn(text)

        private val word = Regex("[\\p{L}\\p{N}]{1,20}")
        private val ambiguous = Regex("那个|什么|一样|一点|这个|东西|还有|或者|以及|不要|不吃|[、]|^(早餐|早饭|午饭|午餐|晚餐|晚饭|饭|东西|宵夜)$")
        private val excluded = Regex("别人|朋友|同事|我妈|我爸|孩子|家人|老婆|老公|他|她|不代表|听说|提到|转述|举例|要是|不再|不一定|未必|没有说|没说|不是说|可能|好像|能否|可以吗|假[如设]|如果|据说|比如|[「」“”\"？?]|不是不|并非|过敏|不能吃|医嘱|忌口|最近|这几天")
        private val intent = Regex("不吃|别放|不要放|不加|不要加|不喜欢吃|不爱吃|免了|不碰|别给我放|别给我加|别搁|避开|喜欢吃|不要吃|不想吃|别加|不放")
        private val plain = Regex("^(?:请)?(?:帮我)?(?:记住|记一下)?[，, ]*(?:我)?(?:以后|今晚|今天|今儿)?(?:晚饭|这餐|这顿)?(?:我)?(?:都)?(不喜欢吃|不爱吃|不吃|不要放|别放|别加|不放|不加|喜欢吃)([\\p{L}]{1,20})(?:，明天照旧)?[。！!]?$")
        private val skip = Regex("^(?:我)?(?:今天|今晚|今儿)?(?:晚饭|这餐|这顿)?([\\p{L}]{1,20}?)(?:就)?免了吧?[。！!]?$")

        fun canExtract(text: String): Boolean = text.length in 2..160 && !excluded.containsMatchIn(text) &&
            !CoachMemoryGraph.containsHealthLanguage(text) && (text.startsWith("记住我的口味") ||
                intent.containsMatchIn(text) && (text.startsWith("我") || subjects.matchesAt(text, 0) || skip.matches(text)))

        @Serializable
        private data class Proposal(val name: String, val avoid: Boolean, val alias: String = "", val scene: String = "")

        fun fromResponse(text: String, response: String): IngredientPreference? {
            if (!canExtract(text)) return null
            val json = response.trim().removePrefix("```json").removeSuffix("```").trim()
            val parsed = try {
                Json.decodeFromString<Proposal>(json)
            } catch (_: IllegalArgumentException) {
                return null
            }
            val choice = IngredientPreference(parsed.name, parsed.alias, parsed.scene, parsed.avoid)
            if (!choice.valid() || choice.name !in text || choice.scene !in text) return null
            val plain = local(text)
            return choice.takeIf { plain == null || it.avoid == plain.avoid && it.name == plain.name }
        }

        private val subjects = Regex("记住|记一下|请帮我记住|以后|今天|今晚|这|今儿")

        fun local(text: String): IngredientPreference? {
            if (!canExtract(text)) return null
            val match = plain.matchEntire(text)
            val choice = if (match != null) {
                val (action, target) = match.destructured
                IngredientPreference(target, avoid = !action.startsWith("喜欢"))
            } else {
                val target = skip.matchEntire(text)?.groupValues?.get(1) ?: return null
                IngredientPreference(target)
            }
            return choice.takeIf { it.valid() }
        }
    }
}

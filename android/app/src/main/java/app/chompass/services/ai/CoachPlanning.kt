package app.chompass.services.ai

import app.chompass.models.CoachGuide
import app.chompass.models.FitnessPlan
import app.chompass.models.validatedDraft
import org.json.JSONObject

internal const val PLANNING_PROMPT = """
最后给用户出的计划要尽可能完整和有人味。你是舟舟。自然总结用户自己说过的偏好和已确认的个人信息，已有的信息不要再问。只引用对话或资料中的事实。
介绍自己的身高、体重、体脂率时，用 propose_profile_details 摘出明确说出的数字，留给用户确认；只有明确要求记一次测量时才记录体重。
用户想制定或调整健身计划时，用 propose_fitness_plan 给出完整可修改的草案。考虑目标、可用时间、器械、偏好和限制。缺少关键条件可简短询问，也可以先给容易开始的版本并说明假设。
写清目标、训练日和每次时长，训练内容包括热身、主训练的动作与次数或时长、休息和收操，以及忙碌或状态不佳时的替代、下周如何调整。用用户的语言像教练一样说话，不训诫，不虚构经历或身体限制。
计划内容按训练次序而非硬编码星期描述，具体星期由日程字段展示。只有用户在应用点确认后才生效。修改时返回完整草案。
"""

internal fun readFitnessProposal(args: JSONObject): FitnessPlan {
    val days = args.getJSONArray("trainingDays")
    fun whole(n: Any): Int {
        require(n is Number && n.toDouble() == n.toInt().toDouble())
        return n.toInt()
    }
    return FitnessPlan((0 until days.length()).map { whole(days.get(it)) }, whole(args.get("sessionMinutes")),
        title = args.getString("title"), instructions = args.getString("instructions")).validatedDraft()
}

internal fun readProfileProposal(args: JSONObject): CoachGuide {
    fun field(name: String): String {
        if (!args.has(name)) return ""
        val number = args.get(name)
        require(number is Number)
        return number.toString()
    }
    return CoachGuide().withDetails(field("heightCm"), field("weightKg"), field("fatPercent"))
}

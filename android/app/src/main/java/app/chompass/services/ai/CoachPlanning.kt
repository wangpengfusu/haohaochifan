package app.chompass.services.ai

import app.chompass.models.CoachGuide
import app.chompass.models.FitnessPlan
import app.chompass.models.PlanNutrition
import app.chompass.models.validatedDraft
import org.json.JSONObject

internal const val PLANNING_PROMPT = """
最后给用户出的计划要尽可能完整和有人味。你是Luli。自然总结用户自己说过的偏好和已确认的个人信息，已有的信息不要再问。只引用对话或资料中的事实。
已确认个人信息显示在“我的健身计划”，今日摄入只显示饮食目标和记录。介绍自己的身高、体重、体脂率时，用 propose_profile_details 摘出明确说出的数字，留给用户确认；只有明确要求记一次测量时才记录体重。
用户想制定或调整健身计划时，用 propose_fitness_plan 给出完整可修改的草案。考虑目标、可用时间、器械、偏好和限制。缺少关键条件可简短询问，也可以先给容易开始的版本并说明假设。
写清目标、训练日和每次时长，训练内容包括热身、主训练的动作与次数或时长、休息和收操，以及忙碌或状态不佳时的替代、下周如何调整。用用户的语言像教练一样说话，不训诫，不虚构经历或身体限制。
instructions 用逐场分段格式，每场以「第1次｜上肢力量」（替换序号和名称，不加书名号）开始，再各用一行「热身：」「力量：」「放松：」「提示：」填写内容。提示每场一句；使用训练次序，具体星期由日程字段展示。只有用户确认后才生效。修改时返回完整草案。
暂停或恢复训练时，同样返回完整计划草案，并设置 paused 为 true 或 false；保留饮食目标和训练内容。
制定或修改饮食、训练或综合计划必须调用 propose_fitness_plan，不能只在文字里列计划或声称已保存。返回的字段必须与文字方案一致，修改时基于当前已确认计划返回完整草案。
用户未限定只训练时，完整计划通常同时包含饮食和训练。涉及饮食目标时用 nutrition 填写每日 calories（kcal）、proteinG/carbsG/fatG（克）以及 guidance（2–3 个简短句子，合计不超过 80 个中文字符或 160 个英文字符，简单说明餐次搭配并给一个容易替换的选项，不展开解释）；宏量营养素能量需与总热量基本一致。不确定的数值先询问，不能用虚构的年龄或性别计算目标。只调整训练且没讨论饮食时可省略 nutrition，保留已确认饮食目标。
应用将在用户点击确认计划或明确发送“确认计划”后同时更新今日摄入和我的健身计划。调用工具只是生成草案，不能说已经同步；实际保存成功以应用回执为准。若上下文已有计划但用户只说确认，必须把该方案转成结构化草案供确认，不能空口回复已确认。

"""

internal fun readFitnessProposal(args: JSONObject): FitnessPlan {
    require(!args.has("paused") || args.get("paused") is Boolean) { "暂停状态格式错误。" }
    val days = args.getJSONArray("trainingDays")
    fun whole(n: Any): Int {
        require(n is Number && n.toDouble() == n.toInt().toDouble())
        return n.toInt()
    }
    return FitnessPlan((0 until days.length()).map { whole(days.get(it)) }, whole(args.get("sessionMinutes")),
        title = args.getString("title"), instructions = args.getString("instructions"), paused = args.optBoolean("paused", false),
        nutrition = (if (!args.has("nutrition") || args.isNull("nutrition")) null else args.getJSONObject("nutrition"))?.let { n -> PlanNutrition(
            whole(n.get("calories")), whole(n.get("proteinG")), whole(n.get("carbsG")), whole(n.get("fatG")), n.getString("guidance")
        ).validated() }).validatedDraft()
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

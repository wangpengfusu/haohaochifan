package app.chompass.ui.home

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.chompass.data.*
import app.chompass.models.CoachMemoryGraph
import app.chompass.models.CoachMemoryState
import app.chompass.models.IngredientPreference
import java.time.Instant
import java.util.UUID

@Composable
private fun Choices(title: String, choices: Map<String, String>, selected: String, change: (String) -> Unit) {
    Text(title, style = MaterialTheme.typography.labelLarge)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        choices.forEach { (id, label) ->
            FilterChip(selected == id, { change(id) }, { Text(label) })
        }
    }
}

@Composable
internal fun MenuFacts(
    task: MealTask, busy: Boolean, memory: CoachMemoryState?, update: (MealDraft) -> Unit,
    notify: (String) -> Unit, rank: () -> Unit,
) {
    val d = task.draft
    val now = Instant.now()
    val currentKey = memory?.menuKey(now.toEpochMilli())
    val state = memory?.takeIf { it.enabled } ?: CoachMemoryState(enabled = false)
    var avoid by remember { mutableStateOf("") }
    if (d.thisMeal != null) {
        Text("仅这餐 · " + (if (d.thisMeal.avoid) "避开" else "喜欢") + d.thisMeal.names.joinToString(" / "))
        TextButton({ update(d.copy(thisMeal = null, pick = null)) }) { Text("撤销本餐要求") }
    } else {
        OutlinedTextField(avoid, { avoid = it.take(20) }, label = { Text("仅这餐避开的食材，可选") }, singleLine = true)
        if (avoid.isNotBlank()) {
            val choice = IngredientPreference(avoid.trim())
            TextButton(enabled = CoachMemoryGraph.ingredientAssertion(state, choice, task.id, now.toEpochMilli()) != null,
                onClick = { update(d.copy(thisMeal = choice, pick = null)); avoid = "" }) { Text("仅这餐生效") }
        }
    }
    val item = d.menu.getOrNull(d.selected)
    var name by remember { mutableStateOf("") }
    OutlinedTextField(name, { name = it.take(100) }, label = { Text("手填菜单 · 菜名与规格") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    TextButton(enabled = !busy && name.isNotBlank() && d.menu.size < 30, onClick = {
        val row = MenuItem(name.trim(), "", index = d.menu.size + 1, id = UUID.randomUUID().toString())
        update(d.copy(menu = d.menu + row).choose(d.menu.size))
        name = ""
    }) { Text("添加一道菜") }
    if (item == null) return
    fun replace(row: MenuItem) {
        val menu = d.menu.toMutableList()
        menu[d.selected] = row
        update(d.copy(menu = menu, pick = null))
    }
    fun edit(row: MenuItem) = replace(row.copy(verified = false, checkedPrice = null))
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(item.label, style = MaterialTheme.typography.titleMedium)
            if (item.evidence.isNotBlank()) Text("菜单摘录待核对 · ${item.evidence}")
            Choices("菜类", mapOf("soup" to "汤面", "noodles" to "其他面", "other" to "其他菜"), item.kind) {
                edit(item.copy(kind = it))
            }
            Row {
                Checkbox(item.hot == true, { edit(item.copy(hot = it)) })
                Text("确认为热食")
            }
            val rules = try {
                task.menuRules(state, now, item.kind in listOf("noodles", "soup"))
            } catch (_: java.time.DateTimeException) {
                emptyList()
            } catch (_: MenuProblem) {
                emptyList()
            }
            rules.filter { it.predicate == "ingredient_choice" }.forEach { rule ->
                val names = CoachMemoryGraph.names(rule).joinToString(" / ")
                val intent = if (rule.value == "avoid") "避开" else "偏好"
                Choices("$intent · $names", mapOf("unknown" to "未知", "none" to "不含",
                    "remove" to "可去", "contains" to "含有"), item.fact(rule.concept)) { fact ->
                    edit(item.copy(ingredients = item.ingredients + (rule.concept to fact)))
                }
            }
            OutlinedButton(enabled = !busy, onClick = {
                when {
                    d.name != item.label -> notify("菜名已变化，请重新选取或添加。")
                    item.kind == "unknown" -> notify("请先选择菜类。")
                    d.price.isNotBlank() && (!d.priceConfirmed || moneyMinor(d.price) == null) -> notify("请先核对标价，或清空价格。")
                    else -> replace(item.copy(verified = true, verifiedAt = System.currentTimeMillis(), checkedPrice = d.price.takeIf { it.isNotBlank() },
                        checkedAt = d.verifiedAt, priceSource = d.priceSource,
                        id = item.id.ifBlank { UUID.randomUUID().toString() }))
                }
            }) { Text(if (item.verified) "已核对这道菜" else "核对这道菜") }
        }
    }
    Row {
        Checkbox(d.overtime, { update(d.copy(overtime = it, pick = null)) })
        Text("这餐在加班")
    }
    val count = d.menu.count { it.verified }
    Button(enabled = !busy && count > 0, onClick = rank) { Text(if (d.pick != null && task.offers.any { it.id == d.pick && it.memoryKey == currentKey }) "换一个推荐" else "从已核对的 $count 道菜里推荐") }
    task.offers.firstOrNull { it.id == d.pick }?.let { offer ->
        if (currentKey == offer.memoryKey) {
            val price = if (d.priceConfirmed) "　¥${d.price}" else ""
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Luli 推荐 · ${item.label}$price", style = MaterialTheme.typography.titleMedium)
                    Text(offer.explanation())
                }
            }
        } else Text("偏好已变化，请重新推荐或手选。")
    }
}

@Composable
internal fun MealResponse(task: MealTask, learning: String?, update: (MealDraft) -> Unit) {
    val offer = task.offer() ?: return
    val d = task.draft
    if (d.identity != "same" || d.name.trim() != task.planned?.name?.trim()) {
        Choices("还是推荐的那道菜吗？", mapOf("same" to "是，改了描述", "changed" to "换菜了"), d.identity) {
            update(d.copy(identity = it, pick = offer.id.takeIf { _ -> it == "same" }, response = ""))
        }
    }
    if (learning == null || learning != offer.learning) {
        Text("在设置 → 记忆管理开启本机选餐反馈后，可记录点单结果。")
        return
    }
    if (d.identity == "changed") {
        Choices("换菜原因（可跳过）", mapOf("sold" to "卖完了", "cost" to "太贵", "hard" to "备注麻烦", "" to "跳过"),
            d.response) { update(d.copy(response = it)) }
    } else if (offer.remove && d.identity == "same") {
        Choices("去掉${offer.removals.joinToString("、").ifEmpty { "香菜" }}顺利吗？", mapOf("ok" to "顺利", "forgot" to "忘了选", "kitchen" to "选了但没改", "" to "跳过"),
            d.response) { update(d.copy(response = it, remindOnce = false)) }
        if (d.response == "forgot" && offer.removals.isNotEmpty()) {
            Row {
                Checkbox(d.remindOnce, { update(d.copy(remindOnce = it)) })
                Text("下次需要去掉同一食材时，提醒我一次")
            }
        }
        if (d.response == "kitchen" && offer.restaurant.isNotEmpty()) Text("下次会请你重新核对这家店的这道菜。")
    } else if (d.identity == "same") {
        Choices("直接点方便吗？", mapOf("ok" to "方便", "inconvenient" to "不方便", "kitchen" to "配料不符", "" to "跳过"),
            d.response) { update(d.copy(response = it)) }
    }
}

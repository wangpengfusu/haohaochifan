package app.chompass.ui.home

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.chompass.data.*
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
    task: MealTask, busy: Boolean, currentKey: String?, update: (MealDraft) -> Unit,
    notify: (String) -> Unit, rank: () -> Unit,
) {
    val d = task.draft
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
            Choices("香菜 / 芫荽", mapOf("unknown" to "未知", "none" to "不含", "remove" to "可去", "contains" to "含有"),
                item.coriander) { edit(item.copy(coriander = it)) }
            OutlinedButton(enabled = !busy, onClick = {
                when {
                    d.name != item.label -> notify("菜名已变化，请重新选取或添加。")
                    item.kind == "unknown" -> notify("请先选择菜类。")
                    d.price.isNotBlank() && (!d.priceConfirmed || moneyMinor(d.price) == null) -> notify("请先核对标价，或清空价格。")
                    else -> replace(item.copy(verified = true, checkedPrice = d.price.takeIf { it.isNotBlank() },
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
    if (learning == null || learning != offer.learning) return
    if (d.identity == "changed") {
        Choices("换菜原因（可跳过）", mapOf("sold" to "卖完了", "cost" to "太贵", "hard" to "备注麻烦", "" to "跳过"),
            d.response) { update(d.copy(response = it)) }
    } else if (offer.remove && d.identity == "same") {
        Choices("去香菜这一步顺利吗？", mapOf("ok" to "顺利", "forgot" to "忘了选", "kitchen" to "选了但没改", "" to "跳过"),
            d.response) { update(d.copy(response = it)) }
    } else if (d.identity == "same") {
        Choices("直接点方便吗？", mapOf("ok" to "方便", "inconvenient" to "不方便", "" to "跳过"),
            d.response) { update(d.copy(response = it)) }
    }
}

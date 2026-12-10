package app.chompass.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.chompass.AppContainer
import app.chompass.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun ExternalHealthSettingsScreen(container: AppContainer, onBack: () -> Unit) {
    SettingsSubScreen(title = stringResource(R.string.fitness_watch_settings_title), onBack = onBack) {
        ExternalHealthSection(container)
    }
}

@Composable
internal fun ExternalHealthSection(container: AppContainer) {
    val bridge = container.externalHealthSync
    val state by bridge.state.collectAsState()
    var address by remember { mutableStateOf(state.address) }
    var key by remember { mutableStateOf(bridge.savedKey()) }
    var allowHttp by remember { mutableStateOf(state.allowLanHttp) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf(bridge.loadError ?: "") }
    var confirmDisconnect by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val dateFormat = remember { DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()) }
    fun runAction(block: suspend () -> String) {
        busy = true
        scope.launch {
            try { message = block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                message = when (e) {
                    is java.net.ConnectException, is java.net.SocketTimeoutException,
                    is java.net.UnknownHostException -> "无法连接电脑。检查同一 Wi-Fi、服务是否启动、IP 地址和防火墙。"
                    else -> e.message ?: "同步失败，请检查连接设置"
                }
            } finally { busy = false }
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HorizontalDivider()
        Text("外部健康数据 · 电脑同步", style = MaterialTheme.typography.titleMedium)
        Text("从 iPhone 快捷指令经电脑导入。体重、体脂写入身体记录，并按现有规则更新个人资料；Apple Watch 来源的步数和活动能量也可在健身计划的个人信息查看，不调整热量目标。")
        OutlinedTextField(value = address, onValueChange = {
            if (address.trimEnd('/') == state.address && it.trimEnd('/') != state.address) key = ""
            address = it
        }, enabled = !busy,
            label = { Text("电脑服务地址") }, placeholder = { Text("http://192.168.1.20:8765") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = key, onValueChange = { key = it }, enabled = !busy,
            label = { Text("读取密钥（read）") }, visualTransformation = PasswordVisualTransformation(),
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Row {
            Checkbox(checked = allowHttp, onCheckedChange = { allowHttp = it }, enabled = !busy)
            Text("允许可信局域网 HTTP：数据和密钥在 Wi-Fi 内不加密。只在自己的网络使用。", Modifier.padding(top = 8.dp))
        }
        Button(enabled = !busy, onClick = {
            runAction {
                bridge.save(address, key, allowHttp)
                val count = bridge.sync()
                "同步完成：接收 $count 条新增或更新记录。重复同步不会重复添加。"
            }
        }) { Text(if (busy) "同步中…" else "保存并立即同步") }
        if (message.isNotEmpty()) Text(message)
        Text("最近同步：" + state.lastSync.takeIf { it.isNotEmpty() }?.let { dateFormat.format(Instant.parse(it)) }.orEmpty().ifEmpty { "尚未同步" })
        if (state.records.isEmpty()) Text("暂无外部健康记录。先在 iPhone 运行快捷指令，再点击同步。")
        else {
            Text("本机保留 ${state.records.size} 条外部来源记录", style = MaterialTheme.typography.labelLarge)
            // Group activity by source and local date; never combine phone and watch sources.
            val activity = state.records.filter { it.type == "steps" || it.type == "active_energy" }
                .groupBy { Triple(it.instant().atZone(ZoneId.systemDefault()).toLocalDate(), it.source, it.type) }
                .entries.sortedByDescending { it.key.first }.take(12)
            activity.forEach { (group, rows) ->
                val label = if (group.third == "steps") "步" else "kcal"
                Text("${group.first} · ${group.second}：${"%.1f".format(rows.sumOf { it.value })} $label（已导入样本合计）")
            }
            Text("按来源分别汇总，不代表苹果健康去重后的全天总量；跨午夜样本按开始日期归属。")
            Text("最近 10 条样本", style = MaterialTheme.typography.labelLarge)
            state.records.sortedByDescending { it.measured_at }.take(10).forEach { row ->
                val label = when (row.type) { "weight" -> "体重"; "body_fat" -> "体脂"; "steps" -> "步数"; else -> "活动能量" }
                Text("${dateFormat.format(row.instant())} $label ${row.value} ${row.unit}\n${row.source}")
            }
        }
        TextButton(enabled = !busy, onClick = {
            runAction { bridge.resetCursor(); "已重置读取进度，下次将重新读取服务全部记录；既有身体记录保留。" }
        }) { Text("重置读取进度") }
        TextButton(enabled = !busy, onClick = { confirmDisconnect = !confirmDisconnect }) { Text("断开并清除外部缓存") }
        if (confirmDisconnect) {
            Text("将删除此处的连接、密钥和来源缓存。已导入身体趋势的体重、体脂保留，可在身体记录中删除。电脑端记录也保留。")
            Button(enabled = !busy, onClick = {
                runAction {
                    bridge.disconnect(); address = ""; key = ""; allowHttp = false; confirmDisconnect = false
                    "已断开连接并清除外部缓存。"
                }
            }) { Text("确认断开") }
        }
    }
}

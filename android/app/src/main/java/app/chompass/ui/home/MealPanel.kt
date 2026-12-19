package app.chompass.ui.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.RestaurantMenu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.chompass.AppContainer
import app.chompass.data.*
import app.chompass.models.*
import app.chompass.services.ai.toFoodEntry
import app.chompass.ui.coach.CoachInputTag
import app.chompass.ui.coach.readCoachPhoto
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class MealRequest(val text: String, val image: ByteArray?, val menu: Boolean, val ingredient: IngredientPreference? = null)

private fun MealTask.editEntry(food: FoodEntry): MealTask {
    val time = food.timestamp.atZone(ZoneId.systemDefault())
    return copy(day = time.toLocalDate().toString(), entryDigest = food.mealDigest(),
        draft = draft.withFood(food).copy(mealType = food.mealType, portionReviewed = true,
            identity = if (selectedOffer != null && food.name != confirmedName) "" else draft.identity,
            time = time.toLocalTime().withNano(0).withSecond(0).toString()))
}

@Composable
internal fun MealPanel(
    container: AppContainer, day: LocalDate,
    request: MealRequest? = null,
    onOpened: () -> Unit = {},
    onDiary: ((LocalDate) -> Unit)? = null,
    logged: List<FoodEntry> = emptyList(),
    coachComposer: (@Composable (pending: CoachInputTag?, record: CoachInputTag, menu: CoachInputTag, notice: String) -> Unit)? = null,
) {
    val prefs = container.prefs
    val inCoach = coachComposer != null
    val flow = remember(day, inCoach) { prefs.chatStore.database.meals().visible(day.toString().takeUnless { inCoach }) }
    val rows by flow.collectAsState(initial = emptyList())
    val tasks = remember(rows, day, logged, inCoach) {
        rows.map { it.task() }.filter { task ->
            when (task.stage) {
                MealStage.EATEN -> !inCoach && logged.any { it.id.toString() == task.entryId }
                MealStage.CLOSED -> false
                else -> inCoach || task.day == day.toString()
            }
        }.sortedByDescending { it.updatedAt }
    }
    val pendingCount = tasks.count { it.stage == MealStage.NOTE && it.day == day.toString() }
    var editing by remember { mutableStateOf<MealTask?>(null) }
    var choices by remember { mutableStateOf(emptyList<MealTask>()) }
    var notice by remember { mutableStateOf("") }
    LaunchedEffect(request) {
        val incoming = request ?: return@LaunchedEffect
        try {
            val options = if (incoming.image != null || incoming.menu) {
                val budget = Regex("([0-9]+(?:[.][0-9]+)?)\\s*元").find(incoming.text)?.groupValues?.get(1).orEmpty()
                val photo = incoming.image?.let { bytes -> MealPhoto(bytes, container.imageStore) }
                val input = MealTask(day = day.toString(), draft = MealDraft(menuMode = incoming.menu,
                    thisMeal = incoming.ingredient, scene = incoming.ingredient?.scene.orEmpty(),
                    name = if (incoming.menu) "" else incoming.text, budget = budget, hotOnly = incoming.text.contains("热"), overtime = incoming.text.contains("加班"),
                    mealType = if (incoming.text.contains("晚") || incoming.text.contains("加班")) "dinner" else MealType.currentMealId))
                listOf(prefs.commitMeal(input, MealAction.SAVE, photo = photo))
            } else prefs.mealFromText(incoming.text, day)
            when (options.size) {
                0 -> notice = "找不到原记录，请选择其他餐食或手动填写。"
                1 -> editing = options.single()
                else -> choices = options
            }
            onOpened()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { notice = "未能保存草稿，请重试。" }
    }
    if (choices.isNotEmpty()) AlertDialog(onDismissRequest = { choices = emptyList() },
        title = { Text("选择对应的一餐") }, text = { Column {
            choices.forEach { option ->
                TextButton(onClick = { editing = option; choices = emptyList() }) {
                    Text("${option.day} ${option.draft.time}  ${option.draft.name} · ${option.draft.reference}")
                }
            }
        } }, confirmButton = { TextButton(onClick = { choices = emptyList() }) { Text("取消") } })
    if (coachComposer != null) {
        val pending = listOf(MealStage.NOTE, MealStage.PLANNED, MealStage.DRAFT).firstNotNullOfOrNull { stage ->
            tasks.firstOrNull { it.stage == stage }
        }
        val pendingTag = pending?.let { task ->
            val label = when (task.stage) {
                MealStage.NOTE -> "补营养"
                MealStage.PLANNED -> "核对待吃"
                else -> "继续草稿"
            }
            val name = (task.note ?: task.planned ?: task.draft).name
            CoachInputTag(label, if (name.isBlank()) label else "$label：$name", Icons.Outlined.History) {
                editing = task.copy(day = task.draft.editDay ?: task.day)
            }
        }
        coachComposer(
            pendingTag,
            CoachInputTag("记一餐", icon = Icons.Outlined.EditNote) { editing = MealTask(day = day.toString()) },
            CoachInputTag("拍菜单选餐", icon = Icons.Outlined.RestaurantMenu) {
                editing = MealTask(day = day.toString(), draft = MealDraft(menuMode = true))
            },
            notice,
        )
    } else {
        var show by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { editing = MealTask(day = day.toString()) }) { Text("记一餐") }
                OutlinedButton(onClick = { editing = MealTask(day = day.toString(), draft = MealDraft(menuMode = true)) }) { Text("拍菜单选餐") }
                if (tasks.isNotEmpty()) TextButton(onClick = { show = !show }) {
                    Text(if (show) "收起" else "我的餐食 · ${tasks.size}")
                }
            }
            if (pendingCount > 0) {
                val known = logged.filterNot { it.planned }
                Text(if (known.isEmpty()) "热量待补 · $pendingCount 餐"
                    else "已估算 ${known.sumOf { it.calories }} kcal · 另 $pendingCount 餐待补")
            }
            if (notice.isNotBlank()) Text(notice, style = MaterialTheme.typography.bodySmall)
            val visible = if (show) tasks else tasks.take(3)
            Column(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
                visible.forEach { task ->
                    val label = when (task.stage) {
                        MealStage.PLANNED -> "待吃 · 未计入"
                        MealStage.EATEN -> "修改份量 / 撤销"
                        MealStage.NOTE -> "已吃 · 营养待补"
                        else -> "继续编辑"
                    }
                    val food = logged.find { it.id.toString() == task.entryId }
                    val name = if (task.draft.memoryKey != null) "常用份量待核对" else food?.name ?: (task.note?.name ?: task.planned?.name?.takeIf { task.stage == MealStage.PLANNED } ?: task.draft.name).ifBlank { "餐食草稿" }
                    TextButton(onClick = { editing = food?.let(task::editEntry) ?: task.copy(day = task.draft.editDay ?: task.day) }) {
                        val energy = task.planned?.kcal?.takeIf { task.stage == MealStage.PLANNED && it.isNotBlank() }
                        Text("${if (task.day == day.toString()) "" else task.day + " "}$name · $label" +
                            (energy?.let { " · 约 $it kcal" } ?: ""))
                    }
                }
            }
        }
    }
    editing?.let { task ->
        key(task.id) {
            MealEditor(container, task, onClose = { editing = null }, onDone = { result ->
                editing = null
                notice = when (result.stage) {
                    MealStage.PLANNED -> "已加入 ${result.day} 待吃，确认实吃后更新合计。"
                    MealStage.EATEN -> "已保存到 ${result.day} · ${result.draft.kcal} kcal"
                    MealStage.NOTE -> "已记下，营养待补。"
                    else -> "已更新"
                }
                container.applicationScope.launch {
                    runCatching { container.foodRepository.retryPendingHealthWrites() }
                    if (task.photo != null || result.stage == MealStage.CLOSED || result.stage == MealStage.EATEN)
                        runCatching { container.foodRepository.pruneOrphanedImages() }
                }
                if (result.stage != MealStage.CLOSED) onDiary?.invoke(LocalDate.parse(result.day))
            })
        }
    }
}

@Composable
private fun Field(value: String, label: String, modifier: Modifier = Modifier, change: (String) -> Unit) {
    OutlinedTextField(value, { change(it.take(240)) }, modifier = modifier.fillMaxWidth(),
        label = { Text(label) }, singleLine = true)
}

@Composable
private fun MealEditor(container: AppContainer, start: MealTask, onClose: () -> Unit, onDone: (MealTask) -> Unit) {
    val ctx = LocalContext.current
    val prefs = container.prefs
    val scope = rememberCoroutineScope()
    var task by remember { mutableStateOf(start) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var conflict by remember { mutableStateOf(false) }
    var autoSaved by remember { mutableStateOf(start.takeUnless { it.revision == 0L && it.draft.name.isNotBlank() }) }
    val memory by remember(container) { container.coachMemoryRepository.state }.collectAsState(initial = null)
    val d = task.draft
    LaunchedEffect(memory, d.memoryKey) {
        val state = memory ?: return@LaunchedEffect
        if (d.memoryKey != null && state.contextKey(System.currentTimeMillis()) != d.memoryKey) {
            task = task.copy(draft = MealDraft(mealType = d.mealType, time = d.time))
            message = "常用份量已变更，请重新填写。"
        }
    }
    val menu = d.menuMode && task.stage == MealStage.DRAFT
    val eaten = task.stage == MealStage.EATEN
    val pending = task.stage == MealStage.PLANNED
    val record = remember(d) { d.record() }
    fun update(draft: MealDraft) {
        val old = task.draft
        val next = when {
            menu && (draft.budget != old.budget || draft.hotOnly != old.hotOnly || draft.mealType != old.mealType ||
                draft.name != old.name && draft.pick == old.pick) -> draft.copy(pick = null)
            !menu && task.selectedOffer != null && draft.name != old.name && draft.identity != "changed" ->
                draft.copy(identity = "", response = "")
            else -> draft
        }
        task = task.copy(draft = next)
    }
    fun act(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: MenuProblem) { message = e.message.orEmpty() }
            catch (_: MealConflict) { conflict = true; message = "相关记录已变化，请核对最新内容。" }
            catch (_: java.time.DateTimeException) { message = "请核对日期和时间，例如 2026-12-11、19:10。" }
            catch (_: Exception) { message = "操作未完成，已保留输入。请核对内容、连接或手动填写。" }
            finally { busy = false }
        }
    }
    suspend fun persist(photo: MealPhoto? = null) {
        val snapshot = task
        val saved = prefs.commitMeal(snapshot, MealAction.SAVE, photo = photo).copy(day = snapshot.day)
        autoSaved = saved
        task = if (task == snapshot) saved else task.copy(revision = saved.revision, photo = saved.photo)
    }
    fun submit(action: MealAction) = act {
        val result = prefs.commitMeal(task, action, if (action == MealAction.CONFIRM) record else null)
        onDone(result)
    }
    LaunchedEffect(task, busy) {
        if (!busy && !conflict && !eaten && task != autoSaved && message.isBlank()) {
            delay(550)
            if (!busy && runCatching { LocalDate.parse(task.day) }.isSuccess) act { persist() }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) act {
            val bytes = withContext(Dispatchers.IO) {
                requireNotNull(ctx.contentResolver.openInputStream(uri)?.use { readCoachPhoto(it) })
            }
            update(task.draft.copy(menu = emptyList(), name = if (menu) "" else task.draft.name, pick = null, price = "", priceConfirmed = false, verifiedAt = null, priceSource = null,
                base = null, estimate = null, kcal = "", protein = "", carbs = "", fat = ""))
            persist(MealPhoto(bytes, container.imageStore))
        }
    }
    val photo = task.photo
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, photo) {
        value = photo?.let { withContext(Dispatchers.IO) { container.imageStore.load(it)?.asImageBitmap() } }
    }
    fun close() {
        if (busy) return
        if (task != autoSaved && !eaten && !conflict) act { persist(); onClose() } else onClose()
    }
    Dialog(onDismissRequest = ::close) {
        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 2.dp) {
            Column(Modifier.fillMaxWidth().imePadding().padding(18.dp)) {
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(when {
                        menu -> "菜单选餐"
                        eaten -> "修改这餐"
                        pending -> "核对实吃"
                        else -> "记一餐"
                    }, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = ::close, enabled = !busy) { Text("关闭") }
                }
                image?.let { Image(it, "原图", Modifier.fillMaxWidth().heightIn(max = 300.dp)) }
                if (!eaten && !pending) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton(enabled = !busy, onClick = {
                            pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }) { Text(if (menu) "选择菜单截图" else "选择餐食照片") }
                        if (photo != null && menu) TextButton(enabled = !busy, onClick = { act {
                            persist()
                            val snapshot = task
                            val bytes = withContext(Dispatchers.IO) { container.imageStore.file(photo).readBytes() }
                            val items = container.foodAnalysis.readMenu(bytes)
                            require(items.isNotEmpty())
                            if (task != snapshot) throw MealConflict()
                            val first = items.indexOfFirst { !d.hotOnly || it.hot == true }.coerceAtLeast(0)
                            task = task.copy(draft = d.copy(menu = items).choose(first))
                            persist()
                        } }) { Text("识别菜单") }
                    }
                }
                if (photo != null && !d.menuMode) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(d.keepPhoto, { update(d.copy(keepPhoto = it)) })
                    Text("把照片保存在日记里")
                }
                if (menu) {
                    MenuOptions(d, ::update) { message = it }
                    MenuFacts(task, busy, memory, ::update, { message = it }) {
                        act {
                            val snapshot = task
                            val ranked = prefs.commitMeal(snapshot, MealAction.RANK)
                            autoSaved = ranked
                            // Keep edits made while Room was committing the recommendation.
                            task = if (task == snapshot) ranked else ranked.copy(
                                day = task.day, draft = task.draft.copy(pick = null),
                            )
                        }
                    }
                    if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.primary)
                }
                else if (d.priceConfirmed && d.price.isNotBlank()) {
                    Text("已核对 · ${d.priceSource ?: "手填"} · ¥${d.price}")
                }
                if (pending && task.planned != null) Row {
                    TextButton(onClick = { update(MealDraft(mealType = d.mealType, time = d.time, identity = "changed")) }) { Text("换一餐") }
                    TextButton(onClick = { update(requireNotNull(task.planned)) }) { Text("恢复原安排") }
                }
                d.preference?.let { preference ->
                    Text("仅在你同意后记住 · $preference")
                    Row {
                        TextButton(enabled = !busy, onClick = { act {
                            val state = container.coachMemoryRepository.current()
                            require(state.enabled)
                            val bowl = preference.startsWith("家里")
                            container.coachMemoryRepository.commit(CoachMemoryCommand(
                                task.id + "-preference", state.revision, "save",
                                key = if (bowl) "家里一碗熟米饭" else "点面时的香菜",
                                value = if (bowl) preference.substringAfter(" ") else preference, domain = "food"))
                            update(task.draft.copy(preference = null))
                            persist()
                            message = "已保存偏好"
                        } }) { Text("以后记住") }
                        TextButton(onClick = { update(d.copy(preference = null)) }) { Text("仅记这餐") }
                    }
                }
                d.reference?.let { Text("引用 · $it", style = MaterialTheme.typography.bodySmall) }
                Field(d.name, "菜名或餐食描述") { name ->
                    val rows = d.menu.mapIndexed { i, row ->
                        if (i == d.selected) row.copy(verified = false, checkedPrice = null) else row
                    }
                    update(d.copy(name = name, priceConfirmed = false, verifiedAt = null, menu = rows))
                }
                if (!menu) MealResponse(task, memory?.mealLearning, ::update)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Field(task.day, "日期", Modifier.weight(1.5f)) { task = task.copy(day = it, draft = if (menu) d.copy(pick = null) else d) }
                    Field(d.time, "时间", Modifier.weight(1f)) { update(d.copy(time = it)) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("breakfast" to "早餐","lunch" to "午餐","dinner" to "晚餐","snack" to "加餐").forEach { (id, label) ->
                        FilterChip(d.mealType == id, { update(d.copy(mealType = id)) }, { Text(label) })
                    }
                }
                if (d.name.isNotBlank() || photo != null) TextButton(enabled = !busy, onClick = { act {
                    if (d.memoryKey != null) {
                        message = "请核对常用份量后手动填写营养。"
                        return@act
                    }
                    if (!eaten) persist()
                    val snapshot = task
                    val bytes = photo?.takeIf { !d.menuMode }?.let { withContext(Dispatchers.IO) { container.imageStore.file(it).readBytes() } }
                    val estimate = if (bytes != null) container.foodAnalysis.analyzeFood(bytes, d.name)
                        else container.foodAnalysis.analyzeText(d.name)
                    if (task != snapshot) throw MealConflict()
                    val food = estimate.toFoodEntry(if (bytes == null) FoodSource.TEXT_INPUT else FoodSource.SNAP_FOOD, d.mealType)
                    update(d.withFood(food).copy(name = d.name.ifBlank { food.name }))
                    if (!eaten) persist()
                } }) { Text("估算热量和配料") }
                Portions(d, record, menu || eaten, ::update)
                if (!menu && message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.primary)
                if (conflict) TextButton(onClick = { act {
                    val latest = prefs.chatStore.database.meals().get(task.id)?.task()
                    if (latest != null && latest.revision != task.revision) {
                        task = latest
                    } else if (eaten) {
                        val fresh = prefs.withFoodRead { task.entryId?.let { prefs.diary.entry(it) } }
                        if (fresh == null) { onClose(); return@act }
                        task = task.copy(draft = MealDraft()).editEntry(fresh)
                    } else {
                        update(MealDraft(name = if (d.memoryKey == null) d.name else "", mealType = d.mealType, time = d.time))
                    }
                    conflict = false
                    message = "已刷新，请重新确认日期和份量。"
                } }) { Text("读取最新记录") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                val ready = !busy && !conflict && d.name.isNotBlank()
                if (!menu && !eaten && record != null && task.stage != MealStage.NOTE) {
                    TextButton(enabled = ready, onClick = { submit(MealAction.NOTE) }) { Text("先记描述 · 营养待补") }
                }
                if (!menu && (eaten || record != null)) Button(enabled = ready && record != null, modifier = Modifier.fillMaxWidth(),
                    onClick = { submit(MealAction.CONFIRM) }) { Text(if (eaten) "确认修改" else "确认已吃") }
                if (!eaten && task.stage != MealStage.NOTE) {
                    if (!menu && record == null) Button(enabled = ready, modifier = Modifier.fillMaxWidth(),
                        onClick = { submit(MealAction.NOTE) }) { Text("只记描述 · 营养待补") }
                    OutlinedButton(enabled = ready, modifier = Modifier.fillMaxWidth(), onClick = {
                        val candidate = d.menu.getOrNull(d.selected)
                        if (candidate != null && task.offers.isEmpty() && task.shownAt != null) task = task.copy(recommended = listOf(candidate.name, candidate.spec)
                            .filter(String::isNotBlank).joinToString(" "))
                        submit(MealAction.PLAN)
                    }) { Text(if (pending) "更新待吃" else "加入待吃") }
                    if (pending && task.offer()?.learning != null && task.offer()?.learning == memory?.mealLearning) {
                        TextButton(enabled = !busy, onClick = {
                            update(d.copy(response = "miss"))
                            submit(MealAction.CANCEL)
                        }) { Text("明确没吃，结束安排") }
                    }
                    TextButton(enabled = !busy, onClick = { submit(MealAction.CANCEL) }) {
                        Text(if (pending) "取消安排" else "放弃草稿")
                    }
                } else {
                    if (task.stage == MealStage.NOTE && record == null) TextButton(enabled = ready,
                        onClick = { submit(MealAction.NOTE) }) { Text("更新描述") }
                    if (!eaten || task.revision > 0) TextButton(enabled = !busy && !conflict, onClick = { submit(MealAction.UNDO) }) { Text("撤销本次记录") }
                }
            }
        }
    }
}

@Composable
private fun MenuOptions(d: MealDraft, update: (MealDraft) -> Unit, notify: (String) -> Unit) {
    Field(d.scene, "菜系或菜类，如贵州菜、盖饭") { update(d.copy(scene = it.trim().take(20), pick = null)) }
    Field(d.restaurant, "门店，可选 · 用于核对上次反馈") { shop ->
        update(d.copy(restaurant = shop.take(50), pick = null, priceConfirmed = false, verifiedAt = null, priceSource = null, menu = d.menu.map { item ->
            item.copy(verified = false, ingredients = emptyMap(), coriander = "unknown", checkedPrice = null,
                verifiedAt = null, hot = null, evidence = "", checkedAt = null, priceSource = null)
        }))
    }
    Field(d.budget, "预算（元，可跳过）") { update(d.copy(budget = it)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(d.hotOnly, { update(d.copy(hotOnly = it)) })
        Text("想吃热的")
    }
    if (d.selected in d.menu.indices) {
        val item = d.menu[d.selected]
        Text("菜单第 ${item.index} 项 · ${item.raw.ifBlank { "价格待确认" }}", style = MaterialTheme.typography.labelLarge)
        if (d.hotOnly && item.hot != true) Text("请核对是否为热食，或换一道。")
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            d.menu.forEachIndexed { index, choice ->
                TextButton(onClick = { update(d.choose(index)) }) { Text(if (choice.verified) "✓ ${choice.label}" else choice.label) }
            }
        }
        TextButton(onClick = {
            val next = (1 until d.menu.size).map { (it + d.selected) % d.menu.size }
                .firstOrNull { !d.hotOnly || d.menu[it].hot == true }
            if (next != null) update(d.choose(next)) else notify("暂无其他匹配项，可取消热食条件或手填。")
        }) { Text("手选下一道") }
    }
    fun priceChanged(next: MealDraft) {
        val rows = d.menu.mapIndexed { index, row ->
            if (index == d.selected) row.copy(verified = false, checkedPrice = null) else row
        }
        update(next.copy(menu = rows, pick = null))
    }
    if (d.menu.isEmpty()) Text("手填菜单时，先添加菜名，再核对标价。")
    Field(d.price, "当前规格标价（元）") { priceChanged(d.copy(price = it, priceConfirmed = false, priceSource = "手填", verifiedAt = null)) }
    val price = moneyMinor(d.price)
    val budget = moneyMinor(d.budget)
    if (price != null) Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(d.priceConfirmed, { priceChanged(d.copy(priceConfirmed = it, verifiedAt = if (it) System.currentTimeMillis() else null)) })
        Text(if (d.menu.isEmpty()) "确认我填写的价格" else "已核对规格和标价")
    }
    if (d.priceConfirmed && budget != null && price != null) {
        Text(if (price <= budget) "单份标价在预算内" else "超出预算，可以换一道")
    } else Text("跳过核价时仅按菜品选择", style = MaterialTheme.typography.bodySmall)
}
@Composable
private fun NutritionFields(d: MealDraft, update: (MealDraft) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Field(d.kcal, "kcal", Modifier.weight(1f)) { update(d.copy(kcal = it, estimate = null, base = null)) }
        Field(d.protein, "蛋白 g", Modifier.weight(1f)) { update(d.copy(protein = it, estimate = null, base = null)) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Field(d.carbs, "碳水 g", Modifier.weight(1f)) { update(d.copy(carbs = it, estimate = null, base = null)) }
        Field(d.fat, "脂肪 g", Modifier.weight(1f)) { update(d.copy(fat = it, estimate = null, base = null)) }
    }
}

@Composable
private fun Portions(d: MealDraft, record: FoodEntry?, skipQuestion: Boolean, update: (MealDraft) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var newLine by remember { mutableStateOf(MealDraft()) }
    val question = if (skipQuestion) null else d.portionQuestion()
    if (question != null && record != null) {
        val name = record.constituents[question].name
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("$name 吃了多少？", style = MaterialTheme.typography.titleMedium)
                Text("仅调整这一项。用油和酱料按估算计入。", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    listOf("一份" to 1.0, "半份" to 0.5, "没吃" to 0.0).forEach { (label, factor) ->
                        TextButton({ update(d.scale(question, factor)) }) { Text(label) }
                    }
                    TextButton({ update(d.copy(portionReviewed = true)) }) { Text("按估算") }
                }
            }
        }
    }
    if (record?.constituents.isNullOrEmpty()) NutritionFields(d, update)
    record?.constituents?.forEachIndexed { index, line ->
        Text("${line.name} · ${line.servingSizeGrams} g · ${line.calories} kcal")
        Row {
            TextButton(onClick = { update(d.scale(index, 0.5)) }) { Text("半份") }
            TextButton(onClick = { update(d.scale(index, 1.0)) }) { Text("一份") }
            TextButton(onClick = {
                val lines = record.constituents.filterIndexed { i, _ -> i != index }
                if (lines.isNotEmpty()) update(d.withFood(record.withLines(lines)).copy(portionReviewed = true))
                else update(d.copy(base = null, estimate = null, kcal = "", protein = "", carbs = "", fat = ""))
            }) { Text("移除") }
        }
    }
    if (record != null) {
        Text("这餐约 ${record.calories} kcal", style = MaterialTheme.typography.titleMedium)
        Row {
            TextButton(onClick = { update(d.scale(null, .5)) }) { Text("整餐半份") }
            TextButton(onClick = { update(d.scale(null, 1.0)) }) { Text("恢复原量") }
        }
    }
    TextButton(onClick = { adding = !adding }) { Text(if (adding) "收起配料" else "手动添加配料") }
    if (adding) {
        Field(newLine.name, "配料名称") { newLine = newLine.copy(name = it) }
        NutritionFields(newLine) { newLine = it }
        var grams by remember { mutableStateOf("") }
        Field(grams, "重量 g") { grams = it }
        val line = newLine.record()
        val mass = grams.toDoubleOrNull() ?: 0.0
        TextButton(enabled = line != null && line.name.isNotBlank() && mass in 0.1..100000.0, onClick = {
            val food = requireNotNull(line)
            val other = record?.constituents?.ifEmpty { listOf(FoodConstituent(record.name, record.calories,
                record.protein, record.carbs, record.fat, record.servingSizeGrams ?: 0.0)) }.orEmpty()
            val lines = other + FoodConstituent(food.name, food.calories, food.protein, food.carbs, food.fat, mass)
            update(d.withFood((record ?: food).withLines(lines)).copy(name = d.name.ifBlank { food.name }, portionReviewed = true))
            newLine = MealDraft()
            adding = false
        }) { Text("加入配料") }
    }
}

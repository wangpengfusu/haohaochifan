package app.chompass.ui.coach

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.chompass.models.*
import java.util.UUID

@Composable
internal fun IngredientEditor(
    state: CoachMemoryState,
    source: MemoryGraphDraft,
    save: (CoachMemoryCommand) -> Unit,
    once: ((IngredientPreference) -> Unit)? = null,
) {
    val initial = source.ingredient ?: IngredientPreference("")
    var choice by remember(source) { mutableStateOf(initial) }
    val draft = source.copy(ingredient = choice)
    val now = System.currentTimeMillis()
    val decision = CoachMemoryGraph.resolve(state, draft, now)
    val eligible = choice.valid() && CoachMemoryGraph.ingredientAssertion(state, choice, draft.evidenceId, now) != null
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("核对食材与适用范围", style = MaterialTheme.typography.titleMedium)
        if (source.text.isNotEmpty()) Text("原话 · " + source.text)
        OutlinedTextField(choice.name, { choice = choice.copy(name = it.take(20), alias = "") },
            label = { Text("食材") }, singleLine = true)
        OutlinedTextField(choice.alias, { choice = choice.copy(alias = it.take(20)) },
            label = { Text("同一种食材的别名，可删除") }, singleLine = true)
        OutlinedTextField(choice.scene, { choice = choice.copy(scene = it.take(20)) },
            label = { Text("适用菜系或菜类，留空为全部") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(choice.avoid, { choice = choice.copy(avoid = true) }, { Text("避开") })
            FilterChip(!choice.avoid, { choice = choice.copy(avoid = false) }, { Text("喜欢") })
        }
        if (eligible) Text(decision?.message.orEmpty())
        else Text("请填写单一食材，别名需指向同一种食材。")
        val temporary = IngredientPreference.temporary(source.text)
        if (once != null) {
            OutlinedButton({ once(choice.forMeal(source)) }, enabled = eligible) { Text("仅这餐 · 去选餐") }
        }
        if (temporary) return@Column
        val fact = decision?.assertion
        Button(onClick = {
            if (decision != null && fact != null) {
                save(CoachMemoryCommand(UUID.randomUUID().toString(), state.revision, "confirm_graph",
                    draft = draft, graphOutcome = decision.outcome, graphTargets = fact.targets, graphUntil = decision.until))
            }
        }, enabled = eligible && decision?.saveable == true) { Text("确认长期保存") }
    }
}

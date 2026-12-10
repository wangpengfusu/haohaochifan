package app.chompass.models

import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CoachMemoryGraphTest {
    private val fixture = Json.parseToJsonElement(File("../../testdata/parity/coach_memory/graph-evaluation.json").readText()).jsonObject
    private val at = fixture.getValue("at").jsonPrimitive.long
    private val zone = fixture.getValue("zone").jsonPrimitive.content

    private fun draft(text: String, id: String = "user") = MemoryGraphDraft(text, "message-$id", at, zone)

    private fun confirm(state: CoachMemoryState, draft: MemoryGraphDraft, id: String): CoachMemoryCommand {
        val decision = requireNotNull(CoachMemoryGraph.resolve(state, draft, at))
        assertTrue(id, decision.saveable)
        return CoachMemoryCommand(id, state.revision, "confirm_graph", draft = draft, graphOutcome = decision.outcome,
            graphTargets = requireNotNull(decision.assertion).targets, graphUntil = decision.until)
    }

    private fun add(state: CoachMemoryState, text: String, id: String) = state.apply(confirm(state, draft(text, id), id), at)

    @Test fun sharedNormalAndChallengeCases() {
        fixture.getValue("cases").jsonArray.forEach { item ->
            val scenario = item.jsonObject
            val id = scenario.getValue("id").jsonPrimitive.content
            var state = CoachMemoryState(enabled = scenario["enabled"]?.jsonPrimitive?.boolean ?: true)
            scenario["legacy"]?.jsonObject?.let { legacy ->
                state = state.apply(CoachMemoryCommand("legacy", 0, "save", domain = "food",
                    key = legacy.getValue("key").jsonPrimitive.content, value = legacy.getValue("value").jsonPrimitive.content), at)
            }
            scenario["seed"]?.jsonArray?.forEachIndexed { index, seed ->
                state = add(state, seed.jsonPrimitive.content, "fact-$index")
            }
            val decision = CoachMemoryGraph.resolve(state, draft(scenario.getValue("text").jsonPrimitive.content),
                at + (scenario["delay"]?.jsonPrimitive?.long ?: 0))
            assertEquals(id, scenario.getValue("outcome").jsonPrimitive.contentOrNull, decision?.outcome)
            scenario["targets"]?.jsonArray?.let { targets ->
                assertEquals(id, targets.map { it.jsonPrimitive.content }, decision?.assertion?.targets)
            }
        }
    }

    @Test fun confirmedPhaseExpiresAndForgetScrubsEvidence() {
        val baseline = add(CoachMemoryState(), "我不吃辣", "base")
        val command = confirm(baseline, draft("今晚想吃微辣"), "phase")
        val phase = baseline.apply(command, at)
        assertEquals(2, phase.version)
        assertSame(phase, phase.apply(command, at))
        val tonight = phase.selectForContext("今晚吃什么", at)
        val tomorrow = phase.selectForContext("明天吃什么", at)
        assertEquals(listOf("phase"), tonight.map { it.id })
        assertEquals(listOf("base"), tomorrow.map { it.id })
        assertNotEquals(memoryHistoryKey(phase.contextKey(at), tonight), memoryHistoryKey(phase.contextKey(at), tomorrow))
        val until = requireNotNull(command.graphUntil)
        assertEquals(listOf("base"), phase.selectForContext("今晚吃什么", until).map { it.id })
        assertFalse(phase.prompt("今晚吃什么", at).contains("message-user"))
        assertThrows(IllegalArgumentException::class.java) { baseline.apply(command.copy(graphUntil = at + 1), at) }
        assertThrows(IllegalArgumentException::class.java) { baseline.apply(command, until) }
        val paused = phase.apply(CoachMemoryCommand("pause", 2, "pause", id = "phase", paused = true), at)
        assertEquals(listOf("base"), paused.selectForContext("今晚吃什么", at).map { it.id })
        assertThrows(IllegalArgumentException::class.java) { paused.apply(command.copy(operationId = "other"), at) }
        val forgotten = paused.apply(CoachMemoryCommand("forget", 3, "forget", id = "base"), at)
        assertTrue(forgotten.records.all { it.assertion == null && it.key.isEmpty() && it.value.isEmpty() && it.source.isEmpty() })
        assertEquals("", forgotten.prompt("今晚吃什么", at))
    }

    @Test fun correctedValueDoesNotReviveAndManualConflictsAreBlocked() {
        val state = add(add(CoachMemoryState(), "我不吃香菜", "old"), "以后喜欢芫荽", "new")
        assertEquals("superseded", state.records.first().status)
        assertEquals(listOf("new"), state.selectForContext("午饭吃什么", at).map { it.id })
        val manual = CoachMemoryCommand("manual", state.revision, "save", domain = "food", key = "口味", value = "喜欢香菜")
        assertThrows(IllegalArgumentException::class.java) { state.apply(manual, at) }
        assertThrows(IllegalArgumentException::class.java) { state.apply(manual.copy(key = "限制", value = "对花生过敏"), at) }
    }
}

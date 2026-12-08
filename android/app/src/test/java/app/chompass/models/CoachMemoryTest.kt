package app.chompass.models

import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CoachMemoryTest {
    private val fixture get() = Json.parseToJsonElement(File("../../testdata/parity/coach_memory/lifecycle.json").readText()).jsonObject
    private fun commands() = fixture.getValue("commands").jsonArray.map { item ->
        val o=item.jsonObject
        CoachMemoryCommand(o.getValue("operationId").jsonPrimitive.content,o.getValue("expectedRevision").jsonPrimitive.int,o.getValue("action").jsonPrimitive.content,id=o["id"]?.jsonPrimitive?.content,key=o["key"]?.jsonPrimitive?.content?:"",value=o["value"]?.jsonPrimitive?.content?:"",kind=o["kind"]?.jsonPrimitive?.content?:"preference",until=o["until"]?.jsonPrimitive?.long)
    }
    private fun state() = commands().fold(CoachMemoryState()) { s,c -> s.apply(c,1000) }
    @Test fun sharedLifecycle() {
        val state=state()
        fixture.getValue("checks").jsonArray.forEach { item ->
            val o=item.jsonObject
            assertEquals(o.getValue("activeIds").jsonArray.map{it.jsonPrimitive.content}, state.active(o.getValue("at").jsonPrimitive.long).map{it.id})
        }
        assertNotEquals(state.contextKey(1500),state.contextKey(2000))
        assertFalse(state.prompt(2000).contains("Cook at home"))
    }
    @Test fun idempotencyAndStaleWrite() {
        val state=state()
        assertEquals(state,state.apply(commands().last(),1000))
        assertThrows(IllegalArgumentException::class.java) { state.apply(commands().first().copy(operationId="stale"),1000) }
    }
    @Test fun forgetEntireLineage() {
        val state=state()
        val next=state.apply(CoachMemoryCommand("forget",3,"forget",id="phase-1"),1500)
        assertTrue(next.active(1500).isEmpty());assertTrue(next.active(3000).isEmpty())
        assertTrue(next.records.all { it.key.isEmpty() && it.value.isEmpty() && it.source.isEmpty() })
        assertNotEquals(state.contextKey(1500),next.contextKey(1500))
    }
    @Test fun pauseAndDisable() {
        val state=state().apply(CoachMemoryCommand("pause",3,"pause",id="phase-1",paused=true),1500)
        assertEquals(listOf("long-2"),state.active(1500).map{it.id})
        assertEquals("",state.apply(CoachMemoryCommand("off",4,"enabled",enabled=false),1500).prompt(1500))
    }
    @Test fun domainsKeepSameTopicIndependent() {
        val food=CoachMemoryCommand("food",0,"save",key="routine",value="Eat breakfast",domain="food")
        val state=CoachMemoryState().apply(food,1000).apply(
            CoachMemoryCommand("fitness",1,"save",key="routine",value="Train in the morning",domain="fitness"),1000,
        )
        assertEquals(listOf("food","fitness"),state.active(1000).map { it.id })
        val forgotten=state.apply(CoachMemoryCommand("forget-food",2,"forget",id="food"),1000)
        assertEquals(listOf("fitness"),forgotten.active(1000).map { it.id })
    }
    @Test fun invalidPhaseAndSecret() {
        assertThrows(IllegalArgumentException::class.java) { CoachMemoryState().apply(commands().first().copy(kind="phase",until=1000),1000) }
        assertThrows(IllegalArgumentException::class.java) { CoachMemoryState().apply(commands().first().copy(value="sk-1234567890123456"),1000) }
    }
}

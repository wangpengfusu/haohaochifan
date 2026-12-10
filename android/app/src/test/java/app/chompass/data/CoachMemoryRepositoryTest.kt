package app.chompass.data

import android.app.Application
import app.chompass.models.CoachMemoryCommand
import app.chompass.models.CoachMemoryGraph
import app.chompass.models.MemoryGraphDraft
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33], application=Application::class)
class CoachMemoryRepositoryTest {
    @Test fun graphUpgradePreservesManualRecordsAndEvidenceAcrossRecreation() = runBlocking {
        val prefs = PreferencesStore(RuntimeEnvironment.getApplication())
        val repo = CoachMemoryRepository(prefs)
        val initial = repo.current()
        repo.commit(CoachMemoryCommand("legacy", initial.revision, "save", key = "午休", value = "先散步"))
        val legacy = repo.current()
        assertEquals(1, legacy.version)
        val now = System.currentTimeMillis()
        val draft = MemoryGraphDraft("我不吃香菜", "mock-chat-id", now, ZoneId.systemDefault().id)
        val decision = requireNotNull(CoachMemoryGraph.resolve(legacy, draft, now))
        assertTrue(decision.saveable)
        val command = CoachMemoryCommand("graph", legacy.revision, "confirm_graph", draft = draft,
            graphOutcome = decision.outcome, graphTargets = requireNotNull(decision.assertion).targets)
        repo.commit(command)
        val saved = CoachMemoryRepository(prefs).current()
        assertEquals(2, saved.version)
        assertEquals(legacy.records, saved.records.dropLast(1))
        assertEquals("mock-chat-id", saved.records.last().assertion?.evidenceId)
        assertEquals(saved, CoachMemoryRepository(prefs).current())
    }

    @Test fun transactionRejectsConcurrentStaleWriteAndSurvivesRecreation() = runBlocking {
        val prefs=PreferencesStore(RuntimeEnvironment.getApplication())
        val repo=CoachMemoryRepository(prefs)
        val revision=repo.current().revision
        val commands=(1..2).map { CoachMemoryCommand(UUID.randomUUID().toString(),revision,"save",key="test-$it",value="Confirmed") }
        val results=commands.map { c -> async {runCatching{repo.commit(c)}} }.awaitAll()
        assertEquals(1,results.count{it.isSuccess})
        val recreated=CoachMemoryRepository(prefs)
        assertEquals(revision+1,recreated.current().revision)
        val committed=commands[results.indexOfFirst{it.isSuccess}]
        recreated.commit(committed)
        assertEquals(revision+1,recreated.current().revision)
    }
}

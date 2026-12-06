package app.chompass.data

import android.app.Application
import app.chompass.models.CoachMemoryCommand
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33], application=Application::class)
class CoachMemoryRepositoryTest {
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

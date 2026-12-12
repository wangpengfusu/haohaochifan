package app.chompass.data

import android.app.Application
import app.chompass.models.CoachMemoryCommand
import app.chompass.models.CoachMemoryState
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class MemoryArchiveTest {
    @Test fun roundTripPreservesHistoryAndRejectsStaleConfirmation() = runBlocking {
        val prefs = PreferencesStore(RuntimeEnvironment.getApplication())
        prefs.clearAll()
        val repo = CoachMemoryRepository(prefs)
        repo.commit(CoachMemoryCommand("first", 0, "save", key = "午饭", value = "米饭", domain = "food"))
        repo.commit(CoachMemoryCommand("pause", 1, "pause", id = "first", paused = true))
        val archive = repo.exportSnapshot()
        val bytes = ByteArrayOutputStream().also { archive.writeTo(it) }.toByteArray()
        assertFalse(bytes.decodeToString().contains("domainTerms"))
        assertEquals(archive, MemoryArchive.readFrom(bytes.inputStream()))
        val preview = repo.previewRestore(archive)
        repo.commit(CoachMemoryCommand("forget", 2, "forget", id = "first"))
        val forgotten = repo.exportSnapshot()
        assertTrue(forgotten.memory.records.single().value.isEmpty())
        assertTrue(runCatching { repo.confirmRestore(preview) }.exceptionOrNull() is MemoryChanged)
        assertEquals(forgotten.memory, repo.current())
        repo.confirmRestore(repo.previewRestore(archive))
        val restored = CoachMemoryRepository(prefs).current()
        assertEquals(archive.memory.copy(revision = 4), restored)
        assertTrue(restored.active(System.currentTimeMillis()).isEmpty())
        repo.commit(CoachMemoryCommand("first", 0, "save"))
        assertEquals(restored, repo.current())
        val changed = bytes.decodeToString().replace("米饭", "面条")
        assertTrue(runCatching { MemoryArchive.readFrom(changed.byteInputStream()) }.isFailure)
        assertTrue(runCatching { repo.previewRestore(archive.copy(schemaVersion = 99)) }.isFailure)
        assertEquals(restored, repo.current())
    }

    @Test fun unknownVersionsAndDuplicateIdentitiesAreRejected() {
        val state = CoachMemoryState().apply(CoachMemoryCommand("one", 0, "save", key = "晚餐", value = "面条"), 1)
        assertTrue(runCatching { MemoryArchive.create(state.copy(version = 3)) }.isFailure)
        assertTrue(runCatching { MemoryArchive.create(state.copy(records = state.records + state.records)) }.isFailure)
    }
}

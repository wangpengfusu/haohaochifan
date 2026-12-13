package app.chompass.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.chompass.models.CoachMemoryCommand
import app.chompass.models.CoachMemoryState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class CoachMemoryRepository(private val prefs: PreferencesStore) {
    private val memoryJson = Json(prefs.json) { encodeDefaults = true }
    private val key = stringPreferencesKey("coach_memory_v1")
    // Fail closed on corrupt data: never silently overwrite an unreadable memory store.
    private fun decode(raw: String?): CoachMemoryState {
        val state = raw?.let { memoryJson.decodeFromString<CoachMemoryState>(it) } ?: CoachMemoryState()
        require(state.version in 1..2) { "不支持的记忆版本，原数据未修改。" }
        return state
    }
    internal val changes = prefs.dataStore.data.map { it[key] }
    val state = changes.map { decode(it) }
    suspend fun current() = state.first()
    internal suspend fun exportSnapshot() = MemoryArchive.create(current())

    internal suspend fun previewRestore(archive: MemoryArchive): MemoryRestore {
        archive.validate()
        return MemoryRestore(archive, current())
    }

    internal suspend fun confirmRestore(preview: MemoryRestore) = prefs.withCollectionLock {
        preview.archive.validate()
        prefs.dataStore.edit { values ->
            val current = decode(values[key])
            if (current != preview.expected) throw MemoryChanged()
            val restored = preview.archive.memory
            val revision = maxOf(current.revision, restored.revision)
            check(revision < Int.MAX_VALUE - 1)
            values[key] = memoryJson.encodeToString(restored.copy(revision = revision + 1,
                mealLearning = null, mealTrial = null, mealDecision = null))
        }
        Unit
    }

    suspend fun commit(command: CoachMemoryCommand) = prefs.withCollectionLock {
        prefs.dataStore.edit { values ->
            val next = decode(values[key]).apply(command, System.currentTimeMillis())
            values[key] = memoryJson.encodeToString(next)
        }
        Unit
    }
}

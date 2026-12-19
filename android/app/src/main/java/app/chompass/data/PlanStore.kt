package app.chompass.data

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.room.withTransaction
import app.chompass.models.ChatMessage
import app.chompass.models.FitnessPlan
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString

internal data class PlanRestore(val archive: PlanArchive, val expectedToken: String?)

/** Plan mutations share the conversation writer. The wipe obtains the food lock first. */
internal class PlanStore(private val prefs: PreferencesStore, private val store: ChatStore) {
    private val db = store.database
    internal val dao = db.plans()

    private suspend fun snapshot(state: PlanState) =
        PlanSnapshot(state, dao.versions(), dao.receipts(), dao.completions(), dao.feedback())

    private suspend fun replace(data: PlanSnapshot) {
        dao.clear()
        dao.save(data.state)
        dao.insertVersions(data.versions)
        dao.insertReceipts(data.receipts)
        dao.insertCompletions(data.completions)
        dao.putFeedback(data.feedback)
        check(snapshot(checkNotNull(dao.state())) == data) { "Plan import mismatch" }
    }

    private fun makeBackup(data: PlanSnapshot) {
        val archive = PlanArchive.create(data)
        FileOutputStream(store.planTemporary).use { output ->
            archive.writeTo(output)
            output.fd.sync()
        }
        Files.move(store.planTemporary.toPath(), store.planSnapshot.toPath(), StandardCopyOption.ATOMIC_MOVE)
        check(store.planSnapshot.inputStream().use { PlanArchive.readFrom(it, prefs.json) } == archive)
    }

    /** The durable Room commit precedes retiring the preferences. A restart verifies both copies. */
    private suspend fun activate(settings: Preferences): PlanState {
        val existing = dao.state()
        val hasSource = settings.hasPlanSource()
        if (settings[Keys.PLANS_IN_ROOM] == true) {
            if (existing == null) throw IOException("Missing active plan database")
            check(!hasSource) { "Unexpected legacy plan after migration" }
            return existing
        }
        val state = when {
            existing == null -> {
                val source = PlanSnapshot.legacy(settings, prefs.json)
                if (hasSource) makeBackup(source)
                store.afterStage?.invoke("plan-snapshot")
                db.withTransaction {
                    replace(source)
                    store.afterStage?.invoke("plan-verified")
                }
                store.afterStage?.invoke("plan-activated")
                source.state
            }
            hasSource -> {
                val backup = store.planSnapshot.inputStream().use { PlanArchive.readFrom(it, prefs.json) }.snapshot
                val source = PlanSnapshot.legacy(settings, prefs.json)
                check(source.copy(
                    state = source.state.copy(token = existing.token, lineage = existing.lineage),
                    versions = backup.versions,
                ) == backup && snapshot(existing) == backup) { "Plan migration source changed" }
                existing
            }
            else -> existing
        }
        prefs.dataStore.edit { it.retirePlanSource(settings) }
        return state
    }

    suspend fun <T> read(block: suspend (PlanState) -> T): T = withContext(Dispatchers.IO) {
        store.coordinate(prefs) { settings -> block(activate(settings)) }
    }

    private fun <T> observe(query: () -> Flow<T>, fallback: (Preferences) -> T): Flow<T> = flow {
        read { Unit }
        emitAll(query())
    }.catch { failure ->
        // Keep the app usable when migration cannot complete. Every mutation still requires activation.
        if (failure !is IOException && failure !is IllegalArgumentException &&
            failure !is IllegalStateException && failure !is android.database.SQLException) throw failure
        emit(fallback(prefs.dataStore.data.first()))
    }.distinctUntilChanged()

    val states: Flow<PlanState> = observe(
        { dao.observe().map { it ?: PlanState() } },
        { it.legacyPlan() },
    )
    val completed: Flow<Set<String>> = observe(
        { dao.doneDates().map { it.toSet() } },
        { it[Keys.FITNESS_COMPLETED_DATES].orEmpty() },
    )
    val history: Flow<PlanHistory> = observe({
        dao.observe().map {
            db.withTransaction {
                val versions = prescriptions()
                val active = dao.completions().filter { it.revokedAt == null }
                PlanHistory(versions, active.associateBy { it.localDate }, dao.state()?.token.orEmpty(),
                    dao.feedback().sortedBy { it.updatedAt }.associateBy { it.localDate })
            }
        }
    }, { PlanHistory() })

    suspend fun write(source: String, change: suspend (PlanState) -> PlanState) {
        read { state -> db.withTransaction { commit(state, source, change(state)) } }
    }

    private suspend fun commit(old: PlanState, source: String, next: PlanState) {
        if (next == old) return
        if (old.plan != next.plan) {
            dao.insertVersions(listOf(PlanVersion.current(next, source)))
        }
        dao.save(if (next.token == old.token) next.copy(token = UUID.randomUUID().toString()) else next)
        store.afterStage?.invoke("plan-updated")
    }

    // Called only from ChatRepository while it holds this database's writer.
    suspend fun withChat(state: ChatState, message: ChatMessage?, change: suspend (PlanState) -> PlanState) {
        val current = activate(prefs.dataStore.data.first())
        db.withTransaction {
            val updated = change(current)
            commit(current, "coach", updated)
            if (message == null) {
                store.replace(ChatArchive.create(emptyList()))
            } else if (updated != current) {
                store.append(state, message)
            }
            store.afterStage?.invoke("plan-chat")
        }
    }

    internal suspend fun prescriptions() = dao.versions().map { row ->
        DatedPlan(row, row.content?.let { prefs.json.decodeFromString<FitnessPlan>(it) })
    }

    suspend fun setCompleted(day: String, completed: Boolean, expectedToken: String?) {
        val date = LocalDate.parse(day)
        write("checkin") { state ->
            if (dao.isCompleted(day) == completed) return@write state
            if (expectedToken != null && expectedToken != state.token) throw PlanConflict()
            if (completed) {
                val result = dao.feedback().sortedBy { it.updatedAt }.lastOrNull { it.localDate == day }
                    ?.takeIf { it.outcome.isNotEmpty() }
                if (result != null) dao.putFeedback(listOf(result.copy(outcome = "")))
                addCheckIn(day, trainingDay(prescriptions(), date, result))
            } else {
                dao.revoke(day, System.currentTimeMillis())
            }
            state.copy(token = UUID.randomUUID().toString())
        }
    }

    // Called inside the plan transaction so a review can update feedback and the check-in together.
    internal suspend fun addCheckIn(day: String, schedule: TrainingDay) {
        val now = System.currentTimeMillis()
        val version = schedule.prescription?.takeIf { it.plan != null }?.version
        val row = PlanCompletion(UUID.randomUUID().toString(), day, version?.revision,
            now, ZoneId.systemDefault().id, "manual", sessionId = schedule.current?.id)
        dao.insertCompletions(listOf(row))
    }

    suspend fun export(): PlanArchive = read { state -> PlanArchive.create(snapshot(state)) }

    // Settings export used to include the public plan and profile fields in its scalar buckets.
    suspend fun settingsSnapshot(): Preferences = read { state ->
        prefs.rawSnapshot().toMutablePreferences().apply {
            remove(Keys.PLANS_IN_ROOM)
            state.plan?.let { this[Keys.FITNESS_PLAN] = it }
            state.profile?.let { this[Keys.USER_PROFILE] = it }
            state.guide?.let { this[Keys.COACH_GUIDE] = it }
            state.draft?.let { this[Keys.COACH_PLAN_DRAFT] = it }
            state.proposal?.let { this[Keys.PLAN_PROPOSAL] = it }
            this[Keys.ONBOARDING_COMPLETED] = state.onboarded
            this[Keys.PLAN_REVISION] = state.planRevision
            this[Keys.PROFILE_REVISION] = state.profileRevision
            this[Keys.PLAN_RECEIPTS] = prefs.json.encodeToString(dao.receipts())
        }
    }

    suspend fun preview(archive: PlanArchive): PlanRestore = withContext(Dispatchers.IO) {
        val settings = prefs.dataStore.data.first()
        if (settings[Keys.PLANS_IN_ROOM] == true && dao.state() == null) PlanRestore(archive, null)
        else read { PlanRestore(archive, it.token) }
    }

    suspend fun restore(preview: PlanRestore) = withContext(Dispatchers.IO) {
        store.coordinate(prefs) { settings ->
            if (settings[Keys.PLANS_IN_ROOM] != true || settings.hasPlanSource() ||
                dao.state()?.token != preview.expectedToken) throw PlanConflict()
            val data = preview.archive.snapshot
            data.validate(prefs.json)
            val restored = data.state.copy(token = UUID.randomUUID().toString(), lineage = UUID.randomUUID().toString())
            db.withTransaction {
                replace(data.copy(state = restored))
                store.afterStage?.invoke("plan-restored")
            }
        }
    }
}

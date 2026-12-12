package app.chompass.data

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import app.chompass.BuildConfig
import app.chompass.models.CoachGuide
import app.chompass.models.FitnessPlan
import app.chompass.models.UserProfile
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

private val planKeys = listOf(
    Keys.FITNESS_PLAN, Keys.USER_PROFILE, Keys.COACH_GUIDE, Keys.COACH_PLAN_DRAFT, Keys.PLAN_PROPOSAL,
    Keys.ONBOARDING_COMPLETED, Keys.PLAN_REVISION, Keys.PROFILE_REVISION, Keys.PLAN_RECEIPTS,
    Keys.FITNESS_COMPLETED_DATES,
)

internal fun Preferences.hasPlanSource() = planKeys.any { it in this }

internal fun MutablePreferences.retirePlanSource(expected: Preferences) {
    for (key in planKeys) {
        check(this[key] == expected[key]) { "Legacy plan changed" }
        remove(key)
    }
    this[Keys.PLANS_IN_ROOM] = true
}

internal fun Preferences.legacyPlan() = PlanState(
    plan = this[Keys.FITNESS_PLAN],
    profile = this[Keys.USER_PROFILE],
    guide = this[Keys.COACH_GUIDE],
    draft = this[Keys.COACH_PLAN_DRAFT],
    proposal = this[Keys.PLAN_PROPOSAL],
    onboarded = this[Keys.ONBOARDING_COMPLETED] ?: false,
    planRevision = this[Keys.PLAN_REVISION] ?: 0L,
    profileRevision = this[Keys.PROFILE_REVISION] ?: 0L,
)

@Serializable
internal data class PlanSnapshot(
    val state: PlanState,
    val versions: List<PlanVersion>,
    val receipts: List<PlanReceipt>,
    val completions: List<PlanCompletion>,
    val feedback: List<TrainingFeedback> = emptyList(),
) {
    fun validate(json: Json) {
        require(state.id == 1 && state.planRevision >= 0 && state.profileRevision >= 0)
        require(state.lineage.isNotBlank() && state.token.isNotBlank())
        state.profile?.let { json.decodeFromString<UserProfile>(it) }
        state.guide?.let { json.decodeFromString<CoachGuide>(it) }
        state.draft?.let { json.decodeFromString<FitnessPlan>(it) }
        state.proposal?.let { json.decodeFromString<Proposal>(it) }
        require(versions.lastOrNull { it.validTo == null }?.content == state.plan)
        if (versions.isNotEmpty()) require(versions.last().revision == state.planRevision)
        val revisions = mutableSetOf<Long>()
        var previous = -1L
        for (version in versions) {
            require(version.revision > previous)
            revisions.add(version.revision)
            previous = version.revision
            LocalDate.parse(version.validFrom)
            version.validTo?.let {
                require(LocalDate.parse(it) > LocalDate.parse(version.validFrom))
                require(version.content != null && version.basedOn in revisions && version.basedOn != version.revision)
            }
            ZoneId.of(version.zone)
            version.content?.let { json.decodeFromString<FitnessPlan>(it) }
        }
        require(receipts.distinctBy { it.operationId }.size == receipts.size)
        require(receipts.all { it.operationId.isNotBlank() && it.planRevision in 0..state.planRevision })
        require(completions.distinctBy { it.id }.size == completions.size)
        val prescriptions = versions.map { row ->
            DatedPlan(row, row.content?.let { json.decodeFromString<FitnessPlan>(it) })
        }
        require(feedback.distinctBy { it.id }.size == feedback.size)
        for (entry in feedback) {
            val session = trainingDay(prescriptions, LocalDate.parse(entry.localDate), entry).current
            require(session?.id == entry.id && session.planRevision == entry.planRevision)
            entry.validate()
        }
        val activeDays = mutableSetOf<String>()
        for (entry in completions) {
            LocalDate.parse(entry.localDate)
            entry.zone?.let { ZoneId.of(it) }
            require(entry.planRevision == null || entry.planRevision in revisions)
            if (entry.sessionId != null) {
                val task = trainingDay(prescriptions, LocalDate.parse(entry.localDate), entry).current
                require(task?.id == entry.sessionId && task.planRevision == entry.planRevision)
            }
            if (entry.revokedAt == null) require(activeDays.add(entry.localDate))
        }
    }

    companion object {
        fun legacy(settings: Preferences, json: Json): PlanSnapshot {
            val state = settings.legacyPlan()
            val versions = if (state.plan == null) emptyList() else listOf(PlanVersion.current(state, "migration"))
            val receipts = settings[Keys.PLAN_RECEIPTS]?.let { json.decodeFromString<List<PlanReceipt>>(it) }
            val done = settings[Keys.FITNESS_COMPLETED_DATES].orEmpty().sorted().map { date ->
                PlanCompletion("legacy:$date", date, null, null, null, "legacy_date_checkin")
            }
            return PlanSnapshot(state, versions, receipts.orEmpty().sortedBy { it.operationId }, done)
                .also { it.validate(json) }
        }
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class PlanArchive(
    val formatVersion: Int,
    val schemaVersion: Int,
    val sourceSha: String,
    val generatedAt: String,
    val snapshot: PlanSnapshot,
) {
    @Serializable
    private data class Envelope(val digest: String, val archive: PlanArchive)

    fun writeTo(output: OutputStream) = Json.encodeToStream(Envelope(archiveDigest(this), this), output)

    companion object {
        fun create(snapshot: PlanSnapshot) = PlanArchive(1, 3, BuildConfig.SOURCE_SHA, Instant.now().toString(), snapshot)

        fun readFrom(input: InputStream, json: Json): PlanArchive {
            val envelope = Json.decodeFromStream<Envelope>(input)
            val archive = envelope.archive
            require(archive.formatVersion == 1 && archive.schemaVersion in 1..3)
            require(archiveDigest(archive) == envelope.digest) { "Invalid plan archive" }
            archive.snapshot.validate(json)
            return archive
        }
    }
}

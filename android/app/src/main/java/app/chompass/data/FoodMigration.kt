package app.chompass.data

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.room.withTransaction
import app.chompass.models.FoodEntry
import app.chompass.models.PendingFoodAnalysisDraft
import app.chompass.models.PendingFoodInputDraft
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

// The original month files remain immutable after cutover. Save only the associated
// preferences and file fingerprints, including any interrupted legacy command.
@Serializable
internal data class FoodMigration(
    val months: Map<String, String>,
    val revisions: Map<String, SyncRevision>,
    val epoch: Long,
    val analysis: String?,
    val input: String?,
    val queue: String?,
    val pending: String?,
) {
    fun effects() = queue.orEmpty().split(',').filter { it.isNotBlank() }.distinct().sorted().map { id ->
        NutritionEffect(id, "migration:$id", "update", revisions[id]?.updatedAt.orEmpty())
    }
}

private fun FoodPersistence.legacyFiles(): List<File> {
    val directory = File(root, "food")
    if (!directory.exists()) return emptyList()
    val files = directory.listFiles() ?: throw IOException("Cannot list diary files")
    return files.filter { it.isFile && it.extension == "json" }
        .onEach { YearMonth.parse(it.nameWithoutExtension) }.sortedBy { it.name }
}

private fun PreferencesStore.legacyFood(settings: Preferences): FoodMigration {
    val months = foodPersistence.legacyFiles().associate { it.name to it.readBytes().chatDigest() }
    return FoodMigration(
        months, syncRevisionsFrom(settings).mapKeys { (id, row) -> revisionKey(row.kind, id) },
        settings[Keys.SYNC_EPOCH] ?: 0L,
        settings[Keys.PENDING_FOOD_ANALYSIS_DRAFT], settings[Keys.PENDING_FOOD_INPUT_DRAFT],
        settings[Keys.PENDING_NUTRITION_HEALTH_WRITES], settings[Keys.PENDING_FOOD_WRITE],
    ).also { source ->
        source.analysis?.let { json.decodeFromString<PendingFoodAnalysisDraft>(it) }
        source.input?.let { json.decodeFromString<PendingFoodInputDraft>(it) }
    }
}

private fun FoodPersistence.backup(source: FoodMigration) {
    root.mkdirs()
    FileOutputStream(staging).use {
        it.write(kotlinx.serialization.json.Json.encodeToString(source).toByteArray())
        it.fd.sync()
    }
    Files.move(staging.toPath(), snapshot.toPath(), StandardCopyOption.ATOMIC_MOVE)
    check(kotlinx.serialization.json.Json.decodeFromString<FoodMigration>(snapshot.readText()) == source)
}

internal suspend fun PreferencesStore.publishDiaryEpoch(epoch: Long) {
    dataStore.edit {
        it[Keys.SYNC_EPOCH] = epoch
        it[Keys.SYNC_STATUS] = "local_changes"
    }
}

internal suspend fun PreferencesStore.activateDiary(settings: Preferences, pending: FoodWriteCommand?) {
    val dao = diary.dao
    val active = dao.state()
    val zone = ZoneId.systemDefault()
    if (settings[Keys.FOOD_IN_ROOM] == true) {
        if (active == null) throw IOException("Missing active diary database")
        if (pending == null && active.epoch != (settings[Keys.SYNC_EPOCH] ?: 0L)) {
            publishDiaryEpoch(active.epoch)
        }
    } else {
        val source = legacyFood(settings)
        val digest = archiveDigest(source)
        if (active == null) {
            foodPersistence.backup(source)
            foodPersistence.afterStage?.invoke("diary-backup")
            val state = FoodState(epoch = source.epoch, zone = zone.id,
                calculationVersion = Keys.FOOD_AGGREGATES_SCHEMA_LATEST, analysis = source.analysis,
                input = source.input, sourceDigest = digest, token = UUID.randomUUID().toString())
            chatStore.database.withTransaction {
                // A stopped cross-month command can leave two physical copies.
                // Its authoritative replacements are replayed under this same writer before reads.
                val changing = pending?.upserts?.values.orEmpty().flatten().mapTo(hashSetOf()) { it.id }
                for ((file, hash) in source.months) {
                    val bytes = File(foodPersistence.root, "food/$file").readBytes()
                    check(bytes.chatDigest() == hash)
                    val entries = json.decodeFromString<List<FoodEntry>>(bytes.decodeToString())
                    val rows = entries.filterNot { pending?.replaceAll == true || it.id in changing }
                        .map { diary.row(it, zone) }
                    dao.insert(rows)
                    diary.verifyRows(rows)
                    foodPersistence.afterStage?.invoke("diary-month")
                }
                dao.saveRevisions(source.revisions.toRows())
                dao.enqueue(source.effects())
                check(diary.revisions() == source.revisions && dao.effects() == source.effects())
                diary.rebuildTotals(state)
                dao.save(state)
                check(dao.state() == state)
                foodPersistence.afterStage?.invoke("diary-verified")
            }
            foodPersistence.afterStage?.invoke("diary-activated")
        } else if (source.months.isNotEmpty() || source.revisions.isNotEmpty() ||
            source.analysis != null || source.input != null || source.queue != null) {
            check(active.sourceDigest == digest && foodPersistence.snapshot.isFile &&
                json.decodeFromString<FoodMigration>(foodPersistence.snapshot.readText()) == source) {
                "Diary source changed during migration"
            }
        }
        dataStore.edit { prefs ->
            for (key in listOf(Keys.SYNC_REVISIONS, Keys.PENDING_FOOD_ANALYSIS_DRAFT,
                Keys.PENDING_FOOD_INPUT_DRAFT, Keys.PENDING_NUTRITION_HEALTH_WRITES)) {
                check(prefs[key] == settings[key])
                prefs.remove(key)
            }
            prefs[Keys.FOOD_IN_ROOM] = true
        }
    }
    if (active != null && (active.zone != zone.id ||
            active.calculationVersion != Keys.FOOD_AGGREGATES_SCHEMA_LATEST)) {
        diary.reindex(active, zone)
    }
}

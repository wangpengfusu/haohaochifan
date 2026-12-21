package app.chompass.data

import androidx.room.withTransaction
import app.chompass.BuildConfig
import app.chompass.models.FoodEntry
import app.chompass.models.PendingFoodAnalysisDraft
import app.chompass.models.PendingFoodInputDraft
import app.chompass.services.FoodImageStore
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

internal class DiaryChanged : IllegalStateException()
internal data class DiaryRestore(val archive: FoodArchive, val token: String, val effects: List<NutritionEffect>)

@Serializable
internal data class FoodArchive(
    val formatVersion: Int,
    val schemaVersion: Int,
    val sourceSha: String,
    val generatedAt: String,
    val entries: List<FoodEntry>,
    val analysis: PendingFoodAnalysisDraft?,
    val input: PendingFoodInputDraft?,
    val revisions: Map<String, SyncRevision>,
    val effects: List<NutritionEffect>,
    val images: Map<String, String?>,
    val coverage: List<DiaryCoverage> = emptyList(),
    val tasks: List<MealRow> = emptyList(),
    val receipts: List<MealReceipt> = emptyList(),
) {
    @Serializable private data class Envelope(val digest: String, val archive: FoodArchive)

    private fun imageNames() = buildSet {
        tasks.mapNotNullTo(this) { it.photo }
        entries.mapNotNullTo(this) { it.imageFilename }
        analysis?.imageFilename?.let { add(it) }
        addAll(input?.resolvedImageFilenames.orEmpty())
    }.filter { it.isNotBlank() }.toSortedSet()

    fun linkedTasks(): FoodArchive {
        val ids = entries.mapTo(hashSetOf()) { it.id.toString() }
        val linked = tasks.filter { it.stage != MealStage.EATEN.name || it.entryId in ids }
        val kept = linked.mapTo(hashSetOf()) { it.id }
        return copy(tasks = linked, receipts = receipts.filter { it.taskId in kept })
    }

    private fun validate() {
        require(formatVersion == 1 && schemaVersion in 1..3)
        require(schemaVersion >= 2 || coverage.isEmpty())
        require(schemaVersion >= 3 || tasks.isEmpty() && receipts.isEmpty())
        val taskIds = tasks.map { it.id }.toSet()
        require(taskIds.size == tasks.size && receipts.distinctBy { it.operationId }.size == receipts.size)
        require(receipts.all { it.taskId in taskIds })
        tasks.forEach { row ->
            java.time.LocalDate.parse(row.day)
            val task = row.task()
            // Older task JSON omits fields added since export. The envelope protects its exact bytes.
            require(task.row().copy(content = row.content) == row && task.revision > 0 && task.generation > 0)
            require(task.offers.distinctBy { it.id }.size == task.offers.size)
            task.offers.forEach {
                java.time.LocalDate.parse(it.day)
                require(it.id.isNotBlank() && it.candidateId.isNotBlank())
            }
            require(task.selectedOffer == null || task.offer() != null)
            require(task.stage != MealStage.PLANNED || task.planned != null)
            require(task.stage != MealStage.EATEN || task.entryId != null)
            require(task.draft.menu.isEmpty() || task.draft.selected in task.draft.menu.indices)
        }
        require(coverage.distinctBy { it.date }.size == coverage.size)
        coverage.forEach { it.validate() }
        require(entries.distinctBy { it.id }.size == entries.size)
        require(revisions.values.all { it.kind == "food" })
        require(effects.distinctBy { it.entityId }.size == effects.size)
        for (effect in effects) {
            UUID.fromString(effect.entityId)
            require(effect.action in setOf("write", "update", "delete"))
        }
        require(images.keys == imageNames())
        val hash = Regex("[a-f0-9]{64}")
        for ((name, digest) in images) {
            require(name == File(name).name && name != "." && name != "..")
            require(digest == null || hash.matches(digest))
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun write(output: OutputStream, store: FoodImageStore) {
        validate()
        ZipOutputStream(output.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("diary.json"))
            Json.encodeToStream(Envelope(archiveDigest(this), this), zip)
            zip.closeEntry()
            for ((name, digest) in images) {
                if (digest == null) continue
                zip.putNextEntry(ZipEntry("images/$name"))
                check(store.file(name).inputStream().use { copyDigest(it, zip) } == digest)
                zip.closeEntry()
            }
        }
    }

    companion object {
        private fun copyDigest(input: InputStream, output: OutputStream? = null): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val source = DigestInputStream(input, digest)
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                output?.write(buffer, 0, count)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        suspend fun create(prefs: PreferencesStore, store: FoodImageStore): FoodArchive = prefs.withFoodRead {
            val diary = prefs.diary
            val state = diary.state()
            val snapshot = FoodArchive(
                1, 3, BuildConfig.SOURCE_SHA, Instant.now().toString(), diary.all(),
                state.analysis?.let { prefs.json.decodeFromString<PendingFoodAnalysisDraft>(it) },
                state.input?.let { prefs.json.decodeFromString<PendingFoodInputDraft>(it) },
                diary.revisions().filterValues { it.kind == "food" }, diary.dao.effects(), emptyMap(),
                prefs.chatStore.database.evidence().coverage(),
                prefs.chatStore.database.meals().all(), prefs.chatStore.database.meals().receipts(),
            ).linkedTasks()
            snapshot.copy(images = snapshot.imageNames().associateWith { name ->
                require(name == File(name).name && name != "." && name != "..")
                store.file(name).takeIf { it.isFile }?.inputStream()?.use { copyDigest(it) }
            }).also { it.validate() }
        }

        // Only copy media on confirmation. Use content-based new names, so cancellation
        // and a failed transaction cannot replace a photo used by the live diary.
        private fun install(zip: ZipInputStream, images: FoodImageStore, hash: String): String {
            val name = "restored-$hash.jpg"
            val target = images.file(name)
            val temp = File.createTempFile("diary-", ".tmp", target.parentFile)
            try {
                FileOutputStream(temp).use {
                    require(copyDigest(zip, it) == hash)
                    it.fd.sync()
                }
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                return name
            } finally {
                temp.delete()
            }
        }

        @OptIn(ExperimentalSerializationApi::class)
        fun read(input: InputStream, expected: FoodArchive? = null, store: FoodImageStore? = null): FoodArchive =
            ZipInputStream(input.buffered()).use { zip ->
                require(zip.nextEntry?.name == "diary.json")
                val envelope = Json.decodeFromStream<Envelope>(zip)
                val data = envelope.archive
                require(envelope.digest == archiveDigest(data))
                data.validate()
                if (expected != null) require(data == expected)
                val mapping = mutableMapOf<String, String>()
                for ((name, hash) in data.images) {
                    if (hash == null) continue
                    require(zip.nextEntry?.name == "images/$name")
                    if (store == null) require(copyDigest(zip) == hash)
                    else mapping[name] = install(zip, store, hash)
                }
                require(zip.nextEntry == null)
                if (store == null) data else data.remap(mapping)
            }
    }

    private fun remap(mapping: Map<String, String>): FoodArchive {
        fun filename(name: String?) = name?.let { mapping[it] }
        return copy(
            entries = entries.map { it.copy(imageFilename = filename(it.imageFilename)) },
            analysis = analysis?.copy(imageFilename = filename(analysis.imageFilename)),
            input = input?.copy(imageFilename = "", imageFilenames = input.resolvedImageFilenames.mapNotNull(::filename)),
            tasks = tasks.map { row ->
                val task = row.task()
                task.copy(photo = filename(task.photo), revision = task.revision + 1,
                    draft = if (task.draft.reference == null) task.draft else task.draft.copy(sourceEpoch = -1)).row()
            },
            images = mapping.entries.associate { (old, new) -> new to images[old] },
        )
    }

    suspend fun preview(prefs: PreferencesStore) = prefs.withFoodRead {
        DiaryRestore(this@FoodArchive, prefs.diary.state().token, prefs.diary.dao.effects())
    }
}

internal suspend fun PreferencesStore.restoreDiary(
    preview: DiaryRestore, input: InputStream, images: FoodImageStore,
) = foodPersistence.deliveryMutex.withLock {
    withFoodRead {
        val dao = diary.dao
        val old = diary.state()
        if (old.token != preview.token || dao.effects() != preview.effects) throw DiaryChanged()
        val data = FoodArchive.read(input, preview.archive, images).linkedTasks()
        val next = old.copy(epoch = old.epoch + 1, analysis = data.analysis?.let { json.encodeToString(it) },
            input = data.input?.let { json.encodeToString(it) }, token = UUID.randomUUID().toString())
        val zone = ZoneId.of(next.zone)
        try {
            chatStore.database.withTransaction {
                val meals = chatStore.database.meals()
                val previous = meals.all().associate { it.id to it.revision }
                meals.clearReceipts()
                meals.clear()
                for (row in data.tasks) {
                    val revision = maxOf(row.revision, (previous[row.id] ?: 0L) + 1)
                    meals.put(row.task().copy(revision = revision).row())
                }
                data.receipts.forEach { meals.receipt(it) }
                dao.clearEntries()
                dao.clearEffects()
                dao.clearFoodRevisions()
                chatStore.database.evidence().clearCoverage()
                chatStore.database.evidence().save(data.coverage)
                data.entries.chunked(500).forEach { batch ->
                    val rows = batch.map { diary.row(it, zone) }
                    dao.insert(rows)
                    diary.verifyRows(rows)
                }
                dao.saveRevisions(data.revisions.toRows())
                dao.enqueue(data.effects)
                diary.rebuildTotals(next)
                dao.save(next)
                foodPersistence.afterStage?.invoke("diary-restored")
            }
            publishDiaryEpoch(next.epoch)
        } finally {
            foodPersistence.publish()
        }
    }
}

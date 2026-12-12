package app.chompass.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import app.chompass.R
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import app.chompass.data.KeyStore
import app.chompass.data.PreferencesStore
import app.chompass.data.SyncRevision
import app.chompass.data.revisionKey
import app.chompass.data.nextRevision
import app.chompass.data.applyBodyFatBucketChangesImpl
import app.chompass.data.applyCompositionBucketChangesImpl
import app.chompass.data.applyMeasurementBucketChangesImpl
import app.chompass.data.applyWeightBucketChangesImpl
import app.chompass.data.saveFavoritesLocked
import app.chompass.data.setCaffeineEntriesImpl
import app.chompass.data.setFavoritesAtomicImpl
import app.chompass.data.setGoalJournalImpl
import app.chompass.data.setNicotineEntriesImpl
import app.chompass.data.setNoteEntriesImpl
import app.chompass.data.setRecipesImpl
import app.chompass.data.setWaterEntriesImpl
import app.chompass.data.updateSyncRevisionsImpl
import app.chompass.data.withCollectionLock
import app.chompass.export.SyncDocument
import app.chompass.export.SyncMerge
import app.chompass.models.BodyFatEntry
import app.chompass.models.BodyMeasurement
import app.chompass.models.BodyCompositionEntry
import app.chompass.models.FoodEntry
import app.chompass.models.GoalJournal
import app.chompass.models.WeightEntry
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID

/**
 * Builds / applies sync-1.0 documents and optionally exchanges them over user-hosted WebDAV.
 */
class SyncRepository(
    private val prefs: PreferencesStore,
    private val keyStore: KeyStore,
    private val webDav: WebDavClient = WebDavClient(),
    private val appContext: Context,
    /** Local photo bytes + hashing for the opt-in WebDAV photo phase (#122). */
    private val imageStore: app.chompass.services.FoodImageStore? = null,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    sealed class SyncResult {
        data class Success(val message: String) : SyncResult()
        data class Failed(val message: String) : SyncResult()
    }

    suspend fun exportDocumentJson(
        zone: ZoneId = ZoneId.systemDefault(),
        emitPhotos: Boolean = true,
    ): String = snapshot(zone, emitPhotos).encode()

    private class Snapshot(val epoch: Long, val encode: () -> String)

    private suspend fun snapshot(zone: ZoneId, emitPhotos: Boolean) = prefs.withCollectionLock {
        val withPhotos = emitPhotos && prefs.webDavPhotosEnabled.first()
        val (food, revisions, epoch) = prefs.foodSyncSnapshot()
        val favorites = prefs.favoriteFoodEntries.first()
        val weights = prefs.weightEntries.first()
        val bodyFats = prefs.bodyFatEntries.first()
        val measurements = prefs.bodyMeasurements.first()
        val compositions = prefs.bodyCompositions.first()
        val water = prefs.waterEntries.first()
        val notes = prefs.noteEntries.first()
        val nicotine = prefs.nicotineEntries.first()
        val caffeine = prefs.caffeineEntries.first()
        val recipes = prefs.recipes.first()
        val journal = prefs.goalJournal.first()
        // Keep encoding and the wire merge out of the critical section.
        Snapshot(epoch) {
            SyncDocument.buildJson(
                foodEntries = if (withPhotos) food else food.map { it.copy(photoFilenames = emptyList()) },
                favorites = if (withPhotos) favorites else favorites.map { it.copy(photoFilenames = emptyList()) },
                weights = weights,
                bodyFats = bodyFats,
                measurements = measurements,
                compositions = compositions,
                water = water,
                dailyNotes = notes,
                nicotine = nicotine,
                caffeine = caffeine,
                recipes = recipes,
                goalJournal = journal,
                revisions = revisions.mapValues { (_, rev) ->
                    SyncDocument.Revision(rev.updatedAt, rev.deletedAt, rev.kind)
                },
                zone = zone,
            )
        }
    }

    suspend fun importDocumentJson(jsonText: String, zone: ZoneId = ZoneId.systemDefault()): SyncResult {
        val remoteParsed = SyncDocument.parse(jsonText, zone)
        if (remoteParsed !is SyncDocument.ParseResult.Success) {
            return SyncResult.Failed(
                when (remoteParsed) {
                    is SyncDocument.ParseResult.Malformed -> remoteParsed.reason
                    else -> appContext.getString(R.string.sync_error_unsupported_file)
                },
            )
        }
        return mergeRemote(remoteParsed.parsed, zone)
    }

    private suspend fun mergeRemote(remote: SyncDocument.Parsed, zone: ZoneId): SyncResult {
        repeat(3) {
            val baseline = snapshot(zone, emitPhotos = true)
            val local = SyncDocument.parse(baseline.encode(), zone) as? SyncDocument.ParseResult.Success
                ?: return SyncResult.Failed(appContext.getString(R.string.sync_error_build_local_doc))
            val merged = SyncDocument.mergeRawDocuments(local.parsed.raw, remote.raw)
            val text = json.encodeToString(JsonObject.serializer(), merged)
            val parsed = SyncDocument.parse(text, zone) as? SyncDocument.ParseResult.Success
                ?: return SyncResult.Failed(appContext.getString(R.string.sync_error_merged_invalid))
            prefs.withCollectionLock {
                if (prefs.syncEpoch.first() == baseline.epoch) {
                    return applyMergedDocument(parsed.parsed, local.parsed)
                }
            }
        }
        return SyncResult.Failed(appContext.getString(R.string.sync_pending_local_changes))
    }

    /**
     * Opt-in foreground auto-sync: at most once per local calendar day when WebDAV is configured.
     * Returns null when skipped; otherwise the result of [syncNow].
     */
    suspend fun maybeAutoSyncWebDav(zone: ZoneId = ZoneId.systemDefault()): SyncResult? {
        val url = normalizeWebDavUrl(prefs.webDavUrl.first())
        val user = prefs.webDavUsername.first().trim()
        val password = keyStore.webDavPassword().orEmpty()
        val today = LocalDate.now(zone)
        if (!shouldAutoRunOnOpen(
                enabled = prefs.webDavEnabled.first(),
                configured = url.isNotEmpty() && user.isNotEmpty() && password.isNotEmpty(),
                today = today,
                lastRunAtIso = prefs.lastSyncAt.first(),
                lastAutoRunDayIso = prefs.webDavAutoSyncDay.first(),
                zone = zone,
            )
        ) {
            return null
        }
        prefs.setWebDavAutoSyncDay(today.toString())
        return syncNow(zone)
    }

    /**
     * Opt-in foreground local backup: at most once per local calendar day when a
     * folder is chosen. Returns null when skipped; otherwise the result of [backupLocalFileNow].
     */
    suspend fun maybeAutoBackupLocalFile(zone: ZoneId = ZoneId.systemDefault()): SyncResult? {
        val treeUri = prefs.localBackupTreeUri.first()
        val today = LocalDate.now(zone)
        val enabled = prefs.localBackupEnabled.first() && prefs.localBackupAutoEnabled.first()
        if (!shouldAutoRunOnOpen(
                enabled = enabled,
                configured = treeUri.isNotBlank(),
                today = today,
                lastRunAtIso = prefs.lastLocalBackupAt.first(),
                lastAutoRunDayIso = prefs.localBackupAutoDay.first(),
                zone = zone,
            )
        ) {
            return null
        }
        prefs.setLocalBackupAutoDay(today.toString())
        return backupLocalFileNow(zone)
    }

    /**
     * Writes the current document to Chompass-sync.json in the chosen folder,
     * replacing the previous backup. Photos stay out: their bytes live in app
     * storage, so a file outside it must not advertise refs it does not carry.
     */
    suspend fun backupLocalFileNow(zone: ZoneId = ZoneId.systemDefault()): SyncResult {
        val treeUri = prefs.localBackupTreeUri.first()
        if (treeUri.isBlank()) {
            return SyncResult.Failed(appContext.getString(R.string.sync_error_configure_local))
        }
        if (!prefs.localBackupEnabled.first()) {
            return SyncResult.Failed(appContext.getString(R.string.sync_error_local_backup_disabled))
        }
        return try {
            val tree = Uri.parse(treeUri)
            LocalBackupFile.write(appContext, tree, exportDocumentJson(zone, emitPhotos = false))
            prefs.setLastLocalBackupAt(Instant.now().toString())
            SyncResult.Success(appContext.getString(R.string.sync_success_local_backup))
        } catch (t: Throwable) {
            SyncResult.Failed(
                appContext.getString(
                    R.string.error_local_backup_failed,
                    t.localizedMessage ?: appContext.getString(R.string.error_unknown),
                ),
            )
        }
    }

    suspend fun syncNow(
        zone: ZoneId = ZoneId.systemDefault(),
        onStatus: ((String) -> Unit)? = null,
    ): SyncResult {
        val url = normalizeWebDavUrl(prefs.webDavUrl.first())
        val user = prefs.webDavUsername.first().trim()
        val password = keyStore.webDavPassword().orEmpty()
        if (url.isEmpty() || user.isEmpty() || password.isEmpty()) {
            return SyncResult.Failed(appContext.getString(R.string.sync_error_configure_webdav))
        }
        return try {
            prefs.recordSyncStatus("syncing")
            backfillRevisionsIfNeeded()
            repeat(3) {
                val remote = webDav.get(url, user, password)
                val mode = webDavPutMode(remote.etag, remote.notFound)
                if (mode == null) {
                    prefs.recordSyncStatus(if (remote.etag.isNullOrBlank()) "missing_etag" else "weak_or_invalid_etag")
                    return SyncResult.Failed(appContext.getString(R.string.sync_error_strong_etag))
                }
                val remoteParsed = if (remote.notFound) {
                    null
                } else {
                    SyncDocument.parse(remote.body.orEmpty(), zone) as? SyncDocument.ParseResult.Success
                        ?: run {
                            prefs.recordSyncStatus("invalid_document")
                            return SyncResult.Failed(appContext.getString(R.string.sync_error_remote_invalid))
                        }
                }
                if (remoteParsed != null) {
                    val apply = mergeRemote(remoteParsed.parsed, zone)
                    if (apply is SyncResult.Failed) {
                        prefs.recordSyncStatus("apply_failed")
                        return apply
                    }
                }

                // --- Photo phase (#122), before the doc PUT: downloads fill local
                // files for advertised refs, uploads PUT local bytes under
                // content-addressed refs and only then stamp refs + revisions, so
                // the doc never advertises a file the server does not have.
                val photosActive = photosActive(url)
                if (photosActive) {
                    onStatus?.invoke(appContext.getString(R.string.sync_photos_syncing))
                    if (syncPhotoFiles(url, user, password)) {
                        prefs.recordSyncStatus("photos_failed")
                        return SyncResult.Failed(appContext.getString(R.string.sync_photos_failed))
                    }
                }

                // localRaw AFTER the photo phase so fresh refs + touched revisions ride the PUT.
                val upload = snapshot(zone, emitPhotos = photosActive)
                val localJsonForPut = upload.encode()
                val localParsedForPut = SyncDocument.parse(localJsonForPut, zone) as? SyncDocument.ParseResult.Success
                    ?: run {
                        prefs.recordSyncStatus("invalid_local_document")
                        return SyncResult.Failed(appContext.getString(R.string.sync_error_local_rebuild_failed))
                    }
                val mergedForPut = if (remoteParsed == null) {
                    localJsonForPut
                } else {
                    json.encodeToString(
                        JsonObject.serializer(),
                        SyncDocument.mergeRawDocuments(localParsedForPut.parsed.raw, remoteParsed.parsed.raw),
                    )
                }

                val put = webDav.put(url, user, password, mergedForPut, mode)
                if (!put.conflict) {
                    val complete = prefs.recordSyncStatus(null, put.etag, upload.epoch)
                    return if (complete) SyncResult.Success(appContext.getString(R.string.sync_success_synced))
                    else SyncResult.Failed(appContext.getString(R.string.sync_pending_local_changes))
                }
            }
            prefs.recordSyncStatus("conflict")
            SyncResult.Failed(appContext.getString(R.string.sync_error_conflict_persisted))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            prefs.recordSyncStatus(if (t is java.io.IOException) "network" else "failed")
            SyncResult.Failed(t.localizedMessage ?: appContext.getString(R.string.error_webdav_sync_failed))
        }
    }

    /** The photo phase runs only when opted in, on an allowed network, with a parseable URL (#122). */
    private suspend fun photosActive(url: String): Boolean {
        if (imageStore == null) return false
        if (!prefs.webDavPhotosEnabled.first()) return false
        if (prefs.webDavPhotosWifiOnly.first() && photosBlockedByNetwork()) return false
        return url.contains('/')
    }

    /** True when the active network is missing, unvalidated, or metered — photo transfer not allowed. */
    private fun photosBlockedByNetwork(): Boolean {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return true
        val network = cm.activeNetwork ?: return true
        val caps = cm.getNetworkCapabilities(network) ?: return true
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return true
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /**
     * Opt-in photo transfer (#122). Downloads: advertised refs without a local
     * file fetch their bytes (404 keeps the ref — other devices still advertise
     * it; retried next sync; no revision touch, `imageFilename` is
     * wire-invisible). Uploads: each local photo is PUT under its
     * content-addressed ref; `photoFilenames` + a revision touch are written
     * only after a successful PUT, so the doc never advertises a missing file.
     * Returns true on a hard upload failure (caller aborts before the doc PUT).
     */
    private suspend fun syncPhotoFiles(url: String, user: String, password: String): Boolean {
        val store = imageStore ?: return false
        val photoBase = url.substringBeforeLast('/') + "/photos/"

        // The uploaded-ref cache belongs to one WebDAV URL; a switch resets it.
        var cached = prefs.webDavSyncedPhotos.first()
        if (prefs.webDavSyncedPhotosUrl.first() != url) {
            cached = emptySet()
            prefs.setWebDavSyncedPhotos(emptySet(), url)
        }

        // Downloads: refs advertised for entries without local bytes.
        val foodNow = prefs.foodEntries.first()
        val downloadedFood = mutableListOf<FoodEntry>()
        for (entry in foodNow) {
            val ref = entry.photoFilenames.firstOrNull() ?: continue
            if (entry.imageFilename != null) continue
            val bytes = try {
                webDav.getBinary(photoBase + ref.removePrefix("photos/"), user, password)
            } catch (t: Throwable) {
                continue // transient GET failure: ref stays, retried next sync
            } ?: continue // 404: keep the ref, never drop it
            val stored = store.storeBytes(bytes, UUID.randomUUID()) ?: continue
            downloadedFood += entry.copy(imageFilename = stored)
            cached += ref // the bytes came from the server — no re-upload needed
        }
        if (downloadedFood.isNotEmpty()) {
            prefs.updateFoodPhotoFields(downloadedFood, updateRemoteRef = false)
        }

        // Same for favorites (own rows, own photos).
        val favoritesNow = prefs.favoriteFoodEntries.first()
        val downloadedFavorites = mutableListOf<FoodEntry>()
        for (entry in favoritesNow) {
            val ref = entry.photoFilenames.firstOrNull() ?: continue
            if (entry.imageFilename != null) continue
            val bytes = try {
                webDav.getBinary(photoBase + ref.removePrefix("photos/"), user, password)
            } catch (t: Throwable) {
                continue
            } ?: continue
            val stored = store.storeBytes(bytes, UUID.randomUUID()) ?: continue
            downloadedFavorites += entry.copy(imageFilename = stored)
            cached += ref
        }
        if (downloadedFavorites.isNotEmpty()) {
            applyFavoritePhotos(favoritesNow, downloadedFavorites, upload = false)
        }

        // Uploads: local bytes not known to be on the server yet.
        val refsUpdatedFood = mutableListOf<FoodEntry>()
        val refsUpdatedFavorites = mutableListOf<FoodEntry>()

        suspend fun uploadFor(entries: List<FoodEntry>, collect: (FoodEntry) -> Unit): Boolean {
            for (entry in entries) {
                val filename = entry.imageFilename ?: continue
                val file = store.file(filename)
                if (!file.canRead() || file.length() == 0L) continue
                val bytes = file.readBytes()
                val ref = app.chompass.services.FoodImageStore.contentRef(bytes)
                if (ref !in cached) {
                    val first = try {
                        webDav.putBytes(photoBase + ref.removePrefix("photos/"), user, password, bytes)
                    } catch (t: Throwable) {
                        return true
                    }
                    val put = if (first.conflict) {
                        try {
                            webDav.mkcol(photoBase, user, password)
                        } catch (t: Throwable) {
                            return true
                        }
                        try {
                            webDav.putBytes(photoBase + ref.removePrefix("photos/"), user, password, bytes)
                        } catch (t: Throwable) {
                            return true
                        }
                    } else first
                    if (put.conflict) return true
                    cached += ref
                    prefs.setWebDavSyncedPhotos(cached, url)
                }
                // Stamp the ref only after a successful PUT; a changed photo
                // (re-pick overwrites the file) moves to the fresh ref.
                if (entry.photoFilenames.firstOrNull() != ref &&
                    app.chompass.services.FoodImageStore.contentRef(file) == ref) {
                    collect(entry.copy(photoFilenames = listOf(ref)))
                }
            }
            return false
        }

        if (uploadFor(prefs.foodEntries.first()) { refsUpdatedFood += it }) return true
        if (refsUpdatedFood.isNotEmpty()) {
            prefs.updateFoodPhotoFields(refsUpdatedFood, updateRemoteRef = true)
        }
        val uploading = prefs.favoriteFoodEntries.first()
        if (uploadFor(uploading) { refsUpdatedFavorites += it }) return true
        if (refsUpdatedFavorites.isNotEmpty()) {
            applyFavoritePhotos(uploading, refsUpdatedFavorites, upload = true)
        }
        return false
    }

    internal suspend fun applyFavoritePhotos(
        before: List<FoodEntry>,
        transferred: List<FoodEntry>,
        upload: Boolean,
    ) = prefs.withCollectionLock {
        val baseline = before.associateBy { it.id }
        val transfers = transferred.associateBy { it.id }
        val current = prefs.favoriteFoodEntries.first()
        val updated = current.map { row ->
            val original = baseline[row.id] ?: return@map row
            val photo = transfers[row.id] ?: return@map row
            if (row.imageFilename != original.imageFilename || row.photoFilenames != original.photoFilenames) {
                return@map row
            }
            if (upload) row.copy(photoFilenames = photo.photoFilenames)
            else row.copy(imageFilename = photo.imageFilename)
        }
        if (updated != current) {
            if (upload) prefs.saveFavoritesLocked(updated) else prefs.setFavoritesAtomicImpl(updated)
        }
    }

    suspend fun touch(id: UUID, kind: String) = touchMany(listOf(id to kind))

    suspend fun touchMany(updates: List<Pair<UUID, String>>) {
        if (updates.isEmpty()) return
        prefs.updateSyncRevisions { current ->
            val now = Instant.now().toString()
            updates.forEach { (id, kind) ->
                val key = revisionKey(kind, id.toString())
                current[key] = nextRevision(current[key], SyncRevision(updatedAt = now, kind = kind))
            }
        }
    }

    suspend fun tombstone(id: UUID, kind: String) {
        prefs.updateSyncRevisions { current ->
            val now = Instant.now().toString()
            val key = revisionKey(kind, id.toString())
            current[key] = nextRevision(current[key], SyncRevision(updatedAt = now, deletedAt = now, kind = kind))
        }
    }

    /**
     * One-time repair for records created while WebDAV was disabled (or before
     * revision tracking existed): records a live revision for every current
     * row the revision map is missing, so a freshly-enabled sync uploads the
     * whole history instead of relying on wire-level timestamp fallbacks. Runs
     * only at sync time, never on the save path.
     */
    private suspend fun backfillRevisionsIfNeeded() = prefs.withCollectionLock {
        val missing = mutableMapOf<String, String>()
        val existing = prefs.syncRevisions.first()
        fun track(id: UUID, kind: String) {
            val key = revisionKey(kind, id.toString())
            if (key !in existing) missing[key] = kind
        }
        prefs.foodEntries.first().forEach { track(it.id, "food") }
        prefs.favoriteFoodEntries.first().forEach { track(it.id, "favorite") }
        prefs.weightEntries.first().forEach { track(it.id, "weight") }
        prefs.bodyFatEntries.first().forEach { track(it.id, "bodyfat") }
        prefs.bodyMeasurements.first().forEach { track(it.id, "measure") }
        prefs.bodyCompositions.first().forEach { track(it.id, "composition") }
        prefs.waterEntries.first().forEach { track(it.id, "water") }
        prefs.noteEntries.first().forEach { track(it.id, "daily_note") }
        prefs.nicotineEntries.first().forEach { track(it.id, "nicotine") }
        prefs.caffeineEntries.first().forEach { track(it.id, "caffeine") }
        prefs.recipes.first().forEach { track(it.id, "recipe") }
        prefs.goalJournal.first().forEach { entry ->
            GoalJournal.parseDateOrNull(entry.date)?.let { track(GoalJournal.idFor(it), "goal_journal") }
        }
        if (missing.isNotEmpty()) prefs.updateSyncRevisionsImpl { current ->
            val now = Instant.now().toString()
            missing.forEach { (key, kind) -> current.putIfAbsent(key, SyncRevision(now, kind = kind)) }
        }
    }

    /** Tombstones every live sync row so a later sync of the same file cannot restore a wipe. */
    suspend fun tombstonesForWipe(now: Instant = Instant.now()): Map<String, SyncRevision> {
        val rows = mutableListOf<Pair<UUID, String>>()
        prefs.foodEntries.first().forEach { rows += it.id to "food" }
        prefs.favoriteFoodEntries.first().forEach { rows += it.id to "favorite" }
        prefs.weightEntries.first().forEach { rows += it.id to "weight" }
        prefs.bodyFatEntries.first().forEach { rows += it.id to "bodyfat" }
        prefs.bodyMeasurements.first().forEach { rows += it.id to "measure" }
        prefs.bodyCompositions.first().forEach { rows += it.id to "composition" }
        prefs.waterEntries.first().forEach { rows += it.id to "water" }
        prefs.noteEntries.first().forEach { rows += it.id to "daily_note" }
        prefs.nicotineEntries.first().forEach { rows += it.id to "nicotine" }
        prefs.caffeineEntries.first().forEach { rows += it.id to "caffeine" }
        prefs.recipes.first().forEach { rows += it.id to "recipe" }
        prefs.goalJournal.first().forEach { entry ->
            val date = GoalJournal.parseDateOrNull(entry.date) ?: return@forEach
            rows += GoalJournal.idFor(date) to "goal_journal"
        }
        return wipeTombstones(rows, now.toString())
    }

    // Caller holds the collection lock. Use the storage implementations directly
    // so remote rows keep their incoming clocks and do not become local edits.
    private suspend fun applyMergedDocument(
        doc: SyncDocument.Parsed,
        local: SyncDocument.Parsed,
    ): SyncResult {
        val revisionMap = mutableMapOf<String, SyncRevision>()

        fun track(id: String, updatedAt: String, deletedAt: String?, kind: String) {
            revisionMap[revisionKey(kind, id)] = SyncRevision(updatedAt, deletedAt, kind)
        }

        // `imageFilename` never rides the wire (local bytes only); emoji only
        // ride the wire since the #34 fix, and photo refs only since sync-1.4
        // (#122) — rows merged from older docs lack both. Re-attach the local
        // visual fields before replacing, otherwise a sync/import drops every
        // food photo and emoji (#34).
        val localFavorites = prefs.favoriteFoodEntries.first().associateBy { it.id }

        val liveFood = doc.foodEntries.mapNotNull { wire ->
            track(wire.id, wire.updatedAt, wire.deletedAt, "food")
            wire.entry
        }
        val foodBaseline = local.foodEntries.associate {
            it.id to SyncRevision(it.updatedAt, it.deletedAt, "food")
        }
        prefs.applyFoodEntriesFromSync(liveFood, revisionMap.toMap(), foodBaseline)

        val liveFavorites = doc.favorites.mapNotNull { wire ->
            track(wire.id, wire.updatedAt, wire.deletedAt, "favorite")
            wire.entry?.let { reattachLocalFields(it, localFavorites) }
        }
        prefs.setFavoritesAtomicImpl(liveFavorites)

        val liveWeights = doc.weights.mapNotNull {
            track(it.id, it.updatedAt, it.deletedAt, "weight")
            it.entry
        }
        applyMergedWeightBuckets(liveWeights, local.weights.map { it.id })

        val liveBodyFat = doc.bodyFats.mapNotNull {
            track(it.id, it.updatedAt, it.deletedAt, "bodyfat")
            it.entry
        }
        applyMergedBodyFatBuckets(liveBodyFat, local.bodyFats.map { it.id })

        val liveMeasures = doc.measurements.mapNotNull {
            track(it.id, it.updatedAt, it.deletedAt, "measure")
            it.entry
        }
        applyMergedMeasurementBuckets(liveMeasures, local.measurements.map { it.id })

        val liveCompositions = doc.compositions.mapNotNull {
            track(it.id, it.updatedAt, it.deletedAt, "composition")
            it.entry
        }
        applyMergedCompositionBuckets(liveCompositions, local.compositions.map { it.id })

        val liveWater = doc.water.mapNotNull {
            track(it.id, it.updatedAt, it.deletedAt, "water")
            it.entry
        }
        prefs.setWaterEntriesImpl(liveWater)

        val liveNotes = doc.dailyNotes.mapNotNull {
            track(it.id, it.updatedAt, it.deletedAt, "daily_note")
            it.entry
        }
        prefs.setNoteEntriesImpl(liveNotes)

        val liveNicotine = doc.nicotine.mapNotNull {
            track(it.id, it.updatedAt, it.deletedAt, "nicotine")
            it.entry
        }
        prefs.setNicotineEntriesImpl(liveNicotine)

        val liveCaffeine = doc.caffeine.mapNotNull {
            track(it.id, it.updatedAt, it.deletedAt, "caffeine")
            it.entry
        }
        prefs.setCaffeineEntriesImpl(liveCaffeine)

        val liveRecipes = doc.recipes.mapNotNull {
            track(it.id, it.updatedAt, it.deletedAt, "recipe")
            it.entry
        }
        prefs.setRecipesImpl(liveRecipes)

        // Goal journal (#60): per-day LWW by updatedAtMillis (GoalJournal.merge
        // against the local list — the wire merge already collapsed ids), then
        // the 400-day prune. Rows absent from an older remote parse to [] and
        // merge to a no-op, so pre-#60 docs round-trip untouched.
        doc.goalJournal.forEach {
            track(it.id, it.updatedAt, it.deletedAt, "goal_journal")
        }
        val deletedDays = doc.goalJournal.filter { it.deletedAt != null }.mapTo(hashSetOf()) { it.id }
        val localJournal = prefs.goalJournal.first().filterNot { entry ->
            GoalJournal.parseDateOrNull(entry.date)?.let { GoalJournal.idFor(it).toString() } in deletedDays
        }
        val mergedJournal = GoalJournal.prune(
            GoalJournal.merge(localJournal, doc.goalJournal.mapNotNull { it.entry }),
            LocalDate.now(),
        )
        prefs.setGoalJournalImpl(mergedJournal)

        prefs.updateSyncRevisionsImpl { current ->
            revisionMap.filterValues { it.kind != "food" }.forEach { (id, incoming) ->
                val saved = current[id]
                if (saved == null || saved.updatedAt < incoming.updatedAt ||
                    (saved.updatedAt == incoming.updatedAt && saved.deletedAt == null)) {
                    current[id] = incoming
                }
            }
        }
        return SyncResult.Success(appContext.getString(R.string.sync_success_applied))
    }

    /**
     * Apply merged body-metric rows without [PreferencesStore.setWeightEntries]
     * replaceAll. Upsert the merged live set and drop only ids that were in the
     * local *export snapshot* and did not survive the merge. A weigh-in logged
     * after that snapshot (#63) is not in [localIds], so it stays.
     */
    private suspend fun applyMergedWeightBuckets(live: List<WeightEntry>, localIds: Collection<String>) {
        val drop = uuidDropSet(localIds, live.map { it.id.toString() })
        val current = prefs.weightEntries.first()
        prefs.applyWeightBucketChangesImpl(
            upsertsByMonth = live.groupBy { it.date.monthBucket() },
            removalIdsByMonth = removalsByMonth(
                current, live, drop, idOf = { it.id }, monthOf = { it.date.monthBucket() },
            ),
        )
    }

    private suspend fun applyMergedBodyFatBuckets(live: List<BodyFatEntry>, localIds: Collection<String>) {
        val drop = uuidDropSet(localIds, live.map { it.id.toString() })
        val current = prefs.bodyFatEntries.first()
        prefs.applyBodyFatBucketChangesImpl(
            upsertsByMonth = live.groupBy { it.date.monthBucket() },
            removalIdsByMonth = removalsByMonth(
                current, live, drop, idOf = { it.id }, monthOf = { it.date.monthBucket() },
            ),
        )
    }

    private suspend fun applyMergedMeasurementBuckets(live: List<BodyMeasurement>, localIds: Collection<String>) {
        val drop = uuidDropSet(localIds, live.map { it.id.toString() })
        val current = prefs.bodyMeasurements.first()
        prefs.applyMeasurementBucketChangesImpl(
            upsertsByMonth = live.groupBy { it.date.monthBucket() },
            removalIdsByMonth = removalsByMonth(
                current, live, drop, idOf = { it.id }, monthOf = { it.date.monthBucket() },
            ),
        )
    }

    private suspend fun applyMergedCompositionBuckets(live: List<BodyCompositionEntry>, localIds: Collection<String>) {
        val drop = uuidDropSet(localIds, live.map { it.id.toString() })
        val current = prefs.bodyCompositions.first()
        prefs.applyCompositionBucketChangesImpl(
            upsertsByMonth = live.groupBy { it.date.monthBucket() },
            removalIdsByMonth = removalsByMonth(
                current, live, drop, idOf = { it.id }, monthOf = { it.date.monthBucket() },
            ),
        )
    }
}

private fun Instant.monthBucket(): YearMonth = YearMonth.from(atZone(ZoneId.systemDefault()))

private fun uuidDropSet(localIds: Collection<String>, mergedLiveIds: Collection<String>): Set<UUID> =
    SyncMerge.dropIdsNotInMerged(localIds, mergedLiveIds).mapNotNull {
        runCatching { UUID.fromString(it) }.getOrNull()
    }.toSet()

private fun <T> removalsByMonth(
    current: List<T>,
    live: List<T>,
    dropIds: Set<UUID>,
    idOf: (T) -> UUID,
    monthOf: (T) -> YearMonth,
): Map<YearMonth, Set<UUID>> {
    val destinations = live.associate { idOf(it) to monthOf(it) }
    return current.filter { row ->
        val id = idOf(row)
        val target = destinations[id]
        id in dropIds || (target != null && target != monthOf(row))
    }
        .groupBy(monthOf)
        .mapValues { (_, rows) -> rows.map(idOf).toSet() }
}

/**
 * The sync wire never carries `imageFilename` (local bytes only), and only
 * carries emoji since the #34 fix and photo refs since sync-1.4 (#122), so a
 * merged row is usually parsed without them. Keep the local visual fields (the
 * wire never overwrites one either; the emoji picker only sets, never removes)
 * so applying a merged document cannot drop food photos or emoji (#34). A wire
 * row carrying fresh photo refs wins over local ones (photo re-pick moved the
 * ref); a row without refs keeps the local refs (photo phase gated off).
 */
internal fun reattachLocalFields(entry: FoodEntry, local: Map<UUID, FoodEntry>): FoodEntry {
    return app.chompass.data.reattachFoodLocalFields(entry, local[entry.id])
}

/** Retain a tombstone for each distinct kind and id. */
internal fun wipeTombstones(rows: List<Pair<UUID, String>>, now: String): Map<String, SyncRevision> {
    val out = LinkedHashMap<String, SyncRevision>()
    for ((id, kind) in rows) {
        out[revisionKey(kind, id.toString())] = SyncRevision(updatedAt = now, deletedAt = now, kind = kind)
    }
    return out
}

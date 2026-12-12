package app.chompass.ui.settings

import android.content.Context
import android.net.Uri
import app.chompass.AppContainer
import app.chompass.R
import app.chompass.export.BodyMetricsImportResult
import app.chompass.export.BodyMetricsImporter
import app.chompass.export.DiaryArchiveReader
import app.chompass.export.DiaryImportResult
import app.chompass.export.DiaryImporter
import app.chompass.models.CurrentMealCatalog
import app.chompass.sync.SettingsExportFile
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Content resolver, parsing, image writes and repository calls all run off the UI thread. */
internal class DataFileActions(private val container: AppContainer, private val activityContext: Context) {
    suspend fun importDiary(uri: Uri): String = withContext(Dispatchers.IO) {
        val bytes = activityContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        if (bytes == null || bytes.isEmpty()) {
            return@withContext activityContext.getString(R.string.import_diary_empty)
        }
        // Photo ZIP exports (1.7) are sniffed by magic; everything else is plain JSON text.
        val archive = if (bytes.size >= 4 && bytes.copyOfRange(0, 4)
                .contentEquals(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
        ) {
            DiaryArchiveReader.read(bytes)
                ?: throw IllegalStateException("Not a 好好吃饭 diary ZIP")
        } else null
        val text = archive?.first ?: bytes.toString(Charsets.UTF_8)
        if (text.isBlank()) {
            return@withContext activityContext.getString(R.string.import_diary_empty)
        }
        when (val result = DiaryImporter.parse(text)) {
            is DiaryImportResult.Success -> {
                val currentCatalog = container.prefs.mealCatalog.first()
                val merged = currentCatalog.unionImported(result.mealCatalog)
                if (merged != currentCatalog) {
                    container.prefs.setMealCatalog(merged)
                    CurrentMealCatalog.value = merged
                }
                // Restore archived photo bytes before persisting; refs missing
                // from the ZIP import without a photo.
                val entriesToImport = if (archive != null && result.photosByEntryId.isNotEmpty()) {
                    val photoBytes = archive.second
                    result.entries.map { entry ->
                        val bytesForRef = result.photosByEntryId[entry.id.toString()]
                            ?.firstNotNullOfOrNull { ref -> photoBytes[ref] }
                        if (bytesForRef == null) entry
                        else container.imageStore.storeBytes(bytesForRef, entry.id)
                            ?.let { fn -> entry.copy(imageFilename = fn) }
                            ?: entry
                    }
                } else result.entries
                val imported = if (entriesToImport.isEmpty()) 0
                    else container.foodRepository.importEntries(entriesToImport)
                if (result.untrackedDates.isNotEmpty()) {
                    val existing = container.prefs.untrackedDays.first().toMutableSet()
                    val kcal = container.prefs.untrackedKcalByDay.first().toMutableMap()
                    result.untrackedDates.forEach { existing += it.toString() }
                    result.untrackedKcalByDay.forEach { (d, v) -> kcal[d.toString()] = v }
                    container.prefs.setUntrackedDays(existing)
                    container.prefs.setUntrackedKcalByDay(kcal)
                }
                for ((date, noteText) in result.notesByDay) {
                    container.notesRepository.setNote(date, noteText)
                }
                if (imported <= 0 && result.untrackedDates.isEmpty() && result.notesByDay.isEmpty()) {
                    return@withContext activityContext.getString(R.string.import_diary_empty)
                }
                activityContext.getString(
                    R.string.import_diary_success_count,
                    imported
                )
            }
            DiaryImportResult.EmptyPayload -> {
                return@withContext activityContext.getString(R.string.import_diary_empty)
            }
            is DiaryImportResult.UnsupportedFormat -> {
                activityContext.getString(
                    R.string.import_diary_unsupported,
                    result.reason,
                )
            }
            is DiaryImportResult.Malformed -> {
                activityContext.getString(
                    R.string.import_diary_malformed,
                    result.reason
                )
            }
        }
    }

    suspend fun importBodyMetrics(uri: Uri): String = withContext(Dispatchers.IO) {
        val text = activityContext.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        if (text.isNullOrBlank()) {
            return@withContext activityContext.getString(R.string.import_body_metrics_empty)
        }
        when (val result = BodyMetricsImporter.parse(text)) {
            is BodyMetricsImportResult.Success -> {
                val w = container.weightRepository.importFromFile(result.weights)
                val f = container.bodyFatRepository.importFromFile(result.bodyFats)
                val m = container.bodyMeasurementRepository.importFromFile(result.measurements)
                val c = container.bodyCompositionRepository.importFromFile(result.compositions)
                if (w + f + m + c <= 0) {
                    return@withContext activityContext.getString(R.string.import_body_metrics_empty)
                }
                val base = activityContext.getString(
                    R.string.import_body_metrics_success, w, f, m
                )
                if (c > 0) {
                    base + " " + activityContext.getString(
                        R.string.import_body_metrics_success_composition, c
                    )
                } else {
                    base
                }
            }
            BodyMetricsImportResult.EmptyPayload -> {
                return@withContext activityContext.getString(R.string.import_body_metrics_empty)
            }
            BodyMetricsImportResult.UnsupportedFormat -> {
                return@withContext activityContext.getString(R.string.import_body_metrics_unsupported)
            }
            is BodyMetricsImportResult.Malformed -> {
                activityContext.getString(
                    R.string.import_body_metrics_malformed, result.reason
                )
            }
        }
    }

    suspend fun exportSettings(uri: Uri): String = withContext(Dispatchers.IO) {
        val buckets = SettingsExportFile.split(container.prefs.plans.settingsSnapshot().asMap())
        val json = SettingsExportFile.buildSettingsExportJson(
            buckets.strings,
            buckets.booleans,
            buckets.ints,
            buckets.floats,
            exportedAt = Instant.now().toString(),
        )
        SettingsExportFile.write(activityContext, uri, json)
        activityContext.getString(R.string.export_settings_success)
    }
}

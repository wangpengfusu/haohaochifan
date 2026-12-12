package app.chompass.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import app.chompass.sync.normalizeWebDavUrl

@Serializable
data class SyncRevision(
    val updatedAt: String,
    val deletedAt: String? = null,
    val kind: String = "food",
)

internal fun nextRevision(previous: SyncRevision?, value: SyncRevision): SyncRevision {
    if (previous == null) return value
    val last = try {
        java.time.Instant.parse(previous.updatedAt)
    } catch (_: java.time.format.DateTimeParseException) {
        return value
    }
    if (last < java.time.Instant.parse(value.updatedAt)) return value
    val stamp = last.plusMillis(1).toString()
    return value.copy(updatedAt = stamp, deletedAt = value.deletedAt?.let { stamp })
}

private val revisionSerializer = MapSerializer(String.serializer(), SyncRevision.serializer())

internal val PreferencesStore.syncRevisionsImpl: Flow<Map<String, SyncRevision>>
    get() = observeFood { diary.revisions() }

internal fun PreferencesStore.syncRevisionsFrom(prefs: Preferences): Map<String, SyncRevision> =
    prefs[Keys.SYNC_REVISIONS]?.let { json.decodeFromString(revisionSerializer, it) }.orEmpty()

internal suspend fun PreferencesStore.updateSyncRevisionsImpl(update: (MutableMap<String, SyncRevision>) -> Unit) {
    withFoodRead {
        val before = diary.revisions()
        val next = before.toMutableMap().also(update)
        if (next != before) {
            val replace = !next.keys.containsAll(before.keys)
            val changed = if (replace) next else next.filter { (key, value) -> before[key] != value }
            executeFoodWriteLocked(FoodWriteCommand(revisions = changed, replaceRevisions = replace, metadataOnly = true))
        }
    }
}

internal val PreferencesStore.syncEpochImpl: Flow<Long>
    get() = observeFood { diary.state().epoch }

internal val PreferencesStore.syncPendingReasonImpl: Flow<String?>
    get() = dataStore.data.map { it[Keys.SYNC_STATUS] }

internal suspend fun PreferencesStore.recordSyncStatusImpl(
    reason: String?,
    etag: String? = null,
    expectedEpoch: Long? = null,
): Boolean {
    return withFoodRead {
        val complete = reason == null && (expectedEpoch == null || expectedEpoch == diary.state().epoch)
        dataStore.edit {
            if (complete) {
                it.remove(Keys.SYNC_STATUS)
                it[Keys.LAST_SYNC_AT] = java.time.Instant.now().toString()
                if (etag == null) it.remove(Keys.LAST_SYNC_ETAG) else it[Keys.LAST_SYNC_ETAG] = etag
            } else {
                it[Keys.SYNC_STATUS] = reason ?: "local_changes"
            }
        }
        complete
    }
}

internal val PreferencesStore.webDavUrlImpl: Flow<String>
    get() = dataStore.data.map { it[Keys.WEBDAV_URL].orEmpty() }

internal suspend fun PreferencesStore.setWebDavUrlImpl(url: String) {
    dataStore.edit { it[Keys.WEBDAV_URL] = normalizeWebDavUrl(url) }
}

internal val PreferencesStore.mealieBaseUrlImpl: Flow<String>
    get() = dataStore.data.map { it[Keys.MEALIE_BASE_URL].orEmpty() }

internal suspend fun PreferencesStore.setMealieBaseUrlImpl(url: String) {
    val trimmed = url.trim()
    dataStore.edit {
        if (trimmed.isEmpty()) it.remove(Keys.MEALIE_BASE_URL)
        else it[Keys.MEALIE_BASE_URL] = app.chompass.services.ai.AiHttp.normalizeCustomBaseUrl(trimmed)
    }
}

internal val PreferencesStore.webDavUsernameImpl: Flow<String>
    get() = dataStore.data.map { it[Keys.WEBDAV_USERNAME].orEmpty() }

internal suspend fun PreferencesStore.setWebDavUsernameImpl(username: String) {
    // The username rides in the plaintext DataStore (like the URL): it is
    // not the secret. The WebDAV password lives in the encrypted keychain
    // (KeyStore.webDavPassword / fudai_keychain, excluded from backups).
    dataStore.edit { it[Keys.WEBDAV_USERNAME] = username.trim() }
}

internal val PreferencesStore.webDavEnabledImpl: Flow<Boolean>
    get() = dataStore.data.map { it[Keys.WEBDAV_ENABLED] ?: false }

internal suspend fun PreferencesStore.setWebDavEnabledImpl(enabled: Boolean) {
    dataStore.edit { it[Keys.WEBDAV_ENABLED] = enabled }
}

internal val PreferencesStore.webDavAutoSyncDayImpl: Flow<String?>
    get() = dataStore.data.map { it[Keys.WEBDAV_AUTO_SYNC_DAY] }

internal suspend fun PreferencesStore.setWebDavAutoSyncDayImpl(day: String?) {
    dataStore.edit {
        if (day.isNullOrBlank()) it.remove(Keys.WEBDAV_AUTO_SYNC_DAY)
        else it[Keys.WEBDAV_AUTO_SYNC_DAY] = day
    }
}

internal val PreferencesStore.webDavPhotosEnabledImpl: Flow<Boolean>
    get() = dataStore.data.map { it[Keys.WEBDAV_PHOTOS_ENABLED] ?: false }

internal suspend fun PreferencesStore.setWebDavPhotosEnabledImpl(enabled: Boolean) {
    dataStore.edit { it[Keys.WEBDAV_PHOTOS_ENABLED] = enabled }
}

internal val PreferencesStore.webDavPhotosWifiOnlyImpl: Flow<Boolean>
    get() = dataStore.data.map { it[Keys.WEBDAV_PHOTOS_WIFI_ONLY] ?: true }

internal suspend fun PreferencesStore.setWebDavPhotosWifiOnlyImpl(wifiOnly: Boolean) {
    dataStore.edit { it[Keys.WEBDAV_PHOTOS_WIFI_ONLY] = wifiOnly }
}

internal val PreferencesStore.webDavSyncedPhotosImpl: Flow<Set<String>>
    get() = dataStore.data.map { it[Keys.WEBDAV_SYNCED_PHOTOS] ?: emptySet() }

internal val PreferencesStore.webDavSyncedPhotosUrlImpl: Flow<String?>
    get() = dataStore.data.map { it[Keys.WEBDAV_SYNCED_PHOTOS_URL] }

/** Refs and their owner URL are written together so a URL switch invalidates the cache atomically. */
internal suspend fun PreferencesStore.setWebDavSyncedPhotosImpl(refs: Set<String>, ownerUrl: String) {
    dataStore.edit {
        if (refs.isEmpty()) {
            it.remove(Keys.WEBDAV_SYNCED_PHOTOS)
            it.remove(Keys.WEBDAV_SYNCED_PHOTOS_URL)
        } else {
            it[Keys.WEBDAV_SYNCED_PHOTOS] = refs
            it[Keys.WEBDAV_SYNCED_PHOTOS_URL] = ownerUrl
        }
    }
}

internal val PreferencesStore.lastSyncAtImpl: Flow<String?>
    get() = dataStore.data.map { it[Keys.LAST_SYNC_AT] }

internal suspend fun PreferencesStore.setLastSyncAtImpl(iso: String?) {
    dataStore.edit {
        if (iso.isNullOrBlank()) it.remove(Keys.LAST_SYNC_AT)
        else it[Keys.LAST_SYNC_AT] = iso
    }
}

internal val PreferencesStore.lastSyncEtagImpl: Flow<String?>
    get() = dataStore.data.map { it[Keys.LAST_SYNC_ETAG] }

internal suspend fun PreferencesStore.setLastSyncEtagImpl(etag: String?) {
    dataStore.edit {
        if (etag.isNullOrBlank()) it.remove(Keys.LAST_SYNC_ETAG)
        else it[Keys.LAST_SYNC_ETAG] = etag
    }
}

internal val PreferencesStore.localBackupTreeUriImpl: Flow<String>
    get() = dataStore.data.map { it[Keys.LOCAL_BACKUP_TREE_URI].orEmpty() }

internal val PreferencesStore.localBackupFolderNameImpl: Flow<String>
    get() = dataStore.data.map { it[Keys.LOCAL_BACKUP_FOLDER_NAME].orEmpty() }

internal suspend fun PreferencesStore.setLocalBackupFolderImpl(treeUri: String, folderName: String) {
    dataStore.edit {
        if (treeUri.isBlank()) {
            it.remove(Keys.LOCAL_BACKUP_TREE_URI)
            it.remove(Keys.LOCAL_BACKUP_FOLDER_NAME)
        } else {
            it[Keys.LOCAL_BACKUP_TREE_URI] = treeUri
            it[Keys.LOCAL_BACKUP_FOLDER_NAME] = folderName
        }
    }
}

internal val PreferencesStore.localBackupEnabledImpl: Flow<Boolean>
    get() = dataStore.data.map { it[Keys.LOCAL_BACKUP_ENABLED] ?: false }

internal suspend fun PreferencesStore.setLocalBackupEnabledImpl(enabled: Boolean) {
    dataStore.edit { it[Keys.LOCAL_BACKUP_ENABLED] = enabled }
}

internal val PreferencesStore.localBackupAutoEnabledImpl: Flow<Boolean>
    get() = dataStore.data.map { it[Keys.LOCAL_BACKUP_AUTO_ENABLED] ?: false }

internal suspend fun PreferencesStore.setLocalBackupAutoEnabledImpl(enabled: Boolean) {
    dataStore.edit { it[Keys.LOCAL_BACKUP_AUTO_ENABLED] = enabled }
}

internal val PreferencesStore.localBackupAutoDayImpl: Flow<String?>
    get() = dataStore.data.map { it[Keys.LOCAL_BACKUP_AUTO_DAY] }

internal suspend fun PreferencesStore.setLocalBackupAutoDayImpl(day: String?) {
    dataStore.edit {
        if (day.isNullOrBlank()) it.remove(Keys.LOCAL_BACKUP_AUTO_DAY)
        else it[Keys.LOCAL_BACKUP_AUTO_DAY] = day
    }
}

internal val PreferencesStore.lastLocalBackupAtImpl: Flow<String?>
    get() = dataStore.data.map { it[Keys.LAST_LOCAL_BACKUP_AT] }

internal suspend fun PreferencesStore.setLastLocalBackupAtImpl(iso: String?) {
    dataStore.edit {
        if (iso.isNullOrBlank()) it.remove(Keys.LAST_LOCAL_BACKUP_AT)
        else it[Keys.LAST_LOCAL_BACKUP_AT] = iso
    }
}

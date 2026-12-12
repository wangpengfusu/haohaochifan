package app.chompass.sync

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Codeberg #117 (export half): writes the raw user preferences to a
 * user-picked SAF document as versioned JSON. Export-only by design — there
 * is no restore path; the file documents a setup and can be diffed/inspected.
 *
 * Secrets never leave the device: any key whose name mentions a credential
 * fragment (key, token, secret, password) is excluded regardless of value,
 * so AI API keys and legacy pref keys cannot surface in an export even
 * though runtime keys live in the KeyStore.
 */
object SettingsExportFile {
    const val SUGGESTED_FILE_NAME = "好好吃饭-settings.json"
    private const val MIME_JSON = "application/json"

    /** Raw preferences split by stored value type for the export buckets. */
    data class Buckets(
        val strings: Map<String, String>,
        val booleans: Map<String, Boolean>,
        val ints: Map<String, Long>,
        val floats: Map<String, Double>,
    )

    fun isExcluded(keyName: String): Boolean = SettingsDocument.isExcluded(keyName)

    /**
     * Splits [prefs] into the four typed buckets keyed by preference name,
     * dropping excluded names. Typed sets and serialized blobs (lists, JSON
     * strings) are not representable as simple settings and stay out — only
     * scalars export.
     */
    fun split(prefs: Map<Preferences.Key<*>, Any?>): Buckets {
        val strings = LinkedHashMap<String, String>()
        val booleans = LinkedHashMap<String, Boolean>()
        val ints = LinkedHashMap<String, Long>()
        val floats = LinkedHashMap<String, Double>()
        for ((key, value) in prefs) {
            if (isExcluded(key.name)) continue
            when (value) {
                is String -> strings[key.name] = value
                is Boolean -> booleans[key.name] = value
                is Int -> ints[key.name] = value.toLong()
                is Long -> ints[key.name] = value
                is Float -> floats[key.name] = value.toDouble()
                is Double -> floats[key.name] = value
                else -> Unit
            }
        }
        return Buckets(strings, booleans, ints, floats)
    }

    fun buildSettingsExportJson(
        strings: Map<String, String>,
        booleans: Map<String, Boolean>,
        ints: Map<String, Long>,
        floats: Map<String, Double>,
        exportedAt: String,
    ): String = SettingsDocument.buildSettingsExportJson(strings, booleans, ints, floats, exportedAt)

    /**
     * Writes [json] to the SAF document at [uri] and reads it back to prove
     * the bytes landed, mirroring [LocalBackupFile]'s verify-after-write.
     */
    suspend fun write(context: Context, uri: Uri, json: String) = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        resolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(json.toByteArray(Charsets.UTF_8))
            out.flush()
        } ?: error("Could not open the export file")
        val written = resolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        check(written == json) { "Settings export verification failed" }
        Unit
    }
}

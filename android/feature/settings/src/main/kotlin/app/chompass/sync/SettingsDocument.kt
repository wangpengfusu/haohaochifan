package app.chompass.sync

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

object SettingsDocument {
    /** Case-insensitive name fragments that keep a preference out of exports. */
    private val EXCLUDED_NAME_FRAGMENTS = listOf("key", "token", "secret", "password")

    fun isExcluded(keyName: String): Boolean =
        EXCLUDED_NAME_FRAGMENTS.any { keyName.contains(it, ignoreCase = true) }

    /**
     * Builds `{"version":1,"exportedAt":…,"strings":{…},"booleans":{…},
     * "ints":{…},"floats":{…}}` with keys sorted inside every bucket for
     * stable, diff-friendly output.
     */
    fun buildSettingsExportJson(
        strings: Map<String, String>,
        booleans: Map<String, Boolean>,
        ints: Map<String, Long>,
        floats: Map<String, Double>,
        exportedAt: String,
    ): String {
        fun bucket(map: Map<String, Any?>): JsonObject = buildJsonObject {
            for (name in map.keys.sorted()) {
                put(
                    name,
                    when (val value = map.getValue(name)) {
                        is String -> JsonPrimitive(value)
                        is Boolean -> JsonPrimitive(value)
                        is Number -> JsonPrimitive(value)
                        else -> error("Unsupported settings export value for $name")
                    },
                )
            }
        }
        return buildJsonObject {
            put("version", JsonPrimitive(1))
            put("exportedAt", JsonPrimitive(exportedAt))
            put("strings", bucket(strings))
            put("booleans", bucket(booleans))
            put("ints", bucket(ints))
            put("floats", bucket(floats))
        }.toString()
    }
}

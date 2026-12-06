package app.chompass.services.externalhealth

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.UUID
import okhttp3.HttpUrl.Companion.toHttpUrl

@Serializable
data class ExternalHealthRecord(
    val id: String,
    val device_id: String,
    val source: String,
    val type: String,
    val value: Double,
    val unit: String,
    val measured_at: String,
    val end_at: String,
) {
    fun localId(): UUID = UUID.nameUUIDFromBytes("external-health-v1:$id".toByteArray(Charsets.UTF_8))
    fun instant(): Instant = Instant.parse(measured_at)
    fun validate() {
        require(id.matches(Regex("[0-9a-f]{64}"))) { "记录 ID 无效" }
        require(device_id.isNotBlank() && device_id.length <= 100 && source.isNotBlank() && source.length <= 200)
        require(!Instant.parse(end_at).isBefore(instant())) { "记录时间无效" }
        val range = when (type) {
            "weight" -> { require(unit == "kg"); 20.0..500.0 }
            "body_fat" -> { require(unit == "%"); 3.0..65.0 }
            "steps" -> { require(unit == "count" && value % 1.0 == 0.0); 0.0..200000.0 }
            "active_energy" -> { require(unit == "kcal"); 0.0..30000.0 }
            else -> error("不支持的数据类型：$type")
        }
        require(value.isFinite() && value in range) { "记录数值或单位无效" }
    }
}

@Serializable
data class ExternalHealthPage(
    val schema_version: Int,
    val server_id: String,
    val cursor: Long,
    val has_more: Boolean,
    val records: List<ExternalHealthRecord>,
)

@Serializable
data class ExternalHealthState(
    val address: String = "",
    val allowLanHttp: Boolean = false,
    val cursor: Long = 0,
    val serverId: String = "",
    val lastSync: String = "",
    val records: List<ExternalHealthRecord> = emptyList(),
) {
    fun forConnection(normalized: String, allowHttp: Boolean): ExternalHealthState =
        if (address == normalized) copy(allowLanHttp = allowHttp)
        else ExternalHealthState(address = normalized, allowLanHttp = allowHttp)
}

object ExternalHealthCodec {
    val json = Json { ignoreUnknownKeys = false; encodeDefaults = true }
    fun decodePage(text: String, cursor: Long): ExternalHealthPage {
        val page = json.decodeFromString<ExternalHealthPage>(text)
        require(page.schema_version == 1 && page.server_id.isNotBlank()) { "服务协议版本不匹配" }
        require(page.cursor >= cursor && page.records.size <= 500) { "服务返回的游标无效" }
        require(!page.has_more || (page.cursor > cursor && page.records.isNotEmpty())) { "服务分页未前进" }
        page.records.forEach { it.validate() }
        require(page.records.map { it.id }.distinct().size == page.records.size) { "服务返回重复 ID" }
        return page
    }

    fun address(raw: String, allowLanHttp: Boolean): String {
        val url = raw.trim().toHttpUrl()
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null && url.encodedPath == "/") {
            "只填写服务根地址，例如 http://192.168.1.20:8765"
        }
        if (url.scheme == "http") {
            // No DNS resolution: cleartext is limited to literal RFC1918/loopback IPv4.
            val parts = url.host.split('.').map { it.toIntOrNull() ?: -1 }
            val privateIp = parts.size == 4 && parts.all { it in 0..255 } &&
                (parts[0] == 10 || parts[0] == 127 ||
                    (parts[0] == 192 && parts[1] == 168) || (parts[0] == 172 && parts[1] in 16..31))
            require(allowLanHttp && privateIp) { "HTTP 仅支持明确允许的局域网 IPv4 地址" }
        }
        return url.toString().trimEnd('/')
    }
}

package app.chompass.services.externalhealth

import android.content.Context
import android.util.AtomicFile
import app.chompass.data.BodyFatRepository
import app.chompass.data.KeyStore
import app.chompass.data.WeightRepository
import app.chompass.models.BodyFatEntry
import app.chompass.models.WeightEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** Manual, read-only bridge import; never echoes imported measurements to Health Connect. */
@OptIn(ExperimentalSerializationApi::class)
class ExternalHealthSync(
    context: Context,
    private val keys: KeyStore,
    private val weights: WeightRepository,
    private val bodyFats: BodyFatRepository,
) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "external-health-v1.json"))
    private val mutex = Mutex()
    var loadError: String? = null
        private set
    private val mutable = MutableStateFlow(readState())
    val state = mutable.asStateFlow()
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()

    fun savedKey(): String {
        val address = mutable.value.address
        if (address.isEmpty()) return ""
        val stored = keys.load("external_health_read_token") ?: return ""
        // Previous installations kept the token alone for the saved address.
        if ('\n' !in stored) return stored
        return if (stored.substringBefore('\n') == address) stored.substringAfter('\n') else ""
    }

    private fun readState(): ExternalHealthState = try {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) ExternalHealthState()
        else file.openRead().use { ExternalHealthCodec.json.decodeFromStream<ExternalHealthState>(it) }
    } catch (e: Exception) {
        loadError = "外部缓存无法读取。请先断开并清除外部缓存，再重新连接；身体记录不受影响。"
        ExternalHealthState()
    }

    private fun persist(value: ExternalHealthState) {
        val stream = file.startWrite()
        try {
            ExternalHealthCodec.json.encodeToStream(value, stream)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        mutable.value = value
    }

    suspend fun save(address: String, token: String, allowHttp: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(loadError == null) { loadError.orEmpty() }
            val normalized = ExternalHealthCodec.address(address, allowHttp)
            require(token.trim().matches(Regex("[A-Za-z0-9_-]{32,128}"))) { "请粘贴 keys.json 中完整的 read 密钥" }
            check(keys.saveConfirmed("external_health_read_token", "$normalized\n${token.trim()}")) {
                "读取密钥保存失败，请重试"
            }
            persist(mutable.value.forConnection(normalized, allowHttp))
        }
    }

    suspend fun resetCursor() = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(loadError == null) { loadError.orEmpty() }
            val old = mutable.value
            persist(ExternalHealthState(address = old.address, allowLanHttp = old.allowLanHttp))
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        mutex.withLock {
            keys.delete("external_health_read_token")
            // Preserve measurements already imported to the body repositories.
            persist(ExternalHealthState())
            loadError = null
        }
    }

    suspend fun sync(): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(loadError == null) { loadError.orEmpty() }
            var received = 0
            do {
                coroutineContext.ensureActive()
                val old = mutable.value
                val base = ExternalHealthCodec.address(old.address, old.allowLanHttp)
                val token = savedKey()
                require(token.isNotBlank()) { "请先保存连接设置" }
                val request = Request.Builder().url("$base/api/health/changes?cursor=${old.cursor}")
                    .header("Authorization", "Bearer $token").build()
                val page = client.newCall(request).execute().use { response ->
                    check(response.isSuccessful) {
                        when (response.code) {
                            401 -> "读取密钥不正确，请使用 read 密钥"
                            400 -> "游标无效，服务数据可能已重建，请重置读取进度"
                            else -> "接收服务返回 HTTP ${response.code}"
                        }
                    }
                    val body = checkNotNull(response.body) { "接收服务返回空内容" }
                    val output = java.io.ByteArrayOutputStream()
                    val input = body.byteStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        check(output.size() + count <= 2 * 1024 * 1024) { "服务响应过大" }
                        output.write(buffer, 0, count)
                    }
                    ExternalHealthCodec.decodePage(output.toString("UTF-8"), old.cursor)
                }
                check(old.serverId.isEmpty() || old.serverId == page.server_id) {
                    "接收服务已更换，请重置读取进度后同步"
                }
                coroutineContext.ensureActive()
                weights.importFromFile(page.records.filter { it.type == "weight" }.map {
                    WeightEntry(id = it.localId(), date = it.instant(), weightKg = it.value)
                })
                bodyFats.importFromFile(page.records.filter { it.type == "body_fat" }.map {
                    BodyFatEntry(id = it.localId(), date = it.instant(), bodyFatFraction = it.value / 100.0)
                })
                val merged = old.records.associateByTo(linkedMapOf()) { it.id }
                page.records.forEach { merged[it.id] = it }
                // Cursor advances only after repositories AND provenance cache are persisted.
                persist(old.copy(cursor = page.cursor, serverId = page.server_id,
                    records = merged.values.sortedBy { it.measured_at }, lastSync = Instant.now().toString()))
                received += page.records.size
            } while (page.has_more)
            received
        }
    }
}

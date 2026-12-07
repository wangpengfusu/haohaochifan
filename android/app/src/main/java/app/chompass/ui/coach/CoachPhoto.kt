package app.chompass.ui.coach

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.chompass.services.decodeSampledBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.ByteArrayOutputStream

/** Bounded streaming works on every supported Android API level. */
internal fun readCoachPhoto(input: InputStream, maxBytes: Int = 20 * 1024 * 1024): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        require(out.size() + count <= maxBytes) { "图片太大" }
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}

/** Owned by the screen ViewModel, so changing tabs or rotating keeps the draft. Never persisted to disk. */
internal class CoachComposerDraft {
    var text by mutableStateOf("")
    var image by mutableStateOf<ByteArray?>(null)
    var thumbnail by mutableStateOf<ByteArray?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    fun removeImage() { image = null; thumbnail = null; error = null }
    fun sent() { text = ""; removeImage() }
    fun load(scope: CoroutineScope, read: () -> ByteArray) {
        if (loading) return
        loading = true
        error = null
        scope.launch {
            try {
                val prepared = withContext(Dispatchers.IO) {
                    val bytes = read()
                    require(bytes.size <= 20 * 1024 * 1024)
                    val photo = resizedCoachJpeg(bytes, 1600, 78) ?: error("Invalid image")
                    photo to (resizedCoachJpeg(photo, 700, 68) ?: photo)
                }
                image = prepared.first
                thumbnail = prepared.second
            } catch (e: Exception) {
                ensureActive()
                error = "图片读取失败，请换一张或重新选择（最大 20 MB）。"
            } finally { loading = false }
        }
    }
}

private fun resizedCoachJpeg(bytes: ByteArray, maxDimension: Int, quality: Int): ByteArray? {
    val bitmap = decodeSampledBitmap(bytes, maxDimension) ?: return null
    return try {
        ByteArrayOutputStream().use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out))
            out.toByteArray()
        }
    } finally { bitmap.recycle() }
}

package app.chompass.ui.coach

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

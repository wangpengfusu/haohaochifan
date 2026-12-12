package app.chompass.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class WebDavPutModeTest {
    @Test
    fun createOnlyWhenNotFound() {
        assertEquals(WebDavPutMode.CreateOnly, webDavPutMode(etag = null, notFound = true))
        assertEquals(WebDavPutMode.CreateOnly, webDavPutMode(etag = "\"x\"", notFound = true))
    }

    @Test
    fun existingDocumentRequiresStrongValidator() {
        listOf(null, "  ", "*", "abc", "W/\"abc\"", "w/\"abc\"", "\"a\", \"b\"").forEach {
            assertNull(webDavPutMode(it, notFound = false))
        }
    }

    @Test
    fun ifMatchWhenEtagPresent() {
        val mode = webDavPutMode(etag = "\"abc\"", notFound = false)
        assertTrue(mode is WebDavPutMode.IfMatch)
        assertEquals("\"abc\"", (mode as WebDavPutMode.IfMatch).etag)
    }
}

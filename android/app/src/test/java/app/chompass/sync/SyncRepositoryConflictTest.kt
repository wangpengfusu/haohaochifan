package app.chompass.sync

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.edit
import app.chompass.data.KeyStore
import app.chompass.data.PreferencesStore
import app.chompass.data.SyncRevision
import app.chompass.parity.ParityFixtures
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import java.util.UUID
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class SyncRepositoryConflictTest {
    @Test fun localWritesTrackRevisionsWithoutWebDavConfiguration() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = PreferencesStore(context)
        prefs.dataStore.edit { it.clear() }
        val keys = KeyStore(context, context.getSharedPreferences("synthetic-local-sync", Context.MODE_PRIVATE))
        val repo = SyncRepository(prefs, keys, WebDavClient(), context)
        val ids = List(20) { UUID.randomUUID() }
        ids.map { id -> async { repo.touch(id, "food") } }.awaitAll()
        assertEquals(20, prefs.syncRevisions.first().size)
        repo.tombstone(ids.first(), "food")
        assertNotNull(prefs.syncRevisions.first().getValue(ids.first().toString()).deletedAt)
        assertEquals(21L, prefs.syncEpoch.first())
        assertEquals("local_changes", prefs.syncPendingReason.first())
        val earlier = mapOf(ids[1].toString() to SyncRevision("2025-01-01T00:00:00Z", "2025-01-01T00:00:00Z"))
        prefs.clearAll(earlier)
        assertEquals(20, prefs.syncRevisions.first().size)
        assertTrue(prefs.syncRevisions.first().values.all { it.deletedAt != null })
        assertTrue(prefs.syncRevisions.first().getValue(ids[1].toString()).updatedAt > "2025-01-01T00:00:00Z")
        assertEquals(22L, prefs.syncEpoch.first())
        assertEquals("local_changes", prefs.syncPendingReason.first())
    }

    @Test fun conflictReloadsFreshValidatorsAndRemainsPendingAfterThreeAttempts() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = PreferencesStore(context)
        prefs.dataStore.edit { it.clear() }
        val keys = KeyStore(context, context.getSharedPreferences("synthetic-sync", Context.MODE_PRIVATE))
        keys.setWebDavPassword("fixture")
        prefs.setWebDavUrl("https://dav.invalid/doc")
        prefs.setWebDavUsername("fixture")
        var remote = ParityFixtures.readText("sync-sample.json")
        val conditions = mutableListOf<String?>()
        var reads = 0
        var validator: String? = null
        var conflict = true
        var editDuringPut = false
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val get = request.method == "GET"
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
            if (get) {
                val tag = validator ?: "\"" + (++reads) + "\""
                response.code(200).header("ETag", tag).body(remote.toResponseBody())
            } else {
                conditions += request.header("If-Match")
                assertNull(request.header("If-None-Match"))
                if (editDuringPut) runBlocking {
                    prefs.updateSyncRevisions { it["during"] = SyncRevision("2026-12-12T00:00:00Z") }
                }
                response.code(if (conflict) 412 else 201).body("".toResponseBody())
            }.build()
        }.build()
        val repo = SyncRepository(prefs, keys, WebDavClient(http), context)
        assertTrue(repo.syncNow() is SyncRepository.SyncResult.Failed)
        assertEquals(listOf("\"1\"", "\"2\"", "\"3\""), conditions)
        assertEquals("conflict", prefs.syncPendingReason.first())
        assertNull(prefs.lastSyncAt.first())

        validator = "W/\"weak\""
        assertTrue(repo.syncNow() is SyncRepository.SyncResult.Failed)
        assertEquals(3, conditions.size)
        assertEquals("weak_or_invalid_etag", prefs.syncPendingReason.first())

        validator = "\"strong\""
        conflict = false
        editDuringPut = true
        assertTrue(repo.syncNow() is SyncRepository.SyncResult.Failed)
        assertEquals("local_changes", prefs.syncPendingReason.first())
        assertNull(prefs.lastSyncAt.first())

        editDuringPut = false
        assertTrue(repo.syncNow() is SyncRepository.SyncResult.Success)
        assertNull(prefs.syncPendingReason.first())
        assertNotNull(prefs.lastSyncAt.first())

        repo.touch(UUID.randomUUID(), "food")
        assertEquals("local_changes", prefs.syncPendingReason.first())
        remote = "invalid"
        assertTrue(repo.syncNow() is SyncRepository.SyncResult.Failed)
        assertEquals("invalid_document", prefs.syncPendingReason.first())
    }
}


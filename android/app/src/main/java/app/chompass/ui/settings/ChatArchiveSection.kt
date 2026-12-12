package app.chompass.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.chompass.R
import app.chompass.data.ChatArchive
import app.chompass.data.ChatChanged
import app.chompass.data.ChatRepository
import app.chompass.data.ChatRestore
import app.chompass.data.PlanArchive
import app.chompass.data.PlanConflict
import app.chompass.data.PlanRestore
import app.chompass.data.PreferencesStore
import java.io.InputStream
import java.io.OutputStream
import app.chompass.ui.components.ChompassDialog
import app.chompass.ui.components.ChompassDialogActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ChatArchiveSection(repository: ChatRepository) {
    ArchiveSection<ChatArchive, ChatRestore>(
        name = "Luli-chat.json",
        title = R.string.chat_archive_title,
        contents = R.string.chat_archive_contents,
        restoreLabel = R.string.chat_archive_restore,
        exported = R.string.chat_archive_exported,
        restored = R.string.chat_archive_restored,
        exportSnapshot = repository::exportSnapshot,
        write = ChatArchive::writeTo,
        read = { ChatArchive.readFrom(it) },
        previewRestore = { repository.previewRestore(it) },
        confirm = { stringResource(R.string.chat_archive_confirm, it.archive.records.size) },
        apply = repository::confirmRestore,
    )
}

@Composable
internal fun PlanArchiveSection(prefs: PreferencesStore) {
    ArchiveSection<PlanArchive, PlanRestore>(
        name = "Luli-plans.json",
        title = R.string.plan_archive_title,
        contents = R.string.plan_archive_contents,
        restoreLabel = R.string.plan_archive_restore,
        exported = R.string.plan_archive_exported,
        restored = R.string.plan_archive_restored,
        exportSnapshot = prefs.plans::export,
        write = PlanArchive::writeTo,
        read = { PlanArchive.readFrom(it, prefs.json) },
        previewRestore = prefs.plans::preview,
        confirm = { stringResource(R.string.plan_archive_confirm, it.archive.snapshot.versions.size) },
        apply = prefs.plans::restore,
    )
}

@Composable
private fun <Archive : Any, Preview : Any> ArchiveSection(
    name: String,
    title: Int,
    contents: Int,
    restoreLabel: Int,
    exported: Int,
    restored: Int,
    exportSnapshot: suspend () -> Archive,
    write: (Archive, OutputStream) -> Unit,
    read: (InputStream) -> Archive,
    previewRestore: suspend (Archive) -> Preview,
    confirm: @Composable (Preview) -> String,
    apply: suspend (Preview) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Int?>(null) }
    var preview by remember { mutableStateOf<Preview?>(null) }

    fun perform(action: suspend () -> Int?) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try {
                status = action()
            } catch (_: PlanConflict) {
                status = R.string.plan_archive_changed
            } catch (_: ChatChanged) {
                status = R.string.chat_archive_changed
            } catch (_: Exception) {
                ensureActive()
                status = R.string.chat_archive_failed
            } finally {
                busy = false
            }
        }
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) perform {
            withContext(Dispatchers.IO) {
                val archive = exportSnapshot()
                val resolver = context.contentResolver
                checkNotNull(resolver.openOutputStream(uri, "wt")).use { write(archive, it) }
                val input = checkNotNull(resolver.openInputStream(uri))
                check(input.use(read) == archive)
            }
            exported
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform {
            preview = withContext(Dispatchers.IO) {
                val stream = checkNotNull(context.contentResolver.openInputStream(uri))
                previewRestore(stream.use(read))
            }
            null
        }
    }

    SectionCard(title = stringResource(title)) {
        if (busy) {
            LinearProgressIndicator()
        } else {
            SettingRow(stringResource(R.string.export_action), "JSON") {
                export.launch(name)
            }
            SettingRow(stringResource(restoreLabel), "JSON") {
                restore.launch(arrayOf("application/json", "text/plain"))
            }
        }
        SettingFootnote(stringResource(status ?: contents))
    }

    preview?.let { plan ->
        ChompassDialog(onDismissRequest = { preview = null }) {
            Text(confirm(plan))
            ChompassDialogActions(
                primaryText = stringResource(restoreLabel),
                onPrimary = {
                    preview = null
                    perform {
                        apply(plan)
                        restored
                    }
                },
                dismissText = stringResource(R.string.action_cancel),
                onDismiss = { preview = null },
                destructive = true,
            )
        }
    }
}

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
import app.chompass.ui.components.ChompassDialog
import app.chompass.ui.components.ChompassDialogActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ChatArchiveSection(repository: ChatRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Int?>(null) }
    var preview by remember { mutableStateOf<ChatRestore?>(null) }

    fun perform(action: suspend () -> Int?) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try {
                status = action()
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
                val archive = repository.exportSnapshot()
                val resolver = context.contentResolver
                checkNotNull(resolver.openOutputStream(uri, "wt")).use { archive.writeTo(it) }
                val input = checkNotNull(resolver.openInputStream(uri))
                check(input.use { ChatArchive.readFrom(it) } == archive)
            }
            R.string.chat_archive_exported
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform {
            preview = withContext(Dispatchers.IO) {
                val stream = checkNotNull(context.contentResolver.openInputStream(uri))
                repository.previewRestore(stream.use { ChatArchive.readFrom(it) })
            }
            null
        }
    }

    SectionCard(title = stringResource(R.string.chat_archive_title)) {
        if (busy) {
            LinearProgressIndicator()
        } else {
            SettingRow(stringResource(R.string.export_action), "JSON") {
                export.launch("Luli-chat.json")
            }
            SettingRow(stringResource(R.string.chat_archive_restore), "JSON") {
                restore.launch(arrayOf("application/json", "text/plain"))
            }
        }
        SettingFootnote(stringResource(status ?: R.string.chat_archive_contents))
    }

    preview?.let { plan ->
        ChompassDialog(onDismissRequest = { preview = null }) {
            Text(stringResource(R.string.chat_archive_confirm, plan.archive.records.size))
            ChompassDialogActions(
                primaryText = stringResource(R.string.chat_archive_restore),
                onPrimary = {
                    preview = null
                    perform {
                        repository.confirmRestore(plan)
                        R.string.chat_archive_restored
                    }
                },
                dismissText = stringResource(R.string.action_cancel),
                onDismiss = { preview = null },
                destructive = true,
            )
        }
    }
}

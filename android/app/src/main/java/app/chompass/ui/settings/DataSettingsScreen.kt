package app.chompass.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import app.chompass.AppContainer
import app.chompass.R
import app.chompass.ui.components.ChompassDialog
import app.chompass.ui.components.ChompassDialogActions
import app.chompass.ui.navigation.ChompassRoutes
import app.chompass.models.LocaleFormat
import app.chompass.sync.SettingsExportFile
import java.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DataSettingsScreen(
    container: AppContainer,
    nav: NavHostController,
    onBack: () -> Unit,
) {
    val vm: SettingsViewModel = rememberSettingsViewModel(container, nav)
    val ui by vm.ui.collectAsState()
    val profile = ui.profile

    var showDeleteDialog by remember { mutableStateOf(false) }
    var showClearFoodDialog by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }
    var showBodyMetricsExportSheet by remember { mutableStateOf(false) }
    var importDiaryMessage by remember { mutableStateOf<String?>(null) }
    var importBodyMetricsMessage by remember { mutableStateOf<String?>(null) }
    var settingsExportMessage by remember { mutableStateOf<String?>(null) }
    var lastSyncAt by remember { mutableStateOf<String?>(null) }
    val activityContext = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        lastSyncAt = container.prefs.lastSyncAt.first()
    }

    val files = remember(container, activityContext) { DataFileActions(container, activityContext) }
    val importDiaryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                importDiaryMessage = files.importDiary(uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Exception) {
                importDiaryMessage = activityContext.getString(
                    R.string.import_diary_failed,
                    t.localizedMessage ?: activityContext.getString(R.string.error_unknown)
                )
            }
        }
    }

    val importBodyMetricsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                importBodyMetricsMessage = files.importBodyMetrics(uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Exception) {
                importBodyMetricsMessage = activityContext.getString(
                    R.string.import_diary_failed,
                    t.localizedMessage ?: activityContext.getString(R.string.error_unknown)
                )
            }
        }
    }

    // Codeberg #117: export the raw preferences to a user-picked JSON document.
    val exportSettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                settingsExportMessage = files.exportSettings(uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Exception) {
                settingsExportMessage = activityContext.getString(
                    R.string.export_settings_failed,
                    t.localizedMessage ?: activityContext.getString(R.string.error_unknown)
                )
            }
        }
    }

    SettingsSubScreen(
        title = stringResource(R.string.settings_group_data),
        onBack = onBack,
    ) {
        SettingsDataTransferSection(
            onOpenFoodLibrary = { nav.navigate(ChompassRoutes.SETTINGS_FOOD_LIBRARY) },
            onShowExportDiary = { showExportSheet = true },
            onShowExportBodyMetrics = { showBodyMetricsExportSheet = true },
            onImportDiary = { importDiaryLauncher.launch(arrayOf("application/json", "text/plain", "application/zip")) },
            onImportBodyMetrics = {
                importBodyMetricsLauncher.launch(
                    arrayOf(
                        "application/json", "text/csv", "text/comma-separated-values",
                        "text/plain", "application/octet-stream"
                    )
                )
            },
            onShowClearFoodDialog = { showClearFoodDialog = true },
            onShowDeleteDialog = { showDeleteDialog = true },
            onOpenSync = { nav.navigate(ChompassRoutes.syncRoute("data")) },
            syncSummary = lastSyncAt?.let { raw ->
                val formatted = runCatching {
                    LocaleFormat.mediumDateTimeZoned().format(Instant.parse(raw))
                }.getOrNull() ?: raw
                activityContext.getString(R.string.settings_last_sync, formatted)
            },
        )

        ChatArchiveSection(container.chatRepository)
        MemoryArchiveSection(container.coachMemoryRepository)
        CoachDiagnosticsSection(container.prefs)
        PlanArchiveSection(container.prefs)
        DiaryArchiveSection(container.prefs)

        // Codeberg #117: document a setup as JSON — export-only, no restore path.
        SectionCard(title = stringResource(R.string.export_settings_section)) {
            SettingRow(
                stringResource(R.string.export_settings_row),
                stringResource(R.string.export_settings_summary),
            ) { exportSettingsLauncher.launch(SettingsExportFile.SUGGESTED_FILE_NAME) }
        }
    }

    if (showExportSheet) {
        ExportDiarySheet(
            container = container,
            profile = profile,
            onDismiss = { showExportSheet = false },
        )
    }
    if (showBodyMetricsExportSheet) {
        ExportBodyMetricsSheet(
            container = container,
            onDismiss = { showBodyMetricsExportSheet = false },
        )
    }

    if (showClearFoodDialog) {
        ChompassDialog(onDismissRequest = { showClearFoodDialog = false }) {
            Text(stringResource(R.string.settings_clear_food_title), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                stringResource(R.string.settings_clear_food_message),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ChompassDialogActions(
                primaryText = stringResource(R.string.action_clear),
                onPrimary = {
                    vm.clearFoodLog()
                    showClearFoodDialog = false
                },
                dismissText = stringResource(R.string.action_cancel),
                onDismiss = { showClearFoodDialog = false },
                destructive = true
            )
        }
    }

    if (showDeleteDialog) {
        val context = LocalContext.current
        ChompassDialog(onDismissRequest = { showDeleteDialog = false }) {
            Text(stringResource(R.string.settings_delete_all_title), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                stringResource(R.string.settings_delete_all_message),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ChompassDialogActions(
                primaryText = stringResource(R.string.action_delete),
                onPrimary = {
                    vm.deleteAllData {
                        showDeleteDialog = false
                        (context as? android.app.Activity)?.recreate()
                    }
                },
                dismissText = stringResource(R.string.action_cancel),
                onDismiss = { showDeleteDialog = false },
                destructive = true
            )
        }
    }

    importDiaryMessage?.let { msg ->
        ChompassDialog(onDismissRequest = { importDiaryMessage = null }) {
            Text(stringResource(R.string.import_diary_title), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(msg, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChompassDialogActions(
                primaryText = stringResource(R.string.action_ok),
                onPrimary = { importDiaryMessage = null }
            )
        }
    }

    importBodyMetricsMessage?.let { msg ->
        ChompassDialog(onDismissRequest = { importBodyMetricsMessage = null }) {
            Text(stringResource(R.string.import_body_metrics_title), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(msg, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChompassDialogActions(
                primaryText = stringResource(R.string.action_ok),
                onPrimary = { importBodyMetricsMessage = null }
            )
        }
    }

    settingsExportMessage?.let { msg ->
        ChompassDialog(onDismissRequest = { settingsExportMessage = null }) {
            Text(stringResource(R.string.export_settings_row), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(msg, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChompassDialogActions(
                primaryText = stringResource(R.string.action_ok),
                onPrimary = { settingsExportMessage = null }
            )
        }
    }
}

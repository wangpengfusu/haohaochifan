package app.chompass.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.chompass.R

/**
 * AI provider wiring: which service, model, key and endpoint are used.
 * Entry-flow behavior (serving sizes, photo note, constituents) lives in
 * Food & Entry — linked from the AI screen footer.
 */
@Composable
internal fun SettingsAiSection(
    ui: SettingsUiState,
    vm: SettingsViewModel,
    onOpenSheet: (SettingsSheet) -> Unit,
) {
    SectionCard(title = "阿里云百炼") {
        ToggleRow(stringResource(R.string.settings_ai_features_master), ui.aiFeaturesEnabled,
            icon = Icons.Outlined.SmartToy, onChange = { vm.setAiFeaturesEnabled(it) })
        SettingFootnote("使用北京地域的百炼 API Key。照片、饮食描述和教练对话通过百炼处理。")
        HorizontalDivider()
        SettingRow(stringResource(R.string.settings_ai_model), ui.activeModel,
            icon = Icons.Outlined.Tune) { onOpenSheet(SettingsSheet.AI_MODEL) }
        SettingRow(stringResource(R.string.settings_api_key),
            ui.apiKeyMasked.ifEmpty { stringResource(R.string.settings_not_set) },
            icon = Icons.Outlined.Key) { onOpenSheet(SettingsSheet.API_KEY) }
        SettingRow(stringResource(R.string.settings_ai_read_timeout), "${ui.aiReadTimeoutSeconds} s",
            icon = Icons.Outlined.Speed) { onOpenSheet(SettingsSheet.AI_READ_TIMEOUT) }
    }
}

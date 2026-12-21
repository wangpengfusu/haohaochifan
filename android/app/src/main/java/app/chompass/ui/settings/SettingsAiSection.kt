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
        SettingFootnote(stringResource(R.string.bailian_data_usage))
        HorizontalDivider()
        ToggleRow(stringResource(R.string.food_companion_title), ui.foodCompanionEnabled,
            icon = Icons.Outlined.SmartToy, onChange = { vm.setFoodCompanionEnabled(it) })
        SettingFootnote(stringResource(R.string.food_companion_hint))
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

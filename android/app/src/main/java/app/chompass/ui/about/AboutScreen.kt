package app.chompass.ui.about

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import app.chompass.R
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import app.chompass.AppContainer
import app.chompass.services.update.AndroidUpdateChecker
import app.chompass.services.update.AndroidUpdateState
import app.chompass.ui.components.ChompassBrandHeader
import app.chompass.ui.settings.SettingsSubScreen
import kotlinx.coroutines.launch

private const val PROJECT_REPO = "https://github.com/wangpengfusu/haohaochifan"
private const val UPSTREAM_REPO = "https://codeberg.org/fitguy/chompass"
private const val PRIVACY_URL = "https://github.com/wangpengfusu/haohaochifan/blob/main/docs/PRIVACY.md"
private const val ASSET_CREDITS_URL = "https://github.com/wangpengfusu/haohaochifan/blob/main/docs/ASSET_CREDITS.md"

private fun open(context: Context, url: String) =
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

/** Version / update check / share. */
@Composable
fun AboutSettingsScreen(
    container: AppContainer,
    nav: NavHostController,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val shareText = stringResource(R.string.about_share_message)
    val shareChooser = stringResource(R.string.about_share_chooser)
    val currentVersion = remember(ctx) { AndroidUpdateChecker.currentVersion(ctx) }
    var updateState by remember { mutableStateOf<AndroidUpdateState>(AndroidUpdateState.Idle) }
    val scope = rememberCoroutineScope()

    fun refreshUpdateState() {
        scope.launch {
            updateState = AndroidUpdateState.Checking
            updateState = AndroidUpdateChecker.check(ctx, currentVersion)
        }
    }

    LaunchedEffect(currentVersion) {
        updateState = AndroidUpdateState.Checking
        updateState = AndroidUpdateChecker.check(ctx, currentVersion)
    }

    fun share() {
        ctx.startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, shareText)
            },
            shareChooser
        ))
    }

    SettingsSubScreen(
        title = stringResource(R.string.nav_about),
        onBack = onBack,
    ) {
        Column(Modifier.fillMaxWidth()) {
            ChompassBrandHeader(
                Modifier.fillMaxWidth().padding(top = 8.dp)
            )
            Hairline()
            UpdateRow(
                state = updateState,
                currentVersion = currentVersion,
                onRefresh = ::refreshUpdateState,
            )
            Hairline()
            AboutRow(Icons.Filled.SystemUpdate, stringResource(R.string.about_releases)) {
                open(ctx, AndroidUpdateChecker.RELEASES_URL)
            }
            Hairline()
            AboutRow(Icons.Filled.Share, stringResource(R.string.about_share), onClick = ::share)

            Column(
                Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    stringResource(R.string.about_made_by),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    stringResource(R.string.about_with_care),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        }
    }
}

/** Report issues, request features, and open the project or upstream source. */
@Composable
fun SupportSettingsScreen(
    container: AppContainer,
    nav: NavHostController,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    SettingsSubScreen(
        title = stringResource(R.string.settings_group_support),
        onBack = onBack,
    ) {
        Column(Modifier.fillMaxWidth()) {
            AboutRow(Icons.Filled.BugReport, stringResource(R.string.about_report_issue)) {
                open(ctx, "$PROJECT_REPO/issues/new")
            }
            Hairline()
            AboutRow(Icons.Filled.Lightbulb, stringResource(R.string.about_request_feature)) {
                open(ctx, "$PROJECT_REPO/issues/new")
            }
            Hairline()
            AboutRow(Icons.Filled.Code, stringResource(R.string.about_open_source)) { open(ctx, PROJECT_REPO) }
            Hairline()
            AboutRow(Icons.Filled.History, stringResource(R.string.about_upstream)) { open(ctx, UPSTREAM_REPO) }
        }
    }
}

/** Privacy policy and asset credits. */
@Composable
fun LegalSettingsScreen(
    container: AppContainer,
    nav: NavHostController,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    SettingsSubScreen(
        title = stringResource(R.string.settings_group_legal),
        onBack = onBack,
    ) {
        Column(Modifier.fillMaxWidth()) {
            AboutRow(Icons.Filled.Lock, stringResource(R.string.about_privacy)) { open(ctx, PRIVACY_URL) }
            Hairline()
            AboutRow(Icons.Filled.Description, stringResource(R.string.about_asset_credits)) { open(ctx, ASSET_CREDITS_URL) }
        }
    }
}

@Composable
private fun UpdateRow(
    state: AndroidUpdateState,
    currentVersion: String,
    onRefresh: () -> Unit,
) {
    val ctx = LocalContext.current
    when (state) {
        AndroidUpdateState.Checking -> AboutRow(
            icon = Icons.Filled.Sync,
            label = stringResource(R.string.about_update_checking),
            trailing = {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            },
            onClick = null
        )
        is AndroidUpdateState.Available -> AboutRow(
            icon = Icons.Filled.SystemUpdate,
            label = stringResource(if (state.preview) R.string.about_preview_available else R.string.about_update_available),
            subtitle = stringResource(R.string.about_update_details_format, state.current, state.latest),
            showDot = true,
            onClick = {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AndroidUpdateChecker.RELEASES_URL)))
            }
        )
        is AndroidUpdateState.NoRelease -> AboutRow(
            icon = Icons.Filled.Sync,
            label = stringResource(if (state.preview) R.string.about_no_preview else R.string.about_no_stable),
            subtitle = stringResource(R.string.about_version_format, state.current),
            onClick = onRefresh
        )
        is AndroidUpdateState.Failed -> AboutRow(
            icon = Icons.Filled.Sync,
            label = stringResource(R.string.about_update_failed),
            subtitle = stringResource(R.string.about_version_format, state.current),
            onClick = onRefresh
        )
        is AndroidUpdateState.UpToDate -> AboutRow(
            icon = Icons.Filled.CheckCircle,
            label = stringResource(R.string.about_up_to_date),
            trailing = {
                Text(
                    state.current,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            onClick = onRefresh
        )
        AndroidUpdateState.Idle -> AboutRow(
            icon = Icons.Filled.Sync,
            label = stringResource(R.string.about_check_updates),
            subtitle = stringResource(R.string.about_version_format, currentVersion),
            onClick = onRefresh
        )
    }
}

@Composable
private fun AboutRow(
    icon: ImageVector,
    label: String,
    subtitle: String? = null,
    /** Second muted line under [subtitle]; informational rows only. */
    note: String? = null,
    showDot: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    /** Null renders the row without a click target (no ripple, no TalkBack action). */
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            if (showDot) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!note.isNullOrBlank()) {
                Text(
                    note,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

@Composable
private fun Hairline() {
    Box(
        Modifier
            .padding(start = 54.dp)
            .fillMaxWidth()
            .height(0.5.dp)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
    )
}

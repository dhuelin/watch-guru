package dev.huelin.watchguru.ui.profile

import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.R
import dev.huelin.watchguru.analytics.CrashReporting
import dev.huelin.watchguru.ui.components.IconTile
import dev.huelin.watchguru.ui.theme.TileColors
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class CrashReportsViewModel @Inject constructor(
    private val crashReporting: CrashReporting,
) : ViewModel() {
    val enabled: StateFlow<Boolean> = crashReporting.enabled
    fun setEnabled(on: Boolean) = crashReporting.setEnabled(on)
}

/**
 * "Share crash reports" (#326): on by default, no consent needed because a
 * report holds no account and nothing watched; this is the way out. Turning it
 * off also deletes reports not yet sent.
 */
@Composable
internal fun CrashReportsRow(viewModel: CrashReportsViewModel = hiltViewModel()) {
    val enabled by viewModel.enabled.collectAsStateWithLifecycle()
    ListItem(
        headlineContent = { Text(stringResource(R.string.crash_reports_title)) },
        leadingContent = { IconTile(icon = Icons.Outlined.BugReport, tint = TileColors.grey) },
        supportingContent = { Text(stringResource(R.string.crash_reports_detail)) },
        trailingContent = {
            // The row toggles, so the switch itself takes no clicks: two
            // targets for one setting would read it twice to TalkBack.
            Switch(checked = enabled, onCheckedChange = null)
        },
        modifier = Modifier.toggleable(
            value = enabled,
            role = Role.Switch,
            onValueChange = viewModel::setEnabled,
        ),
    )
}

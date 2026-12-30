package dev.huelin.watchguru.ui.profile

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.MedicalServices
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Policy
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.StarRate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.ui.diagnostics.Diagnostics
import dev.huelin.watchguru.ui.diagnostics.sendMail
import dev.huelin.watchguru.ui.theme.TileColors
import kotlinx.coroutines.launch

/**
 * Settings → Help & feedback (#328): ways to reach support, the store page,
 * the policies, the version, and the way into Diagnostics (#323). iOS has the
 * same section (HelpSection.swift).
 */
@Composable
internal fun HelpSection(onOpenDiagnostics: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    var unlocked by remember { mutableStateOf(prefs.getBoolean(KEY_UNLOCKED, false)) }
    var taps by remember { mutableIntStateOf(0) }
    var justUnlocked by rememberSaveable { mutableStateOf(false) }
    var noMailApp by rememberSaveable { mutableStateOf(false) }
    val showsDiagnostics = Diagnostics.alwaysAvailable || unlocked

    val footer = Diagnostics.mailFooter(
        system = "Android ${Build.VERSION.RELEASE}",
        device = "${Build.MANUFACTURER} ${Build.MODEL}",
    )
    fun mail(subject: String) {
        if (!sendMail(context, subject, "\n\n$footer")) {
            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(subject, Diagnostics.SUPPORT_ADDRESS))) }
            noMailApp = true
        }
    }

    GroupHeader(stringResource(R.string.help_title))
    val question = stringResource(R.string.help_subject_question)
    val problem = stringResource(R.string.help_subject_problem)
    val idea = stringResource(R.string.help_subject_idea)
    NavRow(
        icon = Icons.Outlined.Email,
        title = stringResource(R.string.help_contact),
        supporting = null,
        onClick = { mail(question) },
        tint = TileColors.blue,
    )
    NavRow(
        icon = Icons.Outlined.ReportProblem,
        title = stringResource(R.string.help_report_problem),
        supporting = null,
        onClick = { mail(problem) },
        tint = TileColors.orange,
    )
    NavRow(
        icon = Icons.Outlined.Lightbulb,
        title = stringResource(R.string.help_suggest),
        supporting = null,
        onClick = { mail(idea) },
        tint = TileColors.indigo,
    )
    NavRow(
        icon = Icons.Outlined.StarRate,
        title = stringResource(R.string.help_rate),
        supporting = null,
        onClick = { openStorePage(context) },
        tint = TileColors.amber,
    )
    NavRow(
        icon = Icons.Outlined.Policy,
        title = stringResource(R.string.help_privacy_policy),
        supporting = null,
        onClick = { openWeb(context, Diagnostics.PRIVACY_POLICY) },
        tint = TileColors.grey,
    )
    NavRow(
        icon = Icons.Outlined.OpenInBrowser,
        title = stringResource(R.string.help_website),
        supporting = null,
        onClick = { openWeb(context, Diagnostics.WEBSITE) },
        tint = TileColors.teal,
    )
    if (showsDiagnostics) {
        NavRow(
            icon = Icons.Outlined.MedicalServices,
            title = stringResource(R.string.diagnostics_title),
            supporting = null,
            onClick = onOpenDiagnostics,
            tint = TileColors.grey,
        )
    }
    // Seven taps on the version, as Android's own developer options.
    ListItem(
        onClick = {
            if (!showsDiagnostics) {
                taps += 1
                if (taps >= Diagnostics.TAPS_TO_UNLOCK) {
                    prefs.edit().putBoolean(KEY_UNLOCKED, true).apply()
                    unlocked = true
                    justUnlocked = true
                }
            }
        },
        content = { Text(stringResource(R.string.help_version)) },
        supportingContent = { Text(Diagnostics.versionAndBuild) },
    )
    Text(
        text = stringResource(R.string.help_footer),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )

    if (justUnlocked) {
        AlertDialog(
            onDismissRequest = { justUnlocked = false },
            title = { Text(stringResource(R.string.diagnostics_unlocked_title)) },
            text = { Text(stringResource(R.string.diagnostics_unlocked_body)) },
            confirmButton = { TextButton(onClick = { justUnlocked = false }) { Text(stringResource(R.string.action_ok)) } },
        )
    }
    if (noMailApp) {
        AlertDialog(
            onDismissRequest = { noMailApp = false },
            title = { Text(stringResource(R.string.help_no_mail_title)) },
            text = { Text(stringResource(R.string.help_no_mail_body)) },
            confirmButton = { TextButton(onClick = { noMailApp = false }) { Text(stringResource(R.string.action_ok)) } },
        )
    }
}

private const val PREFS = "watch_guru_settings"
private const val KEY_UNLOCKED = "diagnostics_unlocked"

/** The Play Store app's page, or the web page where there is no Play Store. */
private fun openStorePage(context: Context) {
    val pkg = context.packageName
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))
    } catch (e: ActivityNotFoundException) {
        openWeb(context, "https://play.google.com/store/apps/details?id=$pkg")
    }
}

internal fun openWeb(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

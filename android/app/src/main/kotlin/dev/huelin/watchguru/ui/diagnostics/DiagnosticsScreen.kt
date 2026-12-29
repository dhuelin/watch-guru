package dev.huelin.watchguru.ui.diagnostics

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.data.ApiLog
import dev.huelin.watchguru.ui.components.SkeletonList
import dev.huelin.watchguru.ui.profile.GroupHeader
import kotlinx.coroutines.launch

/**
 * Settings → Diagnostics (#323): how Watch Guru is set up on this device and
 * its last requests, as a report for support. Always in Settings in debug
 * builds; in release builds after tapping the version seven times. iOS has
 * the same screen (DiagnosticsView.swift).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    onBack: () -> Unit,
    viewModel: DiagnosticsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var confirmingCrash by rememberSaveable { mutableStateOf(false) }

    val copied = stringResource(R.string.diagnostics_copied)
    val cleared = stringResource(R.string.diagnostics_cleared)
    val reset = stringResource(R.string.diagnostics_reset_done)
    val noMail = stringResource(R.string.diagnostics_no_mail_report)
    val subject = stringResource(R.string.diagnostics_subject)

    fun copy(text: String, message: String) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(subject, text)))
            snackbar.showSnackbar(message)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.diagnostics_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            // A first load: rows shaped like the facts, not a spinner (#333).
            if (state.groups.isEmpty()) {
                item { SkeletonList(rows = 6, posterWidth = null) }
            }
            for (group in state.groups) {
                item(key = "header-${group.title}") { GroupHeader(stringResource(group.title)) }
                items(group.rows) { row ->
                    val value = when (val v = row.value) {
                        is Diagnostics.Row.Value.Text -> v.text
                        is Diagnostics.Row.Value.Word -> stringResource(v.word)
                    }
                    ListItem(
                        headlineContent = { Text(row.name ?: stringResource(row.title)) },
                        supportingContent = { SelectionContainer { Text(value) } },
                    )
                }
            }

            item { GroupHeader(stringResource(R.string.diagnostics_requests_title)) }
            if (state.requests.isEmpty()) {
                item { ListItem(headlineContent = { Text(stringResource(R.string.diagnostics_requests_empty)) }) }
            }
            items(state.requests) { entry -> RequestRow(entry) }
            item { Footer(stringResource(R.string.diagnostics_requests_footer)) }

            item {
                ListItem(
                    onClick = { copy(viewModel.report(), copied) },
                    content = { Text(stringResource(R.string.diagnostics_copy)) },
                )
            }
            item {
                ListItem(
                    onClick = {
                        val report = viewModel.report()
                        if (!sendMail(context, subject, report)) copy(report, noMail)
                    },
                    content = { Text(stringResource(R.string.diagnostics_send)) },
                )
            }
            item { Footer(stringResource(R.string.diagnostics_report_footer)) }
            item {
                ListItem(
                    onClick = {
                        viewModel.clearImages()
                        scope.launch { snackbar.showSnackbar(cleared) }
                    },
                    content = { Text(stringResource(R.string.diagnostics_clear_images)) },
                )
            }
            item {
                ListItem(
                    onClick = {
                        viewModel.resetTipsAndPrompts()
                        scope.launch { snackbar.showSnackbar(reset) }
                    },
                    content = { Text(stringResource(R.string.diagnostics_reset_tips)) },
                )
            }
            // In release builds too: Crashlytics only runs there (debug builds
            // carry no Firebase config), and Play's test tracks cannot be told
            // apart from production. It asks first.
            item {
                ListItem(
                    onClick = { confirmingCrash = true },
                    content = {
                        Text(stringResource(R.string.diagnostics_test_crash), color = MaterialTheme.colorScheme.error)
                    },
                )
            }
        }
    }

    if (confirmingCrash) {
        AlertDialog(
            onDismissRequest = { confirmingCrash = false },
            title = { Text(stringResource(R.string.diagnostics_crash_title)) },
            text = { Text(stringResource(R.string.diagnostics_crash_body)) },
            confirmButton = {
                TextButton(onClick = { viewModel.crash() }) {
                    Text(stringResource(R.string.diagnostics_crash_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingCrash = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun RequestRow(entry: ApiLog.Entry) {
    val failed = entry.status == null || entry.status >= 400
    ListItem(
        headlineContent = {
            Text("${entry.method} ${entry.path}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        },
        supportingContent = {
            Text(
                "${Diagnostics.time(entry.at)}  ${entry.status ?: "–"}  ${Diagnostics.duration(entry.milliseconds)}",
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}

@Composable
private fun Footer(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/**
 * Opens a mail to support. False when no app takes mailto: links, so the
 * caller can copy the text instead.
 */
internal fun sendMail(context: Context, subject: String, body: String): Boolean = try {
    context.startActivity(
        Intent(Intent.ACTION_SENDTO, Diagnostics.mail(subject, body))
            // Some mail apps read only the extras, others only the mailto: query.
            .putExtra(Intent.EXTRA_EMAIL, arrayOf(Diagnostics.SUPPORT_ADDRESS))
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_TEXT, body)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
    true
} catch (e: ActivityNotFoundException) {
    false
}

package dev.huelin.watchguru.ui.lists

import android.content.ClipData
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.SharedListResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.PullScrollable
import dev.huelin.watchguru.ui.components.PullToRefresh
import dev.huelin.watchguru.ui.components.RowCard
import dev.huelin.watchguru.ui.components.RowCardList
import dev.huelin.watchguru.ui.components.SkeletonList
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.diagnostics.Diagnostics
import dev.huelin.watchguru.ui.diagnostics.sendMail
import kotlinx.coroutines.launch

/**
 * A list somebody shared by link (#295), read-only: their order, their notes
 * and whose it is. Opened from watchguru://lists/shared/{token}.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharedListScreen(
    onBack: () -> Unit,
    onOpenTitle: (Long) -> Unit,
    viewModel: SharedListViewModel = hiltViewModel(),
) {
    val state by viewModel.list.collectAsStateWithLifecycle()
    val list: SharedListResponse? = when (val s = state) {
        is UiState.Content -> s.value
        is UiState.Refreshing -> s.stale
        else -> null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        list?.name ?: stringResource(R.string.lists_shared_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = { if (list != null && !list.own) ReportMenu(viewModel.token) },
            )
        },
    ) { padding ->
        PullToRefresh(state = state, onRefresh = viewModel::refresh, modifier = Modifier.padding(padding)) {
            when (val s = state) {
                is UiState.Loading -> SkeletonList()
                // Taken back or deleted: trying again cannot help, though a
                // pull may still find it shared again.
                is UiState.Error -> PullScrollable {
                    if (s.failure is ApiResult.Failure.NotFound) {
                        FullScreenMessage(
                            icon = Icons.Outlined.LinkOff,
                            message = stringResource(R.string.lists_no_longer_shared) + "\n" +
                                stringResource(R.string.lists_no_longer_shared_detail),
                        )
                    } else {
                        ErrorView(s.failure, onRetry = viewModel::refresh)
                    }
                }
                is UiState.Empty -> Unit
                is UiState.Content, is UiState.Refreshing -> {
                    val current = list ?: return@PullToRefresh
                    SharedItems(current, onOpenTitle)
                }
            }
        }
    }
}

/**
 * Report, as a mail to support that names the list. By mail rather than
 * through Friends' reports, because a list opens for people without a Friends
 * profile, and its owner may have none either.
 */
@Composable
private fun ReportMenu(token: String) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var noMailApp by rememberSaveable { mutableStateOf(false) }
    val subject = stringResource(R.string.help_subject_problem)

    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.social_more))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.social_report)) },
                onClick = {
                    open = false
                    if (!mailReport(context, subject, token)) {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(subject, "${Diagnostics.SUPPORT_ADDRESS}\n${reportedList(token)}")))
                        }
                        noMailApp = true
                    }
                },
            )
        }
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

/** Marks a mail that reports content; English for support (docs/MODERATION.md). */
private fun reportedList(token: String) = "Reported list: ${sharedListUrl(token)}"

private fun mailReport(context: Context, subject: String, token: String): Boolean {
    val footer = Diagnostics.mailFooter(
        system = "Android ${Build.VERSION.RELEASE}",
        device = "${Build.MANUFACTURER} ${Build.MODEL}",
    )
    return sendMail(context, subject, "\n\n${reportedList(token)}\n$footer")
}

@Composable
private fun SharedItems(list: SharedListResponse, onOpenTitle: (Long) -> Unit, modifier: Modifier = Modifier) {
    val owner = when {
        list.own -> stringResource(R.string.lists_your_list)
        list.ownerName != null && list.ownerHandle != null ->
            stringResource(R.string.lists_by_handle, list.ownerName!!, list.ownerHandle!!)
        list.ownerName != null -> stringResource(R.string.lists_by, list.ownerName!!)
        else -> null
    }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = RowCardList.contentPadding,
        verticalArrangement = RowCardList.spacing,
    ) {
        if (owner != null) {
            item(key = "owner") {
                Text(
                    text = owner,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
        }
        val description = list.description
        if (!description.isNullOrBlank()) {
            item(key = "description") {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
        }
        if (list.items.isEmpty()) {
            item(key = "empty") {
                Text(
                    text = stringResource(R.string.lists_shared_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                )
            }
        }
        items(list.items, key = { it.titleId }) { item ->
            RowCard(onClick = { onOpenTitle(item.titleId) }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Poster(url = item.posterUrl, title = item.title, modifier = Modifier.width(44.dp))
                    Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = kindAndYear(item),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        item.note?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                fontStyle = FontStyle.Italic,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }
            }
        }
        if (list.items.isNotEmpty()) item(key = "count") {
            Text(
                text = pluralStringResource(R.plurals.lists_title_count, list.items.size, list.items.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                textAlign = TextAlign.Center,
            )
        }
    }
}

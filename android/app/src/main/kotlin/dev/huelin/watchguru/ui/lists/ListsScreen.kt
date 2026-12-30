package dev.huelin.watchguru.ui.lists

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.ListSummaryResponse
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.PullScrollable
import dev.huelin.watchguru.ui.components.PullToRefresh
import dev.huelin.watchguru.ui.components.RowCard
import dev.huelin.watchguru.ui.components.RowCardList
import dev.huelin.watchguru.ui.components.SkeletonList
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.components.failureMessage

/** The user's custom lists (#256): artwork, name and size, newest change first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListsScreen(
    onBack: () -> Unit,
    onOpenList: (Long) -> Unit,
    viewModel: ListsViewModel = hiltViewModel(),
) {
    val lists by viewModel.lists.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    val created by viewModel.created.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var creating by rememberSaveable { mutableStateOf(false) }
    var pendingDeletionId by rememberSaveable { mutableStateOf<Long?>(null) }

    // Again on every return, so a list renamed, emptied or deleted on its own
    // screen shows as it is now.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }

    LaunchedEffect(created) {
        created?.let {
            viewModel.createdOpened()
            onOpenList(it.id)
        }
    }
    val failureText = failure?.let { failureMessage(it) }
    LaunchedEffect(failureText) {
        if (failureText != null) {
            snackbar.showSnackbar(failureText)
            viewModel.failureShown()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.lists_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { creating = true },
                icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.lists_new)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefresh(
            state = lists,
            onRefresh = viewModel::refresh,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            when (val state = lists) {
                is UiState.Loading -> SkeletonList()
                is UiState.Error -> PullScrollable {
                    ErrorView(state.failure, onRetry = viewModel::refresh)
                }
                is UiState.Empty -> PullScrollable {
                    FullScreenMessage(
                        icon = Icons.AutoMirrored.Outlined.ListAlt,
                        message = stringResource(R.string.lists_empty),
                        actionLabel = stringResource(R.string.lists_new),
                        onAction = { creating = true },
                    )
                }
                is UiState.Content, is UiState.Refreshing -> {
                    val items = if (state is UiState.Content) state.value else (state as UiState.Refreshing).stale
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = RowCardList.contentPadding,
                        verticalArrangement = RowCardList.spacing,
                    ) {
                        items(items, key = { it.id }) { list ->
                            ListSummaryCard(
                                list = list,
                                onClick = { onOpenList(list.id) },
                                onDelete = { pendingDeletionId = list.id },
                            )
                        }
                        // Room under the last row for the floating button.
                        item { Spacer(Modifier.height(72.dp)) }
                    }
                }
            }
        }
    }

    if (creating) {
        ListEditorDialog(
            initialName = "",
            initialDescription = "",
            isNew = true,
            onDismiss = { creating = false },
            onSave = { name, description ->
                creating = false
                viewModel.create(name, description)
            },
        )
    }
    lists.contentOrNull()?.firstOrNull { it.id == pendingDeletionId }?.let { list ->
        DeleteListDialog(
            name = list.name,
            onDismiss = { pendingDeletionId = null },
            onConfirm = {
                pendingDeletionId = null
                viewModel.delete(list)
            },
        )
    }
}

/** A list as a card: its posters, name and number of titles, and a menu. */
@Composable
private fun ListSummaryCard(list: ListSummaryResponse, onClick: () -> Unit, onDelete: () -> Unit) {
    RowCard(onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ListArtwork(posterUrls = list.posterUrls, name = list.name)
            Column(modifier = Modifier.weight(1f).padding(start = 14.dp)) {
                Text(
                    text = list.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = pluralStringResource(R.plurals.lists_title_count, list.itemCount, list.itemCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.cd_more_actions, list.name))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.lists_delete)) },
                        leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                        onClick = {
                            menu = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

/**
 * Up to three posters fanned out, like a stack of DVDs on a shelf; a list
 * with none shows its symbol instead.
 */
@Composable
fun ListArtwork(posterUrls: List<String>, name: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.width(64.dp).clearAndSetSemantics {}) {
        if (posterUrls.isEmpty()) {
            Surface(
                modifier = Modifier.width(44.dp).height(66.dp),
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.AutoMirrored.Outlined.ListAlt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            posterUrls.take(3).forEachIndexed { index, url ->
                Poster(
                    url = url,
                    title = name,
                    modifier = Modifier
                        .zIndex((3 - index).toFloat())
                        .offset(x = (index * 10).dp)
                        .scale(1f - index * 0.1f)
                        .width(44.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .border(1.dp, MaterialTheme.colorScheme.surface, RoundedCornerShape(6.dp)),
                )
            }
        }
    }
}

/** Makes a list, or changes one's name and description. */
@Composable
fun ListEditorDialog(
    initialName: String,
    initialDescription: String,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (name: String, description: String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    var description by rememberSaveable { mutableStateOf(initialDescription) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (isNew) R.string.lists_new else R.string.lists_edit)) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(LIST_NAME_MAX) },
                    label = { Text(stringResource(R.string.lists_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it.take(LIST_TEXT_MAX) },
                    label = { Text(stringResource(R.string.lists_description)) },
                    minLines = 2,
                    maxLines = 6,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, description) }, enabled = name.isNotBlank()) {
                Text(stringResource(if (isNew) R.string.lists_create else R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
fun DeleteListDialog(name: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lists_delete_question, name)) },
        text = { Text(stringResource(R.string.lists_delete_message)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.lists_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** The server's limits, in UTF-16 units as Kotlin's String counts them. */
internal const val LIST_NAME_MAX = 100
internal const val LIST_TEXT_MAX = 500

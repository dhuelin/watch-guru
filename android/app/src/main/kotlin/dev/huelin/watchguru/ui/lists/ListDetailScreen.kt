package dev.huelin.watchguru.ui.lists

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.ListDetailResponse
import dev.huelin.watchguru.api.models.ListItemResponse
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
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * One custom list (#256): its titles in the owner's order, each with an
 * optional note. Drag the handle to reorder, as Google Keep's lists do; the
 * row menu writes the note, moves a title one place, or removes it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListDetailScreen(
    onBack: () -> Unit,
    onOpenTitle: (Long) -> Unit,
    onOpenSearch: () -> Unit,
    viewModel: ListDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.list.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    val deleted by viewModel.deleted.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var editing by rememberSaveable { mutableStateOf(false) }
    var confirmingDeletion by rememberSaveable { mutableStateOf(false) }
    // Saved as an id, so the note dialog survives rotation.
    var noteForId by rememberSaveable { mutableStateOf<Long?>(null) }
    var confirmingShare by rememberSaveable { mutableStateOf(false) }
    var confirmingStopSharing by rememberSaveable { mutableStateOf(false) }
    val shareLink by viewModel.shareLink.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Again on every return, so a change made from a title opened here
    // (Add to list on its screen) shows when coming back.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    LaunchedEffect(deleted) { if (deleted) onBack() }
    // Sharing just turned on: straight to the share sheet, as the menu item promised.
    LaunchedEffect(shareLink) {
        val link = shareLink ?: return@LaunchedEffect
        shareListLink(context, link, viewModel.list.value.contentOrNull()?.name.orEmpty())
        viewModel.shareLinkShown()
    }
    val failureText = failure?.let { failureMessage(it) }
    LaunchedEffect(failureText) {
        if (failureText != null) {
            snackbar.showSnackbar(failureText)
            viewModel.failureShown()
        }
    }

    val list: ListDetailResponse? = when (val s = state) {
        is UiState.Content -> s.value
        is UiState.Refreshing -> s.stale
        else -> null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(list?.name ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    if (list != null) {
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.cd_more_actions, list.name))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                val token = list.shareToken
                                if (token != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.lists_share)) },
                                        leadingIcon = { Icon(Icons.Outlined.Share, contentDescription = null) },
                                        onClick = {
                                            menu = false
                                            shareListLink(context, sharedListUrl(token), list.name)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.lists_stop_sharing)) },
                                        leadingIcon = { Icon(Icons.Outlined.LinkOff, contentDescription = null) },
                                        onClick = {
                                            menu = false
                                            confirmingStopSharing = true
                                        },
                                    )
                                } else {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.lists_share_ellipsis)) },
                                        leadingIcon = { Icon(Icons.Outlined.Share, contentDescription = null) },
                                        onClick = {
                                            menu = false
                                            confirmingShare = true
                                        },
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.lists_edit_details)) },
                                    leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                                    onClick = {
                                        menu = false
                                        editing = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.lists_delete)) },
                                    leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                                    onClick = {
                                        menu = false
                                        confirmingDeletion = true
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        // Pulled like the other lists (#343); a pull while reordering does
        // nothing, as the drag holds the gesture.
        PullToRefresh(state = state, onRefresh = viewModel::refresh, modifier = Modifier.padding(padding)) {
            when (val s = state) {
                is UiState.Loading -> SkeletonList()
                is UiState.Error -> PullScrollable { ErrorView(s.failure, onRetry = viewModel::refresh) }
                is UiState.Empty -> Unit
                is UiState.Content, is UiState.Refreshing -> {
                    val current = list ?: return@PullToRefresh
                    if (current.items.isEmpty()) {
                        PullScrollable {
                            FullScreenMessage(
                                icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
                                message = stringResource(R.string.lists_no_titles),
                                actionLabel = stringResource(R.string.action_find_something),
                                onAction = onOpenSearch,
                            )
                        }
                    } else {
                        ListItems(
                            list = current,
                            onOpenTitle = onOpenTitle,
                            onNote = { noteForId = it.titleId },
                            viewModel = viewModel,
                        )
                    }
                }
            }
        }
    }

    if (editing && list != null) {
        ListEditorDialog(
            initialName = list.name,
            initialDescription = list.description ?: "",
            isNew = false,
            onDismiss = { editing = false },
            onSave = { name, description ->
                editing = false
                viewModel.update(name, description)
            },
        )
    }
    if (confirmingShare) {
        AlertDialog(
            onDismissRequest = { confirmingShare = false },
            title = { Text(stringResource(R.string.lists_share_confirm_title)) },
            text = { Text(stringResource(R.string.lists_share_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmingShare = false
                    viewModel.setShared(true)
                }) { Text(stringResource(R.string.lists_share_confirm_action)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingShare = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
    if (confirmingStopSharing) {
        AlertDialog(
            onDismissRequest = { confirmingStopSharing = false },
            title = { Text(stringResource(R.string.lists_stop_sharing_title)) },
            text = { Text(stringResource(R.string.lists_stop_sharing_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmingStopSharing = false
                    viewModel.setShared(false)
                }) { Text(stringResource(R.string.lists_stop_sharing), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingStopSharing = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
    if (confirmingDeletion && list != null) {
        DeleteListDialog(
            name = list.name,
            onDismiss = { confirmingDeletion = false },
            onConfirm = {
                confirmingDeletion = false
                viewModel.delete()
            },
        )
    }
    state.contentOrNull()?.items?.firstOrNull { it.titleId == noteForId }?.let { item ->
        NoteDialog(
            item = item,
            onDismiss = { noteForId = null },
            onSave = { note ->
                noteForId = null
                viewModel.setNote(item.titleId, note)
            },
        )
    }
}

@Composable
private fun ListItems(
    list: ListDetailResponse,
    onOpenTitle: (Long) -> Unit,
    onNote: (ListItemResponse) -> Unit,
    viewModel: ListDetailViewModel,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val lazyState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(lazyState) { from, to ->
        val fromId = from.key as? Long ?: return@rememberReorderableLazyListState
        val toId = to.key as? Long ?: return@rememberReorderableLazyListState
        viewModel.move(fromId, toId)
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    LazyColumn(
        state = lazyState,
        modifier = modifier.fillMaxSize(),
        contentPadding = RowCardList.contentPadding,
        verticalArrangement = RowCardList.spacing,
    ) {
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
        items(list.items, key = { it.titleId }) { item ->
            ReorderableItem(reorderState, key = item.titleId) { dragging ->
                val index = list.items.indexOf(item)
                val moveUp = stringResource(R.string.lists_move_up)
                val moveDown = stringResource(R.string.lists_move_down)
                RowCard(
                    onClick = { onOpenTitle(item.titleId) },
                    modifier = Modifier.semantics {
                        customActions = buildList {
                            if (index > 0) add(CustomAccessibilityAction(moveUp) { viewModel.step(item.titleId, -1); true })
                            if (index < list.items.lastIndex) {
                                add(CustomAccessibilityAction(moveDown) { viewModel.step(item.titleId, 1); true })
                            }
                        }
                    },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 10.dp, bottom = 10.dp),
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
                        ItemMenu(
                            item = item,
                            canMoveUp = index > 0,
                            canMoveDown = index < list.items.lastIndex,
                            onNote = { onNote(item) },
                            onMove = { viewModel.step(item.titleId, it) },
                            onRemove = { viewModel.remove(item.titleId) },
                        )
                        // Not a button: TalkBack reorders with the row's Move up/down actions.
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .draggableHandle(
                                    onDragStarted = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                                    onDragStopped = { viewModel.saveOrder() },
                                )
                                .clearAndSetSemantics {},
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.DragHandle,
                                contentDescription = null,
                                tint = if (dragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        item(key = "count") {
            Text(
                text = pluralStringResource(R.plurals.lists_title_count, list.items.size, list.items.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ItemMenu(
    item: ListItemResponse,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onNote: () -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.cd_more_actions, item.title))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(if (item.note == null) R.string.lists_add_note else R.string.lists_edit_note)) },
                leadingIcon = { Icon(Icons.Outlined.EditNote, contentDescription = null) },
                onClick = {
                    open = false
                    onNote()
                },
            )
            if (canMoveUp) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.lists_move_up)) },
                    leadingIcon = { Icon(Icons.Outlined.ArrowUpward, contentDescription = null) },
                    onClick = {
                        open = false
                        onMove(-1)
                    },
                )
            }
            if (canMoveDown) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.lists_move_down)) },
                    leadingIcon = { Icon(Icons.Outlined.ArrowDownward, contentDescription = null) },
                    onClick = {
                        open = false
                        onMove(1)
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.lists_remove_from_list)) },
                leadingIcon = { Icon(Icons.Outlined.RemoveCircleOutline, contentDescription = null) },
                onClick = {
                    open = false
                    onRemove()
                },
            )
        }
    }
}

@Composable
internal fun kindAndYear(item: ListItemResponse): String {
    val kind = when (item.titleType) {
        ListItemResponse.TitleType.MOVIE -> stringResource(R.string.title_type_film)
        ListItemResponse.TitleType.TV_SERIES -> stringResource(R.string.title_type_series)
        ListItemResponse.TitleType.unknown_default_open_api -> null
    }
    return listOfNotNull(kind, item.year?.toString()).joinToString(" · ")
}

/** The note on one title of a list. */
@Composable
private fun NoteDialog(item: ListItemResponse, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var note by rememberSaveable { mutableStateOf(item.note ?: "") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            OutlinedTextField(
                value = note,
                onValueChange = { note = it.take(LIST_TEXT_MAX) },
                label = { Text(stringResource(R.string.lists_note_label)) },
                minLines = 3,
                maxLines = 8,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(note) }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

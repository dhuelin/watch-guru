package dev.huelin.watchguru.ui.history

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.data.EpisodePlace
import dev.huelin.watchguru.data.HistoryDays
import dev.huelin.watchguru.ui.components.BarSearchField
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.PullScrollable
import dev.huelin.watchguru.ui.components.PullToRefresh
import dev.huelin.watchguru.ui.components.RefusedSnackbar
import dev.huelin.watchguru.ui.components.RoomySnackbarHost
import dev.huelin.watchguru.ui.components.SkeletonList
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.ViewingReview
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.components.failureMessage
import dev.huelin.watchguru.ui.components.leavingTopBar
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import dev.huelin.watchguru.ui.imports.BringHistoryDialog

// Localised rather than patterned. ofPattern("d MMM yyyy") takes its month
// NAME from the default locale but keeps English field order and punctuation,
// so a German device read "12 Okt. 2026" where German writes "12. Okt. 2026".
// ofLocalizedDate asks the locale for the whole arrangement, which is also
// what the iOS app has always done -- there it is .formatted(date:
// .abbreviated), and the two apps were rendering the same date differently.
private val DayFormat: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HistoryScreen(
    onBack: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenLibrary: () -> Unit,
    viewModel: HistoryViewModel = hiltViewModel(),
) {
    val events by viewModel.events.collectAsStateWithLifecycle()
    val end by viewModel.end.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val type by viewModel.type.collectAsStateWithLifecycle()
    val serviceId by viewModel.serviceId.collectAsStateWithLifecycle()
    val range by viewModel.range.collectAsStateWithLifecycle()
    val services by viewModel.services.collectAsStateWithLifecycle()
    val narrowed by viewModel.narrowed.collectAsStateWithLifecycle()
    val content = events.contentOrNull()
    // Once a filter was used the filters stay, whatever they leave (#416).
    // Without one there is nothing to filter on an empty history.
    val filterable = !content.isNullOrEmpty() || narrowed
    // The search box is in the bar: from its button until Back closes it.
    var searching by rememberSaveable { mutableStateOf(false) }
    // The button was tapped, and the box has not taken the keyboard yet.
    var openingSearch by remember { mutableStateOf(false) }
    val closeSearch = {
        searching = false
        viewModel.setQuery("")
    }
    // Back closes the search box before it leaves the screen.
    BackHandler(enabled = searching, onBack = closeSearch)

    val listState = rememberLazyListState()
    // Read here, not in the effect: that alone would not run it again.
    val arrangement = viewModel.arrangement.collectAsStateWithLifecycle().value
    var arrangedAs by rememberSaveable { mutableIntStateOf(arrangement) }
    SideEffect {
        if (arrangedAs != arrangement) {
            arrangedAs = arrangement
            // Asked for before the list is measured, so it never shows the
            // wrong place.
            listState.requestScrollToItem(0)
        }
    }
    var bringingHistory by rememberSaveable { mutableStateOf(false) }
    if (bringingHistory) {
        BringHistoryDialog(
            onDismiss = { bringingHistory = false },
            onSeeLibrary = onOpenLibrary,
        )
    }
    // The id rather than the event: an id survives rotation without a custom
    // saver, and the event it names is in the list on screen anyway.
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    val pendingDelete by viewModel.pendingDelete.collectAsStateWithLifecycle()
    val deleteFailure by viewModel.deleteFailure.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val deletedText = pendingDelete?.let { stringResource(R.string.snackbar_entry_deleted, it.primaryTitle) }
    val undoLabel = stringResource(R.string.action_undo)
    LaunchedEffect(pendingDelete) {
        if (deletedText == null) return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = deletedText,
            actionLabel = undoLabel,
            duration = SnackbarDuration.Short,
        )
        when (result) {
            SnackbarResult.ActionPerformed -> viewModel.undoDelete()
            SnackbarResult.Dismissed -> viewModel.commitPendingDelete()
        }
    }

    val failureText = deleteFailure?.let { failureMessage(it) }
    LaunchedEffect(deleteFailure) {
        if (failureText != null) {
            snackbarHostState.showSnackbar(failureText)
            viewModel.dismissDeleteFailure()
        }
    }

    // A correction that did not get through, with Retry (#456).
    val refused by viewModel.refused.collectAsStateWithLifecycle()
    RefusedSnackbar(refused, snackbarHostState, onTold = viewModel::refusalShown)

    // Leaving the screen ends the chance to undo, so the held-back delete goes
    // now rather than never. (A rotation sends it a little early too, which is
    // harmless: the user had already asked for it.)
    DisposableEffect(viewModel) {
        onDispose { viewModel.commitPendingDelete() }
    }

    val editing = content?.firstOrNull { it.id == editingId }
    val bar = leavingTopBar(
        showing = listOf(query, type, serviceId, range, content.isNullOrEmpty()),
        pinned = searching,
    )
    Scaffold(
        modifier = Modifier.nestedScroll(bar.nestedScrollConnection),
        // An open sheet carries the message instead: this one is under it.
        snackbarHost = { if (editing == null) RoomySnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                // None with the search box in it: the bar can be dragged away
                // by itself, and the box would go with it.
                scrollBehavior = bar.takeIf { !searching },
                // The colour of the chips' row under it, which stays.
                colors = TopAppBarDefaults.topAppBarColors(scrolledContainerColor = MaterialTheme.colorScheme.surface),
                title = {
                    if (searching) {
                        BarSearchField(
                            text = query,
                            placeholder = stringResource(R.string.history_search_label),
                            takeFocus = openingSearch,
                            onFocusTaken = { openingSearch = false },
                            onChange = viewModel::setQuery,
                        )
                    } else {
                        Text(stringResource(R.string.title_history))
                    }
                },
                actions = {
                    if (filterable && !searching) {
                        IconButton(onClick = {
                            openingSearch = true
                            searching = true
                        }) {
                            Icon(Icons.Outlined.Search, contentDescription = stringResource(R.string.history_search_label))
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = if (searching) closeSearch else onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (filterable) {
                Filters(
                    type = type,
                    serviceId = serviceId,
                    range = range,
                    services = services,
                    onType = viewModel::setType,
                    onService = viewModel::setService,
                    onRange = viewModel::setRange,
                )
            }

            // Clear of the keyboard, which covers the lower half.
            val messageAt = if (searching) Arrangement.Top else Arrangement.Center
            PullToRefresh(
                state = events,
                onRefresh = viewModel::refresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                when {
                    !content.isNullOrEmpty() -> {
                        // Grouped before emitting, not while emitting. A `var lastDay`
                        // carried through the item lambdas would be wrong: lazy items
                        // compose on demand and out of order, so headers would appear
                        // and vanish as the list scrolled.
                        val days = remember(content) {
                            HistoryDays.group(content, ZoneId.systemDefault())
                        }
                        // The next page is asked for a little before the end is
                        // reached (#408), so the list usually just goes on. By
                        // id, and the last rows as they are drawn: the rows sit
                        // in their days, not in the order they arrived.
                        val nearTheEnd = remember(days) {
                            HistoryDays.lastDrawn(days, HistoryPages.AHEAD)
                        }
                        // Exactly when the view model would take the call. As a
                        // key it asks again whenever that becomes true with the
                        // last rows still on screen (a reload that ended, a page
                        // that a reload cancelled): nothing would come into view
                        // to ask.
                        val canAsk = events is UiState.Content && end == HistoryEnd.MORE

                        LazyColumn(modifier = Modifier.fillMaxSize(), state = listState) {
                            days.forEach { day ->
                                // "What did I watch last October" is the question this
                                // screen exists to answer, so the day is the anchor.
                                stickyHeader(key = "day-${day.date}") {
                                    val viewings = pluralStringResource(
                                        R.plurals.stats_anime_viewings, day.events.size, day.events.size,
                                    )
                                    Text(
                                        text = day.date.format(DayFormat),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(MaterialTheme.colorScheme.surface)
                                            .padding(start = 16.dp, top = 12.dp, bottom = 4.dp)
                                            .semantics {
                                                contentDescription = day.date.format(DayFormat) + ", " + viewings
                                            },
                                    )
                                }
                                items(day.events, key = { it.id }) { event ->
                                    if (event.id in nearTheEnd) {
                                        LaunchedEffect(content.size, canAsk) {
                                            if (canAsk) viewModel.loadMore()
                                        }
                                    }
                                    HistoryRow(
                                        event = event,
                                        onEdit = { editingId = event.id },
                                        onDelete = { viewModel.delete(event) },
                                    )
                                }
                            }
                            when (end) {
                                HistoryEnd.LOADING -> item(key = "more") {
                                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator()
                                    }
                                }
                                // Scrolling no longer asks again once a page has
                                // failed, so the way on is a button.
                                HistoryEnd.FAILED -> item(key = "more") {
                                    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                                        TextButton(onClick = viewModel::retryMore) {
                                            Text(stringResource(R.string.list_more_failed))
                                        }
                                    }
                                }
                                HistoryEnd.MORE, HistoryEnd.COMPLETE -> Unit
                            }
                        }
                    }

                    events is UiState.Loading -> SkeletonList(posterWidth = 40.dp)

                    events is UiState.Error -> PullScrollable {
                        ErrorView(
                            failure = (events as UiState.Error).failure,
                            onRetry = viewModel::refresh,
                            verticalArrangement = messageAt,
                        )
                    }

                    narrowed -> PullScrollable {
                        FullScreenMessage(
                            icon = Icons.Outlined.FilterAlt,
                            message = stringResource(R.string.empty_history_filtered),
                            actionLabel = stringResource(R.string.action_show_all),
                            onAction = {
                                searching = false
                                viewModel.showAll()
                            },
                            verticalArrangement = messageAt,
                        )
                    }

                    else -> PullScrollable {
                        FullScreenMessage(
                            icon = Icons.Outlined.History,
                            message = stringResource(R.string.empty_history),
                            actionLabel = stringResource(R.string.action_find_something),
                            onAction = onOpenSearch,
                            secondActionLabel = stringResource(R.string.bring_history_title),
                            onSecondAction = { bringingHistory = true },
                        )
                    }
                }
            }
        }
    }

    editing?.let { event ->
        EditEventSheet(
            event = event,
            services = services,
            onDismiss = { editingId = null },
            onSave = { watchedAt, service, review ->
                viewModel.edit(event, watchedAt, service, review)
                editingId = null
            },
            snackbar = snackbarHostState,
        )
    }
}

/**
 * One viewing, with its delete behind a swipe.
 *
 * No delete icon on the row: a column of bins down the whole list is noise,
 * and puts a destructive control under the thumb on every line. Swiping is
 * the Android pattern for it, with an undo snackbar standing in for a
 * confirmation dialog. The same delete is offered from a long-press menu, for
 * anyone who does not think to swipe, and as an accessibility action, because
 * TalkBack users cannot swipe a row at all.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun HistoryRow(
    event: WatchEventResponse,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val dismissState = rememberSwipeToDismissBoxState()
    // Remembered, so a recomposition while the row is still dismissed does not
    // hand SwipeToDismissBox a new callback, which it would run again.
    val currentOnDelete by rememberUpdatedState(onDelete)
    val onDismiss = remember {
        { value: SwipeToDismissBoxValue -> if (value == SwipeToDismissBoxValue.EndToStart) currentOnDelete() }
    }
    var menuOpen by remember { mutableStateOf(false) }
    val deleteLabel = stringResource(R.string.cd_delete_entry, event.primaryTitle)

    SwipeToDismissBox(
        state = dismissState,
        // One direction only: a swipe either way that deletes is too easy to
        // set off while scrolling.
        enableDismissFromStartToEnd = false,
        // The row leaves the list as soon as onDelete runs, so it never needs
        // to come back from the dismissed position itself.
        onDismiss = onDismiss,
        backgroundContent = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        },
    ) {
        Box {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // Opaque, so the red background only shows where the row
                    // has been dragged away from.
                    .background(MaterialTheme.colorScheme.surface)
                    // The whole row opens the editor: this screen exists as
                    // much for correcting a wrong date as for reading the
                    // record, and a pencil icon per row would be a column of
                    // pencils.
                    .combinedClickable(onClick = onEdit, onLongClick = { menuOpen = true })
                    .semantics {
                        customActions = listOf(
                            CustomAccessibilityAction(deleteLabel) {
                                onDelete()
                                true
                            },
                        )
                    }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Its name stands beside it.
                Poster(
                    url = event.posterUrl,
                    title = event.primaryTitle,
                    modifier = Modifier.width(40.dp).clearAndSetSemantics {},
                )
                HistoryRowText(event)
            }

            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_edit_entry)) },
                    leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onEdit()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_delete_entry)) },
                    leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }
    }
}

/** The words of a viewing: the title, then what it was and where, then what was thought of it. */
@Composable
private fun HistoryRowText(event: WatchEventResponse) {
    Column {
        Text(
            text = event.primaryTitle,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // Hoisted: stringResource is composable, details() is not.
        val rewatch = stringResource(R.string.history_rewatch)
        val resources = LocalResources.current
        val details = HistoryDays.details(event, rewatch) { EpisodePlace.short(it, resources) }
        // Read short, heard in full (#381).
        val heard = HistoryDays.details(event, rewatch) { EpisodePlace.spoken(it, resources) }
        if (details.isNotEmpty()) {
            Text(
                text = details,
                modifier = Modifier.clearAndSetSemantics { contentDescription = heard },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ViewingReview(event)
    }
}

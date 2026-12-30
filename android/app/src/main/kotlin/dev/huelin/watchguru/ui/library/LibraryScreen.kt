package dev.huelin.watchguru.ui.library

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.SeriesProgress
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.CollectionLayout
import dev.huelin.watchguru.data.LibrarySort
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.GestureTipCard
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.ProgressStrip
import dev.huelin.watchguru.ui.components.PullScrollable
import dev.huelin.watchguru.ui.components.PullToRefresh
import dev.huelin.watchguru.ui.components.QuickStatus
import dev.huelin.watchguru.ui.components.ReloadOnReturn
import dev.huelin.watchguru.ui.components.RowCard
import dev.huelin.watchguru.ui.components.RowCardList
import dev.huelin.watchguru.ui.components.SelectionMark
import dev.huelin.watchguru.ui.components.SelectionTopBar
import dev.huelin.watchguru.ui.components.SkeletonList
import dev.huelin.watchguru.ui.components.TitleRowMetrics
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.WatchedDialog
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.components.failureMessage
import dev.huelin.watchguru.ui.components.leavingTopBar
import dev.huelin.watchguru.ui.components.posterCellWidth
import dev.huelin.watchguru.ui.components.rememberGestureTip
import dev.huelin.watchguru.ui.imports.BringHistoryDialog
import dev.huelin.watchguru.ui.navigation.TitleId
import dev.huelin.watchguru.ui.theme.PositiveLight
import dev.huelin.watchguru.ui.theme.positive
import dev.huelin.watchguru.ui.theme.style

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onOpenTitle: (TitleId) -> Unit,
    onOpenLists: () -> Unit,
    onOpenSearch: () -> Unit,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val animeOnly by viewModel.animeOnly.collectAsStateWithLifecycle()
    // Posters unless rows were chosen: the shelf is the library's own look.
    val layout = viewModel.layout.collectAsStateWithLifecycle().value ?: CollectionLayout.GRID
    val sort by viewModel.sort.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    // The search button was tapped, and the box has not taken the keyboard yet.
    var openingSearch by remember { mutableStateOf(false) }
    // Ticked items while selecting (#159), else null.
    val selection by viewModel.selection.collectAsStateWithLifecycle()

    ReloadOnReturn(viewModel::returned)

    // Here rather than in the empty screen that offers it, which the first
    // imported titles replace. They reload the shelf by themselves.
    var bringingHistory by rememberSaveable { mutableStateOf(false) }
    if (bringingHistory) {
        val close = { bringingHistory = false }
        BringHistoryDialog(onDismiss = close, onSeeLibrary = close)
    }

    // A refused removal or status change (#367), as on Search.
    val actionFailure by viewModel.actionFailure.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val failureText = actionFailure?.let { failureMessage(it) }
    LaunchedEffect(actionFailure) {
        if (failureText != null) {
            snackbarHostState.showSnackbar(failureText)
            viewModel.dismissActionFailure()
        }
    }

    val question by viewModel.question.collectAsStateWithLifecycle()
    question?.let {
        WatchedDialog(
            question = it,
            onConfirm = { viewModel.applyToSelection(QuickStatus.WATCHED) },
            onDismiss = viewModel::dismissQuestion,
        )
    }

    // Back closes the search box before it leaves the screen.
    BackHandler(enabled = query != null) { viewModel.search(null) }
    // Back leaves selection before that.
    BackHandler(enabled = selection != null) { viewModel.clearSelection() }

    // A tap opens, or ticks while selecting; a long press starts selecting.
    fun tapOn(item: WatchlistItemResponse) {
        if (selection != null) viewModel.toggleSelection(item.id) else onOpenTitle(TitleId(item.title.id))
    }
    // Shown once someone has a library to hold a title in (#336).
    val tip = rememberGestureTip(
        UsageEvent.Tip.LIBRARY,
        ready = !items.contentOrNull().isNullOrEmpty() && selection == null && query == null,
    )
    fun longPressOn(item: WatchlistItemResponse) {
        tip.used()
        if (selection != null) viewModel.toggleSelection(item.id) else viewModel.startSelection(item.id)
    }

    val bar = leavingTopBar(
        showing = listOf(layout, sort, filter, animeOnly, items.contentOrNull().isNullOrEmpty()),
        pinned = selection != null || query != null,
    )
    Scaffold(
        modifier = Modifier.nestedScroll(bar.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            val ticked = selection
            if (ticked != null) {
                SelectionTopBar(
                    count = ticked.size,
                    onClose = viewModel::clearSelection,
                    onSet = viewModel::chose,
                )
            } else {
                TopAppBar(
                    // None with the search box in it: the bar can be dragged away
                    // by itself, and the box would go with it.
                    scrollBehavior = bar.takeIf { query == null },
                    // The colour of the chips' row under it, which stays.
                    colors = TopAppBarDefaults.topAppBarColors(scrolledContainerColor = MaterialTheme.colorScheme.surface),
                    title = {
                        val text = query
                        if (text == null) {
                            Text(stringResource(R.string.tab_library))
                        } else {
                            LibrarySearchField(
                                text = text,
                                takeFocus = openingSearch,
                                onFocusTaken = { openingSearch = false },
                                onChange = viewModel::search,
                            )
                        }
                    },
                    navigationIcon = {
                        if (query != null) {
                            IconButton(onClick = { viewModel.search(null) }) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.action_back),
                                )
                            }
                        }
                    },
                    actions = {
                        // The box takes the bar's width; the rest comes back
                        // with the title.
                        if (query != null) return@TopAppBar
                        if (items !is UiState.Empty || filter != null) {
                            IconButton(onClick = {
                                openingSearch = true
                                viewModel.search("")
                            }) {
                                Icon(Icons.Outlined.Search, contentDescription = stringResource(R.string.favourites_search))
                            }
                        }
                        ViewOptions(layout, viewModel::setLayout, sort, viewModel::setSort)
                    },
                )
            }
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // The user's own lists (#256), by name: as an icon in the bar
                // they looked like one more way to lay out the titles (#455).
                AssistChip(
                    onClick = onOpenLists,
                    label = { Text(stringResource(R.string.lists_title)) },
                    leadingIcon = {
                        Icon(
                            Icons.AutoMirrored.Outlined.ListAlt,
                            contentDescription = null,
                            modifier = Modifier.size(AssistChipDefaults.IconSize),
                        )
                    },
                )
                FilterChip(
                    selected = filter == null,
                    onClick = { viewModel.setFilter(null) },
                    label = { Text(stringResource(R.string.library_filter_all)) },
                )
                WatchlistControllerApi.StatusListWatchlist.entries.forEach { status ->
                    FilterChip(
                        selected = filter == status,
                        onClick = { viewModel.setFilter(status) },
                        label = { Text(stringResource(labelFor(status))) },
                    )
                }
                // Not one of the statuses but alongside them (#263): anime
                // within whichever status is chosen.
                FilterChip(
                    selected = animeOnly,
                    onClick = { viewModel.setAnimeOnly(!animeOnly) },
                    label = { Text(stringResource(R.string.filter_anime)) },
                )
            }

            // Only over titles to hold: not over a filter with none, nor a search.
            if (!items.contentOrNull().isNullOrEmpty() && query == null) {
                GestureTipCard(
                    state = tip,
                    title = stringResource(R.string.tip_library_title),
                    message = stringResource(R.string.tip_library_message),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            PullToRefresh(
                state = items,
                onRefresh = viewModel::refresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                val all = items.contentOrNull()
                val searched = query.orEmpty().trim()
                val shown = remember(all, sort, searched, animeOnly) {
                    all?.arranged(sort, searched, animeOnly)
                }
                val content = shown?.takeUnless { it.isEmpty() }
                // Another order or search starts at its first title: the list
                // would otherwise stay with the title it had on top. Compared
                // with the last one, so that coming back from a title keeps
                // the place.
                val arrangement = "${sort.name} $filter $animeOnly $searched"
                var arrangedAs by rememberSaveable { mutableStateOf(arrangement) }
                SideEffect {
                    if (arrangedAs != arrangement) {
                        arrangedAs = arrangement
                        // Asked for before the list is measured, so it never
                        // shows the wrong place; the hidden layout moves too.
                        listState.requestScrollToItem(0)
                        gridState.requestScrollToItem(0)
                    }
                }
                when {
                    content != null && layout == CollectionLayout.LIST -> LazyColumn(
                        // A readable width on a tablet, centred, rather than rows
                        // with a bar running across the whole screen.
                        modifier = Modifier.fillMaxSize().wrapContentWidth().widthIn(max = 720.dp),
                        state = listState,
                        contentPadding = RowCardList.contentPadding,
                        verticalArrangement = RowCardList.spacing,
                    ) {
                        items(content, key = { it.id }) { item ->
                            LibraryRow(
                                item = item,
                                selected = selection?.let { item.id in it },
                                onOpen = { tapOn(item) },
                                onLongPress = { longPressOn(item) },
                            )
                        }
                    }

                    // A shelf of posters: about three across on a phone, as many
                    // as fit on a tablet. Posters are what people recognise a title by.
                    content != null -> LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = posterCellWidth()),
                        state = gridState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        gridItems(content, key = { it.id }) { item ->
                            LibraryPosterCell(
                                item = item,
                                selected = selection?.let { item.id in it },
                                onOpen = { tapOn(item) },
                                onLongPress = { longPressOn(item) },
                            )
                        }
                    }

                    items is UiState.Loading -> SkeletonList()

                    items is UiState.Error -> PullScrollable {
                        ErrorView(
                            failure = (items as UiState.Error).failure,
                            onRetry = viewModel::refresh,
                        )
                    }

                    else -> PullScrollable {
                        val status = filter
                        if (!all.isNullOrEmpty() && searched.isNotEmpty()) {
                            FullScreenMessage(
                                icon = Icons.Outlined.Search,
                                message = stringResource(R.string.empty_search, searched),
                                actionLabel = stringResource(R.string.action_clear_search),
                                onAction = { viewModel.search("") },
                            )
                        } else if (animeOnly) {
                            // The library has titles, just no anime among them.
                            FullScreenMessage(
                                icon = Icons.Outlined.FilterAlt,
                                message = stringResource(R.string.empty_library_anime),
                                actionLabel = stringResource(R.string.action_show_all),
                                onAction = { viewModel.setAnimeOnly(false) },
                            )
                        } else if (status != null) {
                            // Nor is it the library that is empty here, only
                            // this status.
                            FullScreenMessage(
                                icon = Icons.Outlined.FilterAlt,
                                message = stringResource(emptyLabelFor(status)),
                                actionLabel = stringResource(R.string.action_show_all),
                                onAction = { viewModel.setFilter(null) },
                            )
                        } else {
                            FullScreenMessage(
                                icon = Icons.Outlined.VideoLibrary,
                                message = stringResource(R.string.empty_library),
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
    }
}

/** The search box in the bar's place, ready to type into (#461). */
@Composable
private fun LibrarySearchField(
    text: String,
    takeFocus: Boolean,
    onFocusTaken: () -> Unit,
    onChange: (String) -> Unit,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // Only from the button: not again after a rotation or a selection, over
    // the results.
    LaunchedEffect(takeFocus) {
        if (!takeFocus) return@LaunchedEffect
        focus.requestFocus()
        onFocusTaken()
    }
    TextField(
        value = text,
        onValueChange = onChange,
        placeholder = { Text(stringResource(R.string.favourites_search), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        singleLine = true,
        // The bar would lend it the size of a title.
        textStyle = MaterialTheme.typography.bodyLarge,
        trailingIcon = {
            if (text.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.action_clear_search))
                }
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        // The list narrows as one types; Search only puts the keyboard away.
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
}

/** Layout and order in one menu, as on iOS, so the bar keeps its few buttons. */
@Composable
private fun ViewOptions(
    layout: CollectionLayout,
    onLayout: (CollectionLayout) -> Unit,
    sort: LibrarySort,
    onSort: (LibrarySort) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val order = stringResource(sort.label())
    Box {
        // The order is heard on the button, as on iOS.
        IconButton(onClick = { open = true }, modifier = Modifier.semantics { stateDescription = order }) {
            Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.library_view_options))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            MenuHeading(stringResource(R.string.library_show_as))
            Choice(stringResource(R.string.library_layout_grid), layout == CollectionLayout.GRID) {
                open = false
                onLayout(CollectionLayout.GRID)
            }
            Choice(stringResource(R.string.library_layout_list), layout == CollectionLayout.LIST) {
                open = false
                onLayout(CollectionLayout.LIST)
            }
            HorizontalDivider()
            MenuHeading(stringResource(R.string.library_sort_by))
            LibrarySort.entries.forEach { option ->
                Choice(stringResource(option.label()), sort == option) {
                    open = false
                    onSort(option)
                }
            }
        }
    }
}

@Composable
private fun MenuHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { heading() },
    )
}

/** One of several, with a check on the one that holds. */
@Composable
private fun Choice(text: String, chosen: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text) },
        trailingIcon = { if (chosen) Icon(Icons.Filled.Check, contentDescription = null) },
        onClick = onClick,
        modifier = Modifier.semantics { selected = chosen },
    )
}

@StringRes
private fun LibrarySort.label(): Int = when (this) {
    LibrarySort.RECENTLY_ADDED -> R.string.library_sort_added
    LibrarySort.TITLE -> R.string.library_sort_title
    LibrarySort.RATING -> R.string.library_your_rating
    LibrarySort.RELEASE_DATE -> R.string.library_sort_released
}

/**
 * One title on the shelf: its poster with how far in along the bottom edge,
 * then its name and where it stands. One node for TalkBack.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryPosterCell(
    item: WatchlistItemResponse,
    /** Null when not selecting; otherwise whether this one is ticked. */
    selected: Boolean?,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
) {
    val style = item.status.style()
    val completed = item.status == WatchlistItemResponse.Status.COMPLETED

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .combinedClickable(
                onClick = onOpen,
                onLongClick = onLongPress,
                onLongClickLabel = stringResource(R.string.action_select),
            )
            .semantics(mergeDescendants = true) { if (selected != null) this.selected = selected },
    ) {
        Box {
            Poster(url = item.title.posterUrl, title = item.title.primaryTitle, modifier = Modifier.fillMaxWidth())
            if (selected != null) {
                SelectionMark(
                    selected = selected,
                    onArtwork = true,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                )
            }
            val progress = item.openProgress()
            // Not while a new episode waits (#401): then the strip and the
            // episode under the poster say where it stands.
            if (completed && progress == null) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    // On white in both themes.
                    tint = PositiveLight,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(24.dp)
                        .background(Color.White, CircleShape),
                )
            }
            if (progress != null) {
                ProgressStrip(
                    fraction = progress.watchedEpisodes.toFloat() / progress.airedEpisodes,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .clip(RoundedCornerShape(bottomStart = 8.dp, bottomEnd = 8.dp)),
                )
            }
        }

        Text(
            text = item.title.primaryTitle,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )

        // Icon and label alongside the colour: status is never conveyed by
        // colour alone.
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
            Icon(
                imageVector = style.icon,
                contentDescription = null,
                tint = style.color,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = stringResource(style.label),
                style = MaterialTheme.typography.labelSmall,
                color = style.color,
                maxLines = if (LocalDensity.current.fontScale >= 1.3f) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp),
            )
        }

        // Null for films, which have no episode progress. Where they are, if
        // a series is under way (the strip on the poster shows how far);
        // otherwise the count.
        item.progress?.takeIf { !completed || it.hasNext() }?.let { progress ->
            val next = progress.nextPosition()
            Text(
                text = next?.short
                    ?: stringResource(R.string.library_progress_short, progress.watchedEpisodes, progress.airedEpisodes),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (next != null) FontWeight.SemiBold else null,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .then(if (next != null) Modifier.clearAndSetSemantics { contentDescription = next.spoken } else Modifier),
            )
        }
    }
}

/**
 * One title as a row, the same height as every other: a poster beside three
 * lines that are always there, like a connection in the SBB app.
 *
 * 1. the name, on one line;
 * 2. for a series under way, a bar of how far in with "watched/aired" at its
 *    end; otherwise what it is and when ("Film · 2019");
 * 3. where it stands, with a short fact on the right: episodes left, a film's
 *    running time, or the completed check.
 *
 * A line with nothing to say still holds its place, so a long name or a film
 * never makes a row taller than the next.
 */
@Composable
private fun LibraryRow(
    item: WatchlistItemResponse,
    /** Null when not selecting; otherwise whether this one is ticked. */
    selected: Boolean?,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
) {
    val style = item.status.style()
    val progress = item.openProgress()
    // A Watched series with a new episode shows that instead of its check (#401).
    val completed = item.status == WatchlistItemResponse.Status.COMPLETED && progress == null

    RowCard(onClick = onOpen, onLongClick = onLongPress, onLongClickLabel = stringResource(R.string.action_select)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(TitleRowMetrics.padding)
                .semantics(mergeDescendants = true) { if (selected != null) this.selected = selected },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected != null) {
                SelectionMark(selected = selected, modifier = Modifier.padding(end = 12.dp))
            }
            Poster(url = item.title.posterUrl, title = item.title.primaryTitle, modifier = Modifier.width(TitleRowMetrics.posterWidth))

            Column(
                modifier = Modifier.weight(1f).padding(start = 12.dp),
                verticalArrangement = Arrangement.spacedBy(TitleRowMetrics.lineSpacing),
            ) {
                Text(
                    text = item.title.primaryTitle,
                    style = MaterialTheme.typography.titleMedium,
                    // More lines at the largest font sizes, where one line
                    // holds two words.
                    maxLines = TitleRowMetrics.titleMaxLines(),
                    overflow = TextOverflow.Ellipsis,
                )

                if (progress != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        progress.nextPosition()?.let { next ->
                            Text(
                                text = next.short,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = TitleRowMetrics.TABULAR_DIGITS),
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .clearAndSetSemantics { contentDescription = next.spoken },
                            )
                        }
                        LinearProgressIndicator(
                            progress = { progress.watchedEpisodes.toFloat() / progress.airedEpisodes },
                            modifier = Modifier
                                .weight(1f)
                                // Room for the bar beside the place and the
                                // count at the largest font sizes.
                                .widthIn(min = 24.dp)
                                // The count beside it says the same; a
                                // percentage on top of it is noise for TalkBack.
                                .clearAndSetSemantics {},
                        )
                        val spoken = stringResource(R.string.library_progress_short, progress.watchedEpisodes, progress.airedEpisodes)
                        Text(
                            text = "${progress.watchedEpisodes}/${progress.airedEpisodes}",
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = TitleRowMetrics.TABULAR_DIGITS),
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .clearAndSetSemantics { contentDescription = spoken },
                        )
                    }
                } else {
                    val type = when (item.title.titleType) {
                        TitleResponse.TitleType.MOVIE -> stringResource(R.string.title_type_film)
                        TitleResponse.TitleType.TV_SERIES -> stringResource(R.string.title_type_series)
                        TitleResponse.TitleType.unknown_default_open_api -> null
                    }
                    Text(
                        text = listOfNotNull(type, item.title.releaseDate?.year?.toString()).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Icon and label alongside the colour: status is never
                    // conveyed by colour alone.
                    Icon(
                        imageVector = style.icon,
                        contentDescription = null,
                        tint = style.color,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(style.label),
                        style = MaterialTheme.typography.labelMedium,
                        color = style.color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 4.dp).weight(1f),
                    )
                    val runtime = item.title.runtimeMinutes?.takeIf { it > 0 && item.title.titleType == TitleResponse.TitleType.MOVIE }
                    when {
                        completed -> Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.positive,
                            modifier = Modifier.size(16.dp),
                        )
                        progress != null && progress.airedEpisodes > progress.watchedEpisodes -> Text(
                            text = (progress.airedEpisodes - progress.watchedEpisodes).let { left ->
                                pluralStringResource(R.plurals.episodes_left, left, left)
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = TitleRowMetrics.TABULAR_DIGITS),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        runtime != null -> Text(
                            text = stringResource(R.string.detail_runtime_minutes, runtime),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = TitleRowMetrics.TABULAR_DIGITS),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

// The same strings the status badges use, so a chip and the rows it filters
// cannot name one status two ways -- and so the chips are translated at all.
@StringRes
private fun labelFor(status: WatchlistControllerApi.StatusListWatchlist): Int = when (status) {
    WatchlistControllerApi.StatusListWatchlist.WATCHLIST -> R.string.status_watchlist
    WatchlistControllerApi.StatusListWatchlist.WATCHING -> R.string.status_watching
    WatchlistControllerApi.StatusListWatchlist.COMPLETED -> R.string.status_completed
    WatchlistControllerApi.StatusListWatchlist.ON_HOLD -> R.string.status_on_hold
    WatchlistControllerApi.StatusListWatchlist.DROPPED -> R.string.status_dropped
}

/** What to say when the library holds nothing with [status]. */
private fun emptyLabelFor(status: WatchlistControllerApi.StatusListWatchlist): Int = when (status) {
    WatchlistControllerApi.StatusListWatchlist.WATCHLIST -> R.string.empty_library_watchlist
    WatchlistControllerApi.StatusListWatchlist.WATCHING -> R.string.empty_library_watching
    WatchlistControllerApi.StatusListWatchlist.COMPLETED -> R.string.empty_library_watched
    WatchlistControllerApi.StatusListWatchlist.ON_HOLD -> R.string.empty_library_on_hold
    WatchlistControllerApi.StatusListWatchlist.DROPPED -> R.string.empty_library_dropped
}

/**
 * The episode progress a row draws: that of a series with something aired,
 * unless it is Watched and nothing has aired since. A Watched series with a
 * new episode shows it again (#401), in place of its check. Null for a film.
 */
internal fun WatchlistItemResponse.openProgress(): SeriesProgress? {
    val aired = progress?.takeIf { it.airedEpisodes > 0 } ?: return null
    if (status == WatchlistItemResponse.Status.COMPLETED && !aired.hasNext()) return null
    return aired
}

/** Whether the server named an episode to watch next. */
internal fun SeriesProgress.hasNext(): Boolean = nextSeasonNumber != null && nextEpisodeNumber != null

/** Where somebody is in a series: "S2 E5" to read, and in full to hear. */
private class NextPosition(val short: String, val spoken: String)

/**
 * The episode Up Next offers, as season and episode (#289). Null when the
 * server sent none: not being watched, caught up, or an older server.
 */
@Composable
private fun SeriesProgress.nextPosition(): NextPosition? {
    val season = nextSeasonNumber ?: return null
    val episode = nextEpisodeNumber ?: return null
    return NextPosition(
        short = stringResource(R.string.episode_place, season, episode),
        spoken = stringResource(R.string.library_next_episode_spoken, season, episode),
    )
}

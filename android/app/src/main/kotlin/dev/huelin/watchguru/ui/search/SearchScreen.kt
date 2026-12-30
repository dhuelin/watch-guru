package dev.huelin.watchguru.ui.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.LibraryEntry
import dev.huelin.watchguru.api.models.SearchHit
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.CollectionLayout
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.LayoutToggle
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.QuickStatus
import dev.huelin.watchguru.ui.components.RowCard
import dev.huelin.watchguru.ui.components.RowCardList
import dev.huelin.watchguru.ui.components.SelectionMark
import dev.huelin.watchguru.ui.components.SelectionTopBar
import dev.huelin.watchguru.ui.components.ShelfTitle
import dev.huelin.watchguru.ui.components.SkeletonList
import dev.huelin.watchguru.ui.components.TitleRowMetrics
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.WatchedDialog
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.components.failureMessage
import dev.huelin.watchguru.ui.components.posterCellWidth
import dev.huelin.watchguru.ui.components.scoreText
import dev.huelin.watchguru.ui.navigation.TitleId
import dev.huelin.watchguru.ui.theme.style

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    onOpenTitle: (TitleId) -> Unit,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val results by viewModel.results.collectAsStateWithLifecycle()
    val answered by viewModel.answered.collectAsStateWithLifecycle()
    val trending by viewModel.trending.collectAsStateWithLifecycle()
    val isSearching by viewModel.isSearching.collectAsStateWithLifecycle()
    val scope by viewModel.scope.collectAsStateWithLifecycle()
    val recents by viewModel.recents.collectAsStateWithLifecycle()
    val anime by viewModel.anime.collectAsStateWithLifecycle()
    val added by viewModel.added.collectAsStateWithLifecycle()
    val adding by viewModel.adding.collectAsStateWithLifecycle()
    val opening by viewModel.opening.collectAsStateWithLifecycle()
    val actionFailure by viewModel.actionFailure.collectAsStateWithLifecycle()
    val chosenLayout by viewModel.layout.collectAsStateWithLifecycle()
    // Ticked results while selecting (#159), else null.
    val selection by viewModel.selection.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    // The keyboard goes once the results are in use: on the search key, on a
    // scroll, and when selecting starts, so the whole list and the selection
    // bar show. The query stays.
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // Whether the box has focus, so a scroll hides the keyboard once rather
    // than calling the input method on every frame.
    var searchFocused by remember { mutableStateOf(false) }
    fun hideKeyboard() {
        if (!searchFocused) return
        keyboard?.hide()
        focusManager.clearFocus()
    }
    val hideKeyboardOnScroll = remember(keyboard, focusManager) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) hideKeyboard()
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(selection != null) {
        if (selection != null) hideKeyboard()
    }

    // In the box, with nothing typed yet: the last searches in place of the shelf.
    val offersRecents = searchFocused && query.isEmpty() && recents.isNotEmpty() && selection == null
    BackHandler(enabled = offersRecents) { hideKeyboard() }
    // Back leaves selection before it leaves the screen.
    BackHandler(enabled = selection != null) { viewModel.clearSelection() }

    val question by viewModel.question.collectAsStateWithLifecycle()
    question?.let {
        WatchedDialog(
            question = it,
            onConfirm = { viewModel.applyToSelection(QuickStatus.WATCHED) },
            onDismiss = viewModel::dismissQuestion,
        )
    }

    // A tap opens, or ticks while selecting; a long press starts selecting.
    fun tapOn(hit: SearchHit) {
        if (selection != null) viewModel.toggleSelection(hit) else viewModel.open(hit)
    }
    fun longPressOn(hit: SearchHit) {
        if (selection != null) viewModel.toggleSelection(hit) else viewModel.startSelection(hit)
    }

    // Collected here rather than handed down as state: each id is one
    // navigation, and the channel guarantees it happens exactly once.
    LaunchedEffect(viewModel) {
        viewModel.openTitle.collect { onOpenTitle(it) }
    }

    val failureText = actionFailure?.let { failureMessage(it) }
    LaunchedEffect(actionFailure) {
        if (failureText != null) {
            snackbarHostState.showSnackbar(failureText)
            viewModel.dismissActionFailure()
        }
    }

    // One list, two sources. Which one is showing is decided by the box rather
    // than by whichever finished loading last.
    // Both narrowed to the scope (#461), so a chip tapped before typing does
    // something visible. Anime (#263) has a shelf of its own.
    val state = when {
        isSearching -> results.narrowedTo(scope)
        scope == SearchScope.ANIME -> anime
        else -> trending.narrowedTo(scope)
    }
    val shelfTitle = stringResource(if (scope == SearchScope.ANIME) R.string.search_popular_anime else R.string.trending_this_week)

    // Until a layout is chosen, trending is a shelf of posters -- nobody is
    // scanning it for a name they typed, so the artwork leads -- and results
    // for a query are rows, where the year and rating beside each name tell
    // two matches apart. Once chosen, both follow the choice.
    val layout = chosenLayout ?: if (isSearching) CollectionLayout.LIST else CollectionLayout.GRID

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            selection?.let { ticked ->
                SelectionTopBar(
                    count = ticked.size,
                    onClose = viewModel::clearSelection,
                    onSet = viewModel::chose,
                )
            }
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // In a box that takes the space, so the toggle stays at the
                // trailing edge on a tablet, where the bar stops growing.
                Box(modifier = Modifier.weight(1f)) {
                    // The expanded/onExpandedChange overloads, deprecated for
                    // SearchBarState and a TextFieldState query. Kept: the bar
                    // never expands, and moving would turn the view model's
                    // query string into a TextFieldState for no visible change.
                    @Suppress("DEPRECATION")
                    SearchBar(
                        inputField = {
                            SearchBarDefaults.InputField(
                                query = query,
                                onQueryChange = viewModel::onQueryChanged,
                                onSearch = {
                                    viewModel.rememberSearch()
                                    hideKeyboard()
                                },
                                expanded = false,
                                onExpandedChange = {},
                                modifier = Modifier.onFocusChanged { searchFocused = it.isFocused },
                                placeholder = { Text(stringResource(R.string.search_hint)) },
                                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                                // Only once there is something to clear: an x in an
                                // empty box is a control that does nothing.
                                trailingIcon = if (query.isNotEmpty()) {
                                    {
                                        IconButton(onClick = viewModel::clearQuery) {
                                            Icon(
                                                imageVector = Icons.Outlined.Close,
                                                contentDescription = stringResource(R.string.action_clear_search),
                                            )
                                        }
                                    }
                                } else {
                                    null
                                },
                            )
                        },
                        expanded = false,
                        onExpandedChange = {},
                        // The screen's Scaffold has already cleared the status bar.
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        modifier = Modifier.fillMaxWidth(),
                    ) {}
                }
                LayoutToggle(
                    layout = layout,
                    onChange = viewModel::setLayout,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SearchScope.entries.forEach { option ->
                    FilterChip(
                        selected = scope == option,
                        onClick = {
                            viewModel.setScope(option)
                            // The shelf it narrows is under the last searches.
                            if (offersRecents) hideKeyboard()
                        },
                        label = { Text(stringResource(option.label)) },
                    )
                }
            }

            if (offersRecents) {
                RecentList(
                    recents = recents,
                    onPick = { recent ->
                        viewModel.pickRecent(recent)
                        hideKeyboard()
                    },
                    onClear = viewModel::clearRecents,
                )
                return@Column
            }

            val content = state.contentOrNull()
            // Another scope or answer starts at its first title. By the answer,
            // not the text in the box: until it is there the old results are
            // shown, and a list stays with the title it has on top.
            val shelf = if (isSearching) answered else ""
            val gridState = key(scope, shelf) { rememberLazyGridState() }
            val listState = key(scope, shelf) { rememberLazyListState() }
            when {
                content != null && layout == CollectionLayout.GRID -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = posterCellWidth()),
                    state = gridState,
                    modifier = Modifier.fillMaxSize().nestedScroll(hideKeyboardOnScroll),
                    contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // Labelled, because an unlabelled shelf of films on a
                    // search screen reads as results for something the user
                    // did not type.
                    if (!isSearching) {
                        item(key = "trending-header", span = { GridItemSpan(maxLineSpan) }) {
                            ShelfTitle(text = shelfTitle)
                        }
                    }
                    gridItems(content, key = ::hitKey) { hit ->
                        TrendingPosterCell(
                            hit = hit,
                            addedAs = added[hit.providerId] ?: hit.library?.let(::libraryStatus),
                            adding = hit.providerId in adding,
                            opening = opening == hit.providerId,
                            selected = selection?.let { hit.providerId in it },
                            onOpen = { tapOn(hit) },
                            onLongPress = { longPressOn(hit) },
                            onAdd = { viewModel.addToLibrary(hit) },
                        )
                    }
                }

                content != null -> LazyColumn(
                    // A readable width on a tablet, centred.
                    modifier = Modifier.fillMaxSize().wrapContentWidth().widthIn(max = 720.dp)
                        .nestedScroll(hideKeyboardOnScroll),
                    state = listState,
                    contentPadding = RowCardList.contentPadding,
                    verticalArrangement = RowCardList.spacing,
                ) {
                    if (!isSearching) {
                        item(key = "trending-header") {
                            ShelfTitle(text = shelfTitle)
                        }
                    }
                    items(content, key = ::hitKey) { hit ->
                        SearchResultRow(
                            hit = hit,
                            // The server's entry covers anything added before
                            // this screen opened, here or on another device.
                            addedAs = added[hit.providerId] ?: hit.library?.let(::libraryStatus),
                            adding = hit.providerId in adding,
                            opening = opening == hit.providerId,
                            selected = selection?.let { hit.providerId in it },
                            onOpen = { tapOn(hit) },
                            onLongPress = { longPressOn(hit) },
                            onAdd = { viewModel.addToLibrary(hit) },
                        )
                    }
                }

                state is UiState.Loading -> SkeletonList()

                state is UiState.Error -> ErrorView(
                    failure = state.failure,
                    onRetry = viewModel::retry,
                    verticalArrangement = Arrangement.Top,
                )

                // Only reachable now when a search found nothing, or when the
                // trending shelf itself came back empty -- the "type
                // something" prompt was what the shelf replaced.
                isSearching -> FullScreenMessage(
                    icon = Icons.Outlined.SearchOff,
                    message = stringResource(
                        if (scope == SearchScope.ANIME) R.string.empty_search_anime else R.string.empty_search,
                        query,
                    ),
                    // The other kinds may have it.
                    actionLabel = stringResource(R.string.action_show_all).takeIf { scope != SearchScope.ALL },
                    onAction = { viewModel.setScope(SearchScope.ALL) },
                    verticalArrangement = Arrangement.Top,
                )

                else -> FullScreenMessage(
                    icon = Icons.Outlined.Search,
                    message = stringResource(R.string.search_prompt),
                    verticalArrangement = Arrangement.Top,
                )
            }
        }
    }
}

/** TMDB counts films and series apart, so a film and a series can share a number. */
private fun hitKey(hit: SearchHit): String = "${hit.titleType}-${hit.providerId}"

/** The last searches (#461), newest first, and a way to be rid of them. */
@Composable
private fun RecentList(recents: List<String>, onPick: (String) -> Unit, onClear: () -> Unit) {
    LazyColumn(
        // The keyboard is up while this shows; the list ends above it.
        modifier = Modifier.imePadding().fillMaxSize().wrapContentWidth().widthIn(max = 720.dp),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        item(key = "header") {
            ShelfTitle(
                text = stringResource(R.string.search_recent),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        // The prefix keeps a search for "clear" apart from the button's key.
        items(recents, key = { "recent-$it" }) { recent ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { onPick(recent) }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.History,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(recent, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        item(key = "clear") {
            TextButton(onClick = onClear, modifier = Modifier.padding(horizontal = 4.dp)) {
                Text(stringResource(R.string.search_recent_clear))
            }
        }
    }
}

@Composable
private fun SearchResultRow(
    hit: SearchHit,
    addedAs: WatchlistItemResponse.Status?,
    adding: Boolean,
    opening: Boolean,
    /** Null when not selecting; otherwise whether this one is ticked. */
    selected: Boolean?,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onAdd: () -> Unit,
) {
    RowCard(
        onClick = onOpen,
        enabled = !opening,
        onLongClick = onLongPress,
        onLongClickLabel = stringResource(R.string.action_select),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)
                .semantics { if (selected != null) this.selected = selected },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected != null) {
                SelectionMark(selected = selected, modifier = Modifier.padding(end = 12.dp))
            }
            Box(contentAlignment = Alignment.Center) {
                Poster(url = hit.posterUrl, title = hit.title, modifier = Modifier.width(TitleRowMetrics.posterWidth))
                // Over the poster, because opening a result now waits on an import
                // and a tap with no visible answer gets tapped again.
                if (opening) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }

            // Three lines, always: the third holds its place when the title is
            // not in the library yet, so every result is the same height, as
            // in the Library's rows.
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(TitleRowMetrics.lineSpacing),
            ) {
                Text(
                    text = hit.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = TitleRowMetrics.titleMaxLines(),
                    overflow = TextOverflow.Ellipsis,
                )
                // Read before buildString, not inside it: stringResource is a
                // composable and buildString's lambda is not one, so the call has
                // to happen out here.
                val type = stringResource(
                    when (hit.titleType) {
                        SearchHit.TitleType.MOVIE -> R.string.title_type_film
                        // Hits of a kind this build does not know are left out before they get here.
                        SearchHit.TitleType.TV_SERIES, SearchHit.TitleType.unknown_default_open_api -> R.string.title_type_series
                    },
                )
                // Named as TMDB's, as on iOS: a bare number could be anyone's opinion.
                val score = hit.providerRating?.let { stringResource(R.string.detail_rating_tmdb, scoreText(it)) }
                Text(
                    text = buildString {
                        append(type)
                        hit.releaseDate?.let { append(" · ${it.year}") }
                        // A null rating is omitted rather than shown as 0.0: most
                        // titles genuinely have no rating yet.
                        score?.let { append(" · $it") }
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = TitleRowMetrics.TABULAR_DIGITS),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(contentAlignment = Alignment.CenterStart) {
                    if (addedAs != null) {
                        AddedBadge(addedAs)
                    } else {
                        // An empty line of the badge's height.
                        Text(text = " ", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 2.dp).heightIn(min = 16.dp).clearAndSetSemantics {})
                    }
                }
            }

            // No add control while selecting: a tap there would add one
            // title instead of ticking it. The spinner stays, for a quick
            // status still on its way.
            if (selected == null || adding) {
                AddControl(
                    title = hit.title,
                    added = addedAs != null,
                    adding = adding,
                    onAdd = onAdd,
                )
            }
        }
    }
}

/**
 * One trending title on the shelf: the poster, with the add control on its
 * corner, and the name under it. The poster and name open the title; the
 * control adds it without opening anything.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrendingPosterCell(
    hit: SearchHit,
    addedAs: WatchlistItemResponse.Status?,
    adding: Boolean,
    opening: Boolean,
    /** Null when not selecting; otherwise whether this one is ticked. */
    selected: Boolean?,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onAdd: () -> Unit,
) {
    Box {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .combinedClickable(
                    enabled = !opening,
                    onClick = onOpen,
                    onLongClick = onLongPress,
                    onLongClickLabel = stringResource(R.string.action_select),
                )
                .semantics(mergeDescendants = true) { if (selected != null) this.selected = selected },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Poster(url = hit.posterUrl, title = hit.title, modifier = Modifier.fillMaxWidth())
                if (selected != null) {
                    SelectionMark(
                        selected = selected,
                        onArtwork = true,
                        modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                    )
                }
                if (opening) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            }
            Text(
                text = hit.title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
            if (addedAs != null) {
                AddedBadge(addedAs)
            }
        }
        // On artwork every state needs its own backdrop, or the check and
        // the spinner are only as legible as the poster lets them be.
        // Hidden while selecting, so a tap on the corner ticks, not adds.
        if (selected == null || adding) AddControl(
            title = hit.title,
            added = addedAs != null,
            adding = adding,
            onAdd = onAdd,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .then(
                    if (addedAs != null || adding) {
                        Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f))
                    } else {
                        Modifier
                    },
                ),
        )
    }
}

/**
 * The status a result was added with, drawn the way every other status is.
 *
 * Icon and label together: a bare check mark said "something happened" but
 * not what, and the library uses the same pair, so the two screens agree.
 */
@Composable
private fun AddedBadge(status: WatchlistItemResponse.Status) {
    val style = status.style()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = 2.dp),
    ) {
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
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

/**
 * The visible way to add a result, 48dp like every other row control.
 *
 * Once added it stays in place as a check rather than vanishing, so the row
 * does not reflow under the user's thumb; the badge beside the title says
 * which status it went in with.
 */
@Composable
private fun AddControl(
    title: String,
    added: Boolean,
    adding: Boolean,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.size(48.dp), contentAlignment = Alignment.Center) {
        when {
            adding -> CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            added -> Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = stringResource(R.string.cd_in_library, title),
                tint = MaterialTheme.colorScheme.primary,
            )
            else -> FilledTonalIconButton(onClick = onAdd) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.cd_add_title_to_watchlist, title),
                )
            }
        }
    }
}

/** A library entry's status as the badge draws it; null for one this build does not know. */
private fun libraryStatus(entry: LibraryEntry): WatchlistItemResponse.Status? =
    WatchlistItemResponse.Status.entries.firstOrNull { it.value == entry.status.value }

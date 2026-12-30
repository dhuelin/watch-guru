package dev.huelin.watchguru.ui.home

import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.input.nestedscroll.nestedScroll
import dev.huelin.watchguru.ui.components.askForRating
import dev.huelin.watchguru.ui.components.RoomySnackbarHost
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.ExitTransition
import android.content.res.Resources
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CalendarViewWeek
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.selected
import dev.huelin.watchguru.data.ComingUpLayout
import dev.huelin.watchguru.data.EpisodePlace
import dev.huelin.watchguru.data.HomeSection
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.MonthlyWrapResponse
import dev.huelin.watchguru.api.models.UpNextResponse
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.ui.components.CheckCircleButton
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.ProgressStrip
import dev.huelin.watchguru.ui.components.PullScrollable
import dev.huelin.watchguru.ui.components.PullToRefresh
import dev.huelin.watchguru.ui.components.RefusedSnackbar
import dev.huelin.watchguru.ui.components.RowCard
import dev.huelin.watchguru.ui.components.ShelfTitle
import dev.huelin.watchguru.ui.components.SkeletonList
import dev.huelin.watchguru.ui.components.Still
import dev.huelin.watchguru.ui.components.SwipeToMark
import dev.huelin.watchguru.ui.components.TagLabel
import dev.huelin.watchguru.ui.components.TitleRowMetrics
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.components.failureMessage
import dev.huelin.watchguru.ui.components.leavingTopBar
import dev.huelin.watchguru.ui.components.markAction
import dev.huelin.watchguru.ui.components.refuse
import dev.huelin.watchguru.ui.imports.BringHistoryDialog
import dev.huelin.watchguru.ui.notifications.notificationAskCard
import dev.huelin.watchguru.ui.notifications.rememberListStateBelow
import java.time.LocalDate
import dev.huelin.watchguru.ui.components.reviewPrompt
import dev.huelin.watchguru.ui.navigation.TitleId
import dev.huelin.watchguru.ui.theme.card
import dev.huelin.watchguru.data.UsageEvent
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import dev.huelin.watchguru.data.UP_NEXT_LIMIT

/**
 * Up Next: what to put on now.
 *
 * One card per series in progress, most recently watched first, each with the
 * episode to play and a button that records it. The point is that logging an
 * episode never needs navigation — this is where most marking happens.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenTitle: (TitleId) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenLibrary: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
    comingUpViewModel: ComingUpViewModel = hiltViewModel(),
) {
    val upNext by viewModel.upNext.collectAsStateWithLifecycle()
    val section by comingUpViewModel.section.collectAsStateWithLifecycle()
    val layout by comingUpViewModel.layout.collectAsStateWithLifecycle()
    val comingUp by comingUpViewModel.state.collectAsStateWithLifecycle()
    val window by comingUpViewModel.window.collectAsStateWithLifecycle()
    val marking by viewModel.marking.collectAsStateWithLifecycle()
    val wrap by viewModel.wrap.collectAsStateWithLifecycle()
    val filling by viewModel.filling.collectAsStateWithLifecycle()
    val lastMarked by viewModel.lastMarked.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    val refused by viewModel.refused.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current

    // ON_RESUME covers both ways back: from another screen in the app and
    // from another app. Either way something may have been marked meanwhile.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.onResume()
                comingUpViewModel.onResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Plex, Jellyfin, Emby and Trakt record episodes on the server while this
    // screen is open, with nothing telling the app. While Up Next is in front,
    // it re-reads quietly every couple of minutes, so a synced episode leaves
    // the queue without a pull to refresh. Stops whenever the screen is
    // covered or the app is in the background, and starts again on return.
    val currentSection by rememberUpdatedState(section)
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(QUIET_REFRESH_MILLIS)
                // Coming Up is air dates, which move in days, not minutes.
                if (currentSection == HomeSection.UP_NEXT) viewModel.refresh()
            }
        }
    }

    val markedText = lastMarked?.let {
        stringResource(
            if (it.finished) R.string.snackbar_marked_caught_up else R.string.snackbar_marked_watched,
            EpisodePlace.short(it.episodeCode, LocalResources.current),
            it.title,
        )
    }
    val undoLabel = stringResource(R.string.action_undo)
    val context = LocalContext.current
    LaunchedEffect(lastMarked) {
        if (markedText == null) return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = markedText,
            actionLabel = undoLabel,
            // Up Next is where accidental marks happen: time to notice one.
            duration = SnackbarDuration.Long,
        )
        when (result) {
            SnackbarResult.ActionPerformed -> viewModel.undoLastMark()
            SnackbarResult.Dismissed -> {
                // The end of a series, and nobody took it back (#430). Not when
                // it went to make room for word of something that failed.
                val calm = viewModel.refused.value == null && viewModel.failure.value == null
                if (lastMarked?.finished == true && calm) askForRating(context, lifecycleOwner.lifecycle)
                viewModel.dismissLastMark()
            }
        }
    }

    // A series put on hold or dropped from its card (#461).
    val setAside by viewModel.setAside.collectAsStateWithLifecycle()
    val setAsideText = setAside?.let {
        stringResource(
            if (it.status == UpdateWatchlistItem.Status.DROPPED) R.string.snackbar_dropped else R.string.snackbar_put_on_hold,
            it.entry.primaryTitle,
        )
    }
    LaunchedEffect(setAside) {
        if (setAsideText == null) return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(setAsideText, undoLabel, duration = SnackbarDuration.Long)
        when (result) {
            SnackbarResult.ActionPerformed -> viewModel.undoSetAside()
            SnackbarResult.Dismissed -> viewModel.dismissSetAside()
        }
    }

    val haptics = LocalHapticFeedback.current
    val failureText = failure?.let { failureMessage(it) }
    LaunchedEffect(failure) {
        if (failureText != null) {
            haptics.refuse()
            // Not after the undo of the mark before it has had its time.
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(failureText)
            viewModel.dismissFailure()
        }
    }
    RefusedSnackbar(refused, snackbarHostState, onTold = viewModel::refusalShown)

    // Here rather than in the empty screen that offers it: the first rows of
    // an import put cards on Up Next, and would take the dialog away with the
    // empty screen while the rest is still being read.
    var bringingHistory by rememberSaveable { mutableStateOf(false) }
    if (bringingHistory) {
        BringHistoryDialog(
            onDismiss = {
                bringingHistory = false
                viewModel.refresh()
            },
            onSeeLibrary = onOpenLibrary,
        )
    }

    val bar = leavingTopBar(
        showing = listOf(section, layout, upNext.contentOrNull().isNullOrEmpty(), comingUp.contentOrNull() == null),
    )
    Scaffold(
        modifier = Modifier.nestedScroll(bar.nestedScrollConnection),
        snackbarHost = { RoomySnackbarHost(snackbarHostState) },
        topBar = {
            Column {
                // Named for what it shows rather than for the tab: "Home" says
                // where you are, "Up Next" says what the list is.
                TopAppBar(
                    scrollBehavior = bar,
                    // The colour of the switch's strip under it, which stays.
                    colors = TopAppBarDefaults.topAppBarColors(scrolledContainerColor = MaterialTheme.colorScheme.surface),
                    title = {
                        Text(
                            stringResource(
                                if (section == HomeSection.UP_NEXT) R.string.title_up_next else R.string.title_coming_up,
                            ),
                        )
                    },
                    actions = {
                        if (section == HomeSection.COMING_UP) {
                            LayoutMenu(layout, comingUpViewModel::selectLayout)
                        }
                    },
                )
                SectionPicker(
                    section = section,
                    onSelect = comingUpViewModel::selectSection,
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
                )
            }
        },
    ) { padding ->
        if (section == HomeSection.COMING_UP) {
            PullToRefresh(
                state = comingUp,
                onRefresh = comingUpViewModel::refresh,
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                val days = comingUp.contentOrNull()
                val card = notificationAskCard(
                    ready = days?.keys?.any { !it.isBefore(LocalDate.now()) } == true,
                    snackbar = snackbarHostState,
                )
                when {
                    days != null -> ComingUpContent(
                        byDay = days,
                        layout = layout,
                        window = window,
                        onOpen = { onOpenTitle(TitleId(it.first.titleId)) },
                        onOpenSearch = onOpenSearch,
                        card = card,
                        modifier = Modifier.fillMaxSize(),
                    )
                    comingUp is UiState.Error -> PullScrollable {
                        ErrorView(
                            failure = (comingUp as UiState.Error).failure,
                            onRetry = comingUpViewModel::refresh,
                        )
                    }
                    else -> SkeletonList(posterWidth = 42.dp)
                }
            }
            return@Scaffold
        }
        PullToRefresh(
            state = upNext,
            onRefresh = viewModel::refresh,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            // An empty list on its way to being read again is still empty.
            val content = upNext.contentOrNull()?.takeIf { it.isNotEmpty() }
            // From the first episode marked: before that, what there is to be
            // notified about is not there yet.
            val context = LocalContext.current
            val card = notificationAskCard(
                ready = remember(content) { content != null && reviewPrompt(context).hasRecorded() },
                snackbar = snackbarHostState,
            )
            when {
                content != null -> UpNextShelves(
                    entries = content,
                    card = card,
                    wrap = wrap,
                    onDismissWrap = viewModel::dismissWrap,
                    marking = marking,
                    onOpen = { onOpenTitle(TitleId(it.titleId)) },
                    onMarkWatched = viewModel::markWatched,
                    onSetAside = viewModel::setAside,
                    onOpenLibrary = onOpenLibrary,
                    modifier = Modifier.fillMaxSize(),
                )

                upNext is UiState.Loading || filling -> SkeletonList(posterWidth = 64.dp)

                upNext is UiState.Error -> PullScrollable {
                    ErrorView(
                        failure = (upNext as UiState.Error).failure,
                        onRetry = viewModel::refresh,
                    )
                }

                else -> EmptyUpNext(
                    onOpenTitle = onOpenTitle,
                    onOpenSearch = onOpenSearch,
                    onBringHistory = { bringingHistory = true },
                    reading = upNext is UiState.Refreshing,
                    // Last month's wrap still shows with nothing on the go.
                    top = wrap?.let {
                        {
                            MonthlyWrapCard(it, onDismiss = viewModel::dismissWrap, modifier = Modifier.padding(16.dp))
                        }
                    },
                )
            }
        }
    }
}

/** Up next or Coming up, as a two-segment switch under the title. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SectionPicker(section: HomeSection, onSelect: (HomeSection) -> Unit, modifier: Modifier = Modifier) {
    val options = listOf(
        HomeSection.UP_NEXT to R.string.title_up_next,
        HomeSection.COMING_UP to R.string.title_coming_up,
    )
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (option, label) ->
            SegmentedButton(
                selected = section == option,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
            ) {
                Text(stringResource(label))
            }
        }
    }
}

/** Coming up's layout: list, week or month, from the top bar. */
@Composable
private fun LayoutMenu(layout: ComingUpLayout, onSelect: (ComingUpLayout) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val icon = when (layout) {
        ComingUpLayout.LIST -> Icons.AutoMirrored.Outlined.ViewList
        ComingUpLayout.WEEK -> Icons.Outlined.CalendarViewWeek
        ComingUpLayout.MONTH -> Icons.Outlined.CalendarMonth
    }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(icon, contentDescription = stringResource(R.string.coming_up_show_as))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(
                ComingUpLayout.LIST to R.string.coming_up_layout_list,
                ComingUpLayout.WEEK to R.string.coming_up_layout_week,
                ComingUpLayout.MONTH to R.string.coming_up_layout_month,
            ).forEach { (option, label) ->
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    onClick = {
                        onSelect(option)
                        open = false
                    },
                    trailingIcon = {
                        if (option == layout) Icon(Icons.Outlined.Check, contentDescription = null)
                    },
                    modifier = Modifier.semantics { selected = option == layout },
                )
            }
        }
    }
}

/** How many series get a large card: enough to swipe through, few enough that the queue is in reach. */
private const val HERO_COUNT = 5

/** Slow enough to see one episode make way for the next. */
private const val EPISODE_FADE_MILLIS = 350

/** How often an open Up Next re-reads itself, to pick up server-side syncs. */
private const val QUIET_REFRESH_MILLIS = 120_000L

/**
 * The series most recently watched as a row of large episode stills to swipe
 * through, then the rest as a compact queue in one card. Artwork first,
 * because people find a show by its picture faster than by its name, and the
 * still is of the very episode the card offers.
 */
@Composable
private fun UpNextShelves(
    entries: List<UpNextResponse>,
    card: (@Composable (Modifier) -> Unit)?,
    wrap: MonthlyWrapResponse?,
    onDismissWrap: () -> Unit,
    marking: Set<Long>,
    onOpen: (UpNextResponse) -> Unit,
    onMarkWatched: (UpNextResponse, UsageEvent.EpisodeSource) -> Unit,
    onSetAside: (UpNextResponse, UpdateWatchlistItem.Status) -> Unit,
    onOpenLibrary: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hero = entries.take(HERO_COUNT)
    val queue = entries.drop(HERO_COUNT)

    LazyColumn(
        state = rememberListStateBelow(card),
        modifier = modifier,
        contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp),
    ) {
        if (card != null) {
            item(key = "notifications") { card(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
        }
        // Last month in one card, in a month's first week (#257).
        if (wrap != null) {
            item(key = "wrap") {
                MonthlyWrapCard(wrap, onDismiss = onDismissWrap, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
        item(key = "hero-title") {
            ShelfTitle(
                text = stringResource(R.string.shelf_continue_watching),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        item(key = "hero") {
            // One card and a slice of the next, so it is plain that the row
            // scrolls; capped, so a tablet or landscape phone does not get a
            // card taller than the screen. Measured here because
            // fillParentMaxWidth ignores any cap put before it.
            BoxWithConstraints {
                val share = if (hero.size == 1) 1f else 0.84f
                val cardWidth = min((maxWidth - 32.dp) * share, 480.dp)
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(hero, key = { it.titleId }) { entry ->
                        UpNextHeroCard(
                            entry = entry,
                            done = entry.nextEpisodeId in marking,
                            onOpen = { onOpen(entry) },
                            onMarkWatched = { onMarkWatched(entry, UsageEvent.EpisodeSource.UP_NEXT) },
                            onSetAside = { onSetAside(entry, it) },
                            // A finished series leaves where it can be seen.
                            modifier = Modifier.animateItem().width(cardWidth),
                        )
                    }
                }
            }
        }
        if (queue.isNotEmpty()) {
            item(key = "queue-title") {
                ShelfTitle(
                    text = stringResource(R.string.shelf_your_queue),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp),
                )
            }
            itemsIndexed(queue, key = { _, entry -> entry.titleId }) { index, entry ->
                UpNextQueueRow(
                    entry = entry,
                    done = entry.nextEpisodeId in marking,
                    first = index == 0,
                    last = index == queue.lastIndex,
                    onOpen = { onOpen(entry) },
                    onMarkWatched = { onMarkWatched(entry, UsageEvent.EpisodeSource.UP_NEXT) },
                    onSetAside = { onSetAside(entry, it) },
                    onSwiped = { onMarkWatched(entry, UsageEvent.EpisodeSource.SWIPE) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
        // A full list may not be all there is, and a series missing from it
        // without a word looks forgotten (#512).
        if (entries.size >= UP_NEXT_LIMIT) {
            item(key = "more") { MoreInLibrary(onOpenLibrary, Modifier.animateItem()) }
        }
    }
}

/** Where the series are that Up Next has no room for. */
@Composable
private fun MoreInLibrary(onOpenLibrary: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.up_next_more, UP_NEXT_LIMIT),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        TextButton(onClick = onOpenLibrary) { Text(stringResource(R.string.up_next_open_library)) }
    }
}

/**
 * One series as a large card: the next episode's still, the series and the
 * episode over its darkened lower edge (below it with large text), a strip of
 * progress along the bottom,
 * and the button that records the episode.
 */
@Composable
private fun UpNextHeroCard(
    entry: UpNextResponse,
    done: Boolean,
    onOpen: () -> Unit,
    onMarkWatched: () -> Unit,
    onSetAside: (UpdateWatchlistItem.Status) -> Unit,
    modifier: Modifier = Modifier,
) {
    val markLabel = stringResource(R.string.cd_mark_next_episode, EpisodePlace.spoken(entry.nextEpisodeCode, LocalResources.current), entry.primaryTitle)
    val watched = entry.watchedWith(done)
    var menu by remember { mutableStateOf(false) }
    val asides = setAsides(entry, onSetAside)
    RowCard(
        onClick = onOpen,
        modifier = modifier.markAction(enabled = !done, label = markLabel, more = asides, onAction = onMarkWatched),
        onLongClick = { menu = true },
        onLongClickLabel = stringResource(R.string.up_next_menu),
    ) {
        Box {
            UpNextMenu(entry, open = menu, done = done, asides = asides, onMarkWatched = onMarkWatched) { menu = false }
            // The next episode fades in over the last one, so the change is
            // seen: the same series on a card that merely blinked read as
            // nothing having happened (#414).
            val episode = updateTransition(entry, label = "next episode")
            episode.AnimatedContent(
                contentKey = { it.nextEpisodeId },
                transitionSpec = {
                    fadeIn(tween(EPISODE_FADE_MILLIS)) togetherWith ExitTransition.KeepUntilTransitionsFinished
                },
            ) { shown -> HeroEpisode(shown, done = done || shown.nextEpisodeId != entry.nextEpisodeId) }
            CheckCircleButton(
                filled = true,
                done = done,
                leaving = episode.currentState.nextEpisodeId != episode.targetState.nextEpisodeId,
                label = markLabel,
                onClick = onMarkWatched,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(12.dp),
            )
        }
        if (entry.airedEpisodes > 0) {
            val progressLabel = pluralStringResource(
                R.plurals.cd_progress,
                entry.airedEpisodes,
                watched,
                entry.airedEpisodes,
            )
            ProgressStrip(
                fraction = watched.toFloat() / entry.airedEpisodes,
                modifier = Modifier.semantics { contentDescription = progressLabel },
            )
        }
    }
}

/** The two ways off Up Next. None with a server that does not say which library entry it is. */
@Composable
private fun setAsides(
    entry: UpNextResponse,
    onSetAside: (UpdateWatchlistItem.Status) -> Unit,
): List<Pair<String, () -> Unit>> = if (entry.libraryItemId == null) emptyList() else listOf(
    stringResource(R.string.action_put_on_hold) to { onSetAside(UpdateWatchlistItem.Status.ON_HOLD) },
    stringResource(R.string.action_drop) to { onSetAside(UpdateWatchlistItem.Status.DROPPED) },
)

/** The long-press menu of an Up Next series (#461), as on iOS. */
@Composable
private fun UpNextMenu(
    entry: UpNextResponse,
    open: Boolean,
    done: Boolean,
    asides: List<Pair<String, () -> Unit>>,
    onMarkWatched: () -> Unit,
    onClose: () -> Unit,
) {
    val resources = LocalResources.current
    val heard = stringResource(R.string.action_mark_episode_watched, EpisodePlace.spoken(entry.nextEpisodeCode, resources))
    DropdownMenu(expanded = open, onDismissRequest = onClose) {
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(R.string.action_mark_episode_watched, EpisodePlace.short(entry.nextEpisodeCode, resources)),
                    modifier = Modifier.clearAndSetSemantics { contentDescription = heard },
                )
            },
            leadingIcon = { Icon(Icons.Outlined.CheckCircle, contentDescription = null) },
            enabled = !done,
            onClick = {
                onClose()
                onMarkWatched()
            },
        )
        asides.forEachIndexed { index, (label, setAside) ->
            DropdownMenuItem(
                text = { Text(label) },
                leadingIcon = {
                    Icon(if (index == 0) Icons.Outlined.PauseCircle else Icons.Outlined.Cancel, contentDescription = null)
                },
                onClick = {
                    onClose()
                    setAside()
                },
            )
        }
    }
}

/** What the large card says about its episode: the still, its place, its name. */
@Composable
private fun HeroEpisode(entry: UpNextResponse, done: Boolean) {
    // Large words would reach above the scrim: below the still instead.
    val below = LocalDensity.current.fontScale >= 1.3f
    // The next episode fades in over the last one, which must not show through
    // the words.
    Column(Modifier.background(MaterialTheme.colorScheme.card)) {
        HeroStill(entry, done, words = !below)
        if (below) {
            Column(
                // Clear of the round button in the card's corner.
                modifier = Modifier.padding(start = 14.dp, top = 12.dp, end = 72.dp, bottom = 14.dp).heightIn(min = 48.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                HeroWords(
                    entry,
                    title = MaterialTheme.colorScheme.onSurface,
                    episode = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
                val left = entry.leftWith(done)
                if (left > 0) {
                    Text(
                        text = pluralStringResource(R.plurals.episodes_left, left, left),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        // The progress strip says as much.
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
                if (entry.isNew()) TagLabel(stringResource(R.string.badge_new))
            }
        }
    }
}

/** The still of the next episode with its place, and with [words] the names over a scrim. */
@Composable
private fun HeroStill(entry: UpNextResponse, done: Boolean, words: Boolean) {
    Box {
        Still(url = entry.nextEpisodeStillUrl, fallbackUrl = entry.posterUrl, title = entry.primaryTitle)
        if (words) {
            // Dark enough behind both lines for white text on any still.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0.25f to Color.Transparent,
                            0.6f to Color.Black.copy(alpha = 0.7f),
                            1f to Color.Black.copy(alpha = 0.85f),
                        ),
                    ),
            )
            HeroWords(
                entry,
                title = Color.White,
                episode = Color.White.copy(alpha = 0.85f),
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 14.dp, end = 72.dp, bottom = 14.dp),
            )
        }
        Row(
            modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val resources = LocalResources.current
            val place = EpisodePlace.short(entry.nextEpisodeCode, resources)
            val spoken = EpisodePlace.spoken(entry.nextEpisodeCode, resources)
            val left = entry.leftWith(done)
            Text(
                // Large words go under the still, with the rest.
                text = if (left > 0 && words) "$place · ${pluralStringResource(R.plurals.episodes_left, left, left)}" else place,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier
                    .weight(1f, fill = false)
                    // Said once, in the episode name line, not twice. With no
                    // name there is no such line, so the badge says it. How
                    // many are left, the progress strip says.
                    .clearAndSetSemantics { if (entry.nextEpisodeName == null) contentDescription = spoken }
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            if (entry.isNew() && words) {
                TagLabel(stringResource(R.string.badge_new), color = Color.Black, background = Color.White)
            }
        }
    }
}

/** The series and the name of its next episode. */
@Composable
private fun HeroWords(entry: UpNextResponse, title: Color, episode: Color, maxLines: Int, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            text = entry.primaryTitle,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = title,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
        // The code is on the badge in the corner, so this line only
        // names the episode; TalkBack still hears code and name.
        entry.nextEpisodeName?.let { name ->
            val episodeLine = queueEpisodeLine(entry, LocalResources.current, spoken = true)
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                color = episode,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { contentDescription = episodeLine },
            )
        }
    }
}

/**
 * One series in the queue under the cards: a small poster, the episode, how
 * far in, and the same Mark watched button, outlined. The rows share one card,
 * so only the first and last round their outer corners.
 */
@Composable
private fun UpNextQueueRow(
    entry: UpNextResponse,
    done: Boolean,
    first: Boolean,
    last: Boolean,
    onOpen: () -> Unit,
    onMarkWatched: () -> Unit,
    onSetAside: (UpdateWatchlistItem.Status) -> Unit,
    onSwiped: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val watched = entry.watchedWith(done)
    val markLabel = stringResource(R.string.cd_mark_next_episode, EpisodePlace.spoken(entry.nextEpisodeCode, LocalResources.current), entry.primaryTitle)
    var menu by remember { mutableStateOf(false) }
    val asides = setAsides(entry, onSetAside)
    val corner = 18.dp
    val shape = RoundedCornerShape(
        topStart = if (first) corner else 0.dp,
        topEnd = if (first) corner else 0.dp,
        bottomStart = if (last) corner else 0.dp,
        bottomEnd = if (last) corner else 0.dp,
    )
    // A swipe from the start edge marks the episode too, through the same
    // call as the button, so it gets the same undo snackbar.
    SwipeToMark(
        enabled = !done,
        onSwipe = onSwiped,
        shape = shape,
        modifier = modifier.padding(horizontal = 16.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(MaterialTheme.colorScheme.card)
                .combinedClickable(
                    onClick = onOpen,
                    onLongClick = { menu = true },
                    onLongClickLabel = stringResource(R.string.up_next_menu),
                )
                .markAction(enabled = !done, label = markLabel, more = asides, onAction = onMarkWatched),
        ) {
            UpNextMenu(entry, open = menu, done = done, asides = asides, onMarkWatched = onMarkWatched) { menu = false }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Poster(url = entry.posterUrl, title = entry.primaryTitle, modifier = Modifier.width(48.dp))

                Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    // With large text the tag goes under the name, which it
                    // would leave no room for.
                    val large = LocalDensity.current.fontScale >= 1.3f
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = entry.primaryTitle,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = TitleRowMetrics.titleMaxLines(),
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (entry.isNew() && !large) {
                            TagLabel(stringResource(R.string.badge_new), Modifier.padding(start = 8.dp))
                        }
                    }
                    if (entry.isNew() && large) {
                        TagLabel(stringResource(R.string.badge_new), Modifier.padding(vertical = 4.dp))
                    }
                    // Read short, heard in full (#381).
                    val heard = queueEpisodeLine(entry, LocalResources.current, spoken = true)
                    Text(
                        text = queueEpisodeLine(entry, LocalResources.current),
                        modifier = Modifier.clearAndSetSemantics { contentDescription = heard },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Always laid out, hidden when there is nothing to count,
                    // so every queue row is the same height.
                    val progressLabel = pluralStringResource(
                        R.plurals.cd_progress,
                        entry.airedEpisodes,
                        watched,
                        entry.airedEpisodes,
                    )
                    val hasProgress = entry.airedEpisodes > 0
                    val left = entry.leftWith(done)
                    Row(modifier = Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        LinearProgressIndicator(
                            progress = { if (hasProgress) watched.toFloat() / entry.airedEpisodes else 0f },
                            modifier = Modifier
                                .weight(1f)
                                .alpha(if (hasProgress) 1f else 0f)
                                .then(
                                    if (hasProgress) Modifier.semantics { contentDescription = progressLabel }
                                    else Modifier.clearAndSetSemantics {},
                                ),
                        )
                        Text(
                            text = pluralStringResource(R.plurals.episodes_left, left, left),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = TitleRowMetrics.TABULAR_DIGITS),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .alpha(if (left > 0) 1f else 0f)
                                // The bar beside it says as much.
                                .clearAndSetSemantics {},
                        )
                    }
                }

                CheckCircleButton(
                    filled = false,
                    done = done,
                    label = markLabel,
                    onClick = onMarkWatched,
                )
            }
            if (!last) {
                HorizontalDivider(modifier = Modifier.padding(start = 72.dp))
            }
        }
    }
}

private fun queueEpisodeLine(entry: UpNextResponse, resources: Resources, spoken: Boolean = false): String = buildString {
    append(
        if (spoken) EpisodePlace.spoken(entry.nextEpisodeCode, resources)
        else EpisodePlace.short(entry.nextEpisodeCode, resources),
    )
    entry.nextEpisodeName?.let { append(" · $it") }
}

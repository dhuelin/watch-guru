package dev.huelin.watchguru.ui.detail

import androidx.compose.material.icons.outlined.Share
import dev.huelin.watchguru.ui.components.askForRating
import dev.huelin.watchguru.ui.components.scoreText
import dev.huelin.watchguru.ui.notifications.rememberNotificationPermission
import dev.huelin.watchguru.ui.components.RoomySnackbarHost
import androidx.compose.foundation.background
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.CastMemberResponse
import dev.huelin.watchguru.api.models.EpisodeResponse
import dev.huelin.watchguru.api.models.SeasonsResponse
import dev.huelin.watchguru.api.models.TitleProgress
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.data.EpisodePlace
import dev.huelin.watchguru.ui.components.Backdrop
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.GestureTipCard
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.ConfirmDialog
import dev.huelin.watchguru.ui.components.RefusedSnackbar
import dev.huelin.watchguru.ui.components.WatchedDialog
import dev.huelin.watchguru.ui.components.WatchedQuestion
import dev.huelin.watchguru.ui.components.ReloadOnReturn
import dev.huelin.watchguru.ui.components.TitleDetailSkeleton
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.confirm
import dev.huelin.watchguru.ui.components.rememberGestureTip
import dev.huelin.watchguru.ui.lists.AddToListAction
import dev.huelin.watchguru.ui.social.RecommendAction
import dev.huelin.watchguru.ui.social.FriendsWatched
import dev.huelin.watchguru.ui.social.TitleQuizzes
import dev.huelin.watchguru.ui.sync.OnNetworkReturn
import java.time.LocalDate
import kotlin.math.roundToInt
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarDuration
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import dev.huelin.watchguru.data.UsageEvent
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TitleDetailScreen(
    onBack: () -> Unit,
    onOpenQuiz: (Long) -> Unit = {},
    onOpenQuizzes: (Long) -> Unit = {},
    onWriteQuiz: (Long) -> Unit = {},
    onOpenUser: (String) -> Unit = {},
    viewModel: TitleDetailViewModel = hiltViewModel(),
) {
    val title by viewModel.title.collectAsStateWithLifecycle()
    val cast by viewModel.cast.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val marking by viewModel.marking.collectAsStateWithLifecycle()
    val adding by viewModel.adding.collectAsStateWithLifecycle()
    val refused by viewModel.refused.collectAsStateWithLifecycle()
    val seasons by viewModel.seasons.collectAsStateWithLifecycle()
    val selectedSeason by viewModel.selectedSeason.collectAsStateWithLifecycle()
    val filmLog by viewModel.filmLog.collectAsStateWithLifecycle()
    val notifyNewEpisodes by viewModel.notifyNewEpisodes.collectAsStateWithLifecycle()
    val myServices by viewModel.myServices.collectAsStateWithLifecycle()
    val loggedEpisode by viewModel.loggedEpisode.collectAsStateWithLifecycle()
    // Shown on a series with an episode to swipe (#336).
    val episodeTip = rememberGestureTip(
        UsageEvent.Tip.EPISODES,
        ready = seasons?.seasons.orEmpty().any { season -> season.episodes.any { it.aired } },
    )

    // A film rated high (#430). A moment later, so that somebody still choosing
    // between the stars is not interrupted; leaving the screen or another
    // rating calls it off.
    val filmRatedHigh by viewModel.filmRatedHigh.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(filmRatedHigh) {
        val moment = filmRatedHigh ?: return@LaunchedEffect
        try {
            delay(2.seconds)
        } finally {
            viewModel.filmRatedHighSeen(moment)
        }
        askForRating(context, lifecycle)
    }

    val catchUpOffer by viewModel.catchUpOffer.collectAsStateWithLifecycle()
    // By id, so the sheet reads the current state from the list and a mark
    // made in it shows at once.
    var openEpisodeId by rememberSaveable { mutableStateOf(viewModel.linkedEpisodeId) }

    val snackbar = remember { SnackbarHostState() }

    val permission = rememberNotificationPermission(snackbar)

    // The first mark puts a series in the library, further up the page than
    // where it was made (#491). Before the offer below, which waits its turn.
    val added by viewModel.added.collectAsStateWithLifecycle()
    val addedMessage = added?.let { stringResource(R.string.snackbar_added_to_library, it.title) }
    LaunchedEffect(added) {
        val news = added ?: return@LaunchedEffect
        snackbar.showSnackbar(addedMessage.orEmpty())
        viewModel.addedShown(news)
    }

    // A snackbar rather than a dialog: someone who skipped a recap on purpose
    // should be able to ignore it. Keyed on the offer, so ticking another
    // episode replaces the question rather than queueing a second one.
    val markWatchedLabel = stringResource(R.string.action_mark)
    val catchUpMessage = catchUpOffer?.let {
        pluralStringResource(R.plurals.catch_up_offer, it.earlier, it.earlier, EpisodePlace.short(it.code, LocalResources.current))
    }
    LaunchedEffect(catchUpOffer) {
        val offer = catchUpOffer ?: return@LaunchedEffect
        try {
            val result = snackbar.showSnackbar(
                message = catchUpMessage.orEmpty(),
                actionLabel = markWatchedLabel,
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) viewModel.acceptCatchUp(offer)
        } finally {
            // Also when the screen is left or rotated mid-offer: the question
            // was asked once, and coming back should not ask it again.
            viewModel.dismissCatchUp(offer)
        }
    }

    // Several episodes marked with one tap: how many, and the way back (#415).
    val marked by viewModel.marked.collectAsStateWithLifecycle()
    val markedMessage = marked?.let {
        val words = pluralStringResource(R.plurals.snackbar_marked_episodes, it.ids.size, it.ids.size, it.title)
        if (it.added) stringResource(R.string.snackbar_marked_and_added, words) else words
    }
    val undoLabel = stringResource(R.string.action_undo)
    LaunchedEffect(marked) {
        val offer = marked ?: return@LaunchedEffect
        val result = snackbar.showSnackbar(
            message = markedMessage.orEmpty(),
            actionLabel = undoLabel,
            withDismissAction = true,
            duration = SnackbarDuration.Long,
        )
        // Only once it has been read or used, not when the screen went away
        // under it (turned, unfolded): the offer comes back with the screen.
        if (result == SnackbarResult.ActionPerformed) viewModel.undo(offer) else viewModel.undoShown(offer)
    }

    RefusedSnackbar(refused, snackbar, onTold = viewModel::refusalShown)

    // What could not be read in a tunnel is read on the way out of it.
    ReloadOnReturn(viewModel::makeUpForReads)
    OnNetworkReturn(viewModel::makeUpForReads)

    // The last copy seen stays as a fallback, so a season list that fails to
    // reload does not make the sheet vanish under the user's finger.
    var lastOpenEpisode by remember { mutableStateOf<EpisodeResponse?>(null) }
    val openEpisode = openEpisodeId?.let { id ->
        seasons?.seasons.orEmpty().asSequence().flatMap { it.episodes }.firstOrNull { it.id == id }
            ?: lastOpenEpisode?.takeIf { it.id == id }
    }
    LaunchedEffect(openEpisode) { if (openEpisode != null) lastOpenEpisode = openEpisode }
    val openTitle = (title as? UiState.Content)?.value

    // What is asked first (#415): one tap would change more than can be seen.
    var askWatched by rememberSaveable { mutableStateOf<Long?>(null) }
    askWatched?.takeIf { openTitle != null }?.let { itemId ->
        WatchedDialog(
            question = WatchedQuestion(1, openTitle?.primaryTitle.orEmpty(), viewModel.episodesLeft()),
            onConfirm = { viewModel.setStatus(itemId, UpdateWatchlistItem.Status.COMPLETED) },
            onDismiss = { askWatched = null },
        )
    }
    var askRemoval by rememberSaveable { mutableStateOf<Long?>(null) }
    askRemoval?.takeIf { openTitle != null }?.let { itemId ->
        ConfirmDialog(
            title = stringResource(R.string.remove_from_library_question, openTitle?.primaryTitle.orEmpty()),
            text = stringResource(R.string.remove_from_library_message),
            action = stringResource(R.string.action_remove_from_library),
            onConfirm = { viewModel.removeFromLibrary(itemId) },
            onDismiss = { askRemoval = null },
            destructive = true,
        )
    }
    var askSeason by rememberSaveable { mutableStateOf<Int?>(null) }
    val seasonCount = seasons?.seasons.orEmpty().firstOrNull { it.seasonNumber == askSeason }
        ?.episodes.orEmpty().count { it.watched }
    askSeason?.takeIf { seasonCount > 0 }?.let { number ->
        ConfirmDialog(
            title = if (number == 0) {
                pluralStringResource(R.plurals.specials_unwatched_question, seasonCount, seasonCount)
            } else {
                pluralStringResource(R.plurals.season_unwatched_question, seasonCount, seasonCount, number)
            },
            text = stringResource(R.string.season_unwatched_message),
            action = stringResource(R.string.action_mark_unwatched),
            onConfirm = { viewModel.unmarkSeason(number) },
            onDismiss = { askSeason = null },
            destructive = true,
        )
    }
    val sheetOpen = (openEpisode != null && openTitle != null) || loggedEpisode != null

    // The name moves into the bar once the one on the page has gone under it.
    val scroll = rememberScrollState()
    var barHeight by remember { mutableIntStateOf(0) }
    var nameBottom by remember { mutableIntStateOf(Int.MAX_VALUE) }
    val nameIsGone by remember { derivedStateOf { scroll.value > nameBottom - barHeight } }

    Scaffold(
        // An open sheet covers this one, and shows the message itself.
        snackbarHost = { if (!sheetOpen) RoomySnackbarHost(snackbar) },
        topBar = {
            TitleTopBar(
                onBack = onBack,
                modifier = Modifier.onSizeChanged { barHeight = it.height },
                name = openTitle?.primaryTitle.orEmpty(),
                showsName = nameIsGone,
                scrolled = { scroll.value },
                actions = {
                    openTitle?.let {
                        // Custom lists (#256), beside Recommend.
                        AddToListAction()
                        RecommendAction(titleName = it.primaryTitle, snackbar = snackbar)
                        // Last, as on iOS (#466).
                        titleUrl(it.titleType, it.providerId)?.let { url ->
                            IconButton(onClick = { shareTitle(context, url, it.primaryTitle) }) {
                                Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.stats_share))
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        when (val state = title) {
            is UiState.Loading, is UiState.Refreshing -> TitleDetailSkeleton(
                modifier = Modifier.underTheBar(padding),
                backdropHeight = backdropHeight(padding),
            )

            is UiState.Error -> ErrorView(
                failure = state.failure,
                modifier = Modifier.padding(padding),
                onRetry = viewModel::load,
            )

            is UiState.Content -> TitleDetailContent(
                title = state.value,
                progress = progress,
                marking = marking,
                adding = adding,
                seasons = seasons,
                selectedSeason = selectedSeason,
                filmLog = filmLog,
                onLogFilm = viewModel::logFilmWatched,
                onDismissFilmLog = viewModel::clearFilmLog,
                onAddToLibrary = { viewModel.addToLibrary(state.value) },
                onStatus = { itemId, status ->
                    // Asked without a number while that is not known.
                    val left = viewModel.episodesLeft()
                    if (status == UpdateWatchlistItem.Status.COMPLETED && (left == null || left > 1)) {
                        askWatched = itemId
                    } else {
                        viewModel.setStatus(itemId, status)
                    }
                },
                onRating = viewModel::setRating,
                onRemoveFromLibrary = { askRemoval = it },
                onMarkNext = viewModel::markNextEpisodeWatched,
                onSelectSeason = viewModel::selectSeason,
                onToggleEpisode = { episode ->
                    viewModel.toggleEpisode(episode.id, episode.watched)
                },
                onMarkUpTo = { episode -> viewModel.markUpTo(episode.id) },
                onMarkSeason = viewModel::markSeason,
                onUnmarkSeason = { askSeason = it },
                onOpenEpisode = { episode -> openEpisodeId = episode.id },
                onEpisodeGesture = episodeTip::used,
                episodeTip = {
                    GestureTipCard(
                        state = episodeTip,
                        title = stringResource(R.string.tip_episodes_title),
                        message = stringResource(R.string.tip_episodes_message),
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                },
                // On only when it can ring: Android's permission counts too.
                notifyNewEpisodes = notifyNewEpisodes?.let { it && permission.allowed },
                onNotifyNewEpisodes = { on ->
                    if (on) permission.ask { viewModel.setNotifyNewEpisodes(true) }
                    else viewModel.setNotifyNewEpisodes(false)
                },
                myServices = myServices,
                cast = cast,
                quizzes = {
                    FriendsWatched(onOpenUser = onOpenUser, modifier = Modifier.padding(top = 28.dp))
                    TitleQuizzes(
                        onOpenQuiz = onOpenQuiz,
                        onOpenAll = onOpenQuizzes,
                        onWrite = onWriteQuiz,
                        modifier = Modifier.padding(top = 24.dp),
                    )
                },
                scroll = scroll,
                backdropHeight = backdropHeight(padding),
                onNamePlaced = { nameBottom = it },
                modifier = Modifier.underTheBar(padding),
            )

            UiState.Empty -> Unit
        }
    }

    if (openEpisode != null && openTitle != null) {
        EpisodeDetailSheet(
            episode = openEpisode,
            seriesTitle = openTitle.primaryTitle,
            posterUrl = openTitle.posterUrl,
            onToggleWatched = { viewModel.toggleEpisode(openEpisode.id, openEpisode.watched, offerCatchUp = false) },
            onDismiss = { openEpisodeId = null },
            snackbar = snackbar,
        )
    }

    loggedEpisode?.let { logged ->
        LogSheet(
            logged = logged,
            marking = marking,
            onReview = viewModel::editReview,
            onSaveReview = viewModel::saveReview,
            onMarkNext = viewModel::markNextEpisodeWatched,
            onDismiss = viewModel::dismissLoggedEpisode,
            posterUrl = openTitle?.posterUrl,
            snackbar = snackbar,
        )
    }
}

@Composable
private fun TitleDetailContent(
    title: TitleResponse,
    progress: TitleProgress?,
    marking: Boolean,
    adding: TitleDetailViewModel.Adding,
    seasons: SeasonsResponse?,
    selectedSeason: Int?,
    filmLog: TitleDetailViewModel.FilmLog?,
    onLogFilm: (LocalDate) -> Unit,
    onDismissFilmLog: () -> Unit,
    onAddToLibrary: () -> Unit,
    onStatus: (Long, UpdateWatchlistItem.Status) -> Unit,
    onRating: (Long, Int?) -> Unit,
    onRemoveFromLibrary: (Long) -> Unit,
    onMarkNext: () -> Unit,
    onSelectSeason: (Int) -> Unit,
    onToggleEpisode: (EpisodeResponse) -> Unit,
    onMarkUpTo: (EpisodeResponse) -> Unit,
    onMarkSeason: (Int) -> Unit,
    onUnmarkSeason: (Int) -> Unit,
    onOpenEpisode: (EpisodeResponse) -> Unit,
    onEpisodeGesture: () -> Unit,
    episodeTip: @Composable () -> Unit,
    notifyNewEpisodes: Boolean?,
    onNotifyNewEpisodes: (Boolean) -> Unit,
    myServices: Set<Long>,
    quizzes: @Composable () -> Unit,
    scroll: ScrollState,
    backdropHeight: Dp,
    /** Where the name on the page ends, in pixels from the top of the page. */
    onNamePlaced: (Int) -> Unit,
    modifier: Modifier = Modifier,
    cast: List<CastMemberResponse> = emptyList(),
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scroll),
    ) {
        DetailHeader(title, backdropHeight, onNamePlaced)

        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            // Status, rating, or Add -- one block, placed by whether the title
            // is in the library yet.
            val libraryEntry: @Composable (Modifier) -> Unit = { entryModifier ->
                LibraryEntrySection(
                    title = title,
                    adding = adding,
                    onAdd = onAddToLibrary,
                    onStatus = onStatus,
                    onRating = onRating,
                    onRemove = onRemoveFromLibrary,
                    modifier = entryModifier,
                )
            }

            // Not in the library yet: Add comes first, before any action,
            // because whether it is in the library at all is the first thing
            // somebody arriving from the trending shelf needs to know.
            // (Progress is computed for any series, so the action block below
            // would otherwise come first.)
            if (title.library == null) libraryEntry(Modifier.padding(top = 20.dp))

            // The one action this screen exists for: logging the film, or the
            // next episode by name.
            if (title.titleType == TitleResponse.TitleType.MOVIE) {
                // A film is watched or it is not: there is no next episode to
                // offer, so this is the whole of its tracking, and without it
                // a film could reach the library but never the history.
                LogFilmWatched(
                    busy = marking,
                    outcome = filmLog,
                    onLog = onLogFilm,
                    onDismissOutcome = onDismissFilmLog,
                    modifier = Modifier.padding(top = 20.dp),
                )
            }

            if (progress != null && progress.airedEpisodes > 0) {
                EpisodeProgress(
                    progress = progress,
                    marking = marking,
                    onMarkNext = onMarkNext,
                    notifying = notifyNewEpisodes,
                    onNotifying = onNotifyNewEpisodes,
                    modifier = Modifier.padding(top = 20.dp),
                )
            } else {
                // No progress to sit beside (nothing aired yet): the switch on
                // its own. The only place a series can be muted; null means no
                // switch, as a setting that could not be read would be a guess.
                notifyNewEpisodes?.let { notifying ->
                    // One label for both, so the switch is announced by the same
                    // words that are printed beside it rather than as a bare "switch".
                    val label = stringResource(R.string.detail_notify_new_episodes)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = notifying,
                            onCheckedChange = onNotifyNewEpisodes,
                            modifier = Modifier.semantics { contentDescription = label },
                        )
                    }
                }
            }

            // When the next episode arrives, for a series still airing (#384).
            // Read on each pass, so the line moves on after midnight at the next recomposition.
            val today = LocalDate.now()
            val nextAiring = remember(seasons, today) { seasons?.seasons?.let { NextAiring.find(it, today) } }
            nextAiring?.let { NextAiringLine(it, Modifier.padding(top = 12.dp)) }

            // Status and rating, for a title already in the library.
            if (title.library != null) libraryEntry(Modifier.padding(top = 24.dp))

            // Before the overview: where it streams decides whether someone
            // watches tonight.
            WhereToWatch(
                offers = title.availability,
                checkedAt = title.availabilityCheckedAt,
                modifier = Modifier.padding(top = 24.dp),
                mine = myServices,
            )

            title.overview?.let {
                Text(
                    text = stringResource(R.string.detail_about),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .padding(top = 28.dp)
                        .semantics { heading() },
                )
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            if (cast.isNotEmpty()) CastRow(cast, modifier = Modifier.padding(top = 28.dp))

            // Friends who watched, then quizzes: after where to watch, before
            // the episodes, which for a long series would bury them.
            quizzes()

            // The episode list. This is the screen's real content for a series --
            // everything above it is context.
            seasons?.seasons?.takeIf { it.isNotEmpty() }?.let { list ->
                Text(
                    text = stringResource(R.string.title_episodes),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .padding(top = 24.dp, bottom = 4.dp)
                        .semantics { heading() },
                )
                SeasonEpisodes(
                    seasons = list,
                    selected = selectedSeason,
                    nextEpisodeId = progress?.nextEpisodeId,
                    fallbackStillUrl = title.backdropUrl ?: title.posterUrl,
                    onSelect = onSelectSeason,
                    onToggleEpisode = onToggleEpisode,
                    onMarkUpTo = onMarkUpTo,
                    onMarkSeason = onMarkSeason,
                    onUnmarkSeason = onUnmarkSeason,
                    onOpenEpisode = onOpenEpisode,
                    onEpisodeGesture = onEpisodeGesture,
                    tip = episodeTip,
                )
            }

            // Required by TMDB's terms of use wherever their data is shown.
            Text(
                text = stringResource(R.string.tmdb_attribution),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 32.dp, bottom = 24.dp),
            )
        }
    }
}

/**
 * A cinematic header: the backdrop (or the blurred poster when there is none)
 * across the top, up under the bar, the poster centred over its faded lower
 * edge, and the title, year, runtime and ratings centred under it on the plain
 * screen.
 *
 * Only the poster sits on the artwork. Text on a backdrop is only as legible
 * as the image behind it allows, and at a large font scale or with a long
 * title it would climb into the part the fade does not cover.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailHeader(title: TitleResponse, backdropHeight: Dp, onNamePlaced: (Int) -> Unit) {
    val overlap = 150.dp

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Backdrop(
            url = title.backdropUrl,
            fallbackUrl = title.posterUrl,
            modifier = Modifier.height(backdropHeight),
        )
        // Pulled up over the backdrop by laying the poster out shorter than it
        // is: an offset would move it but leave its whole height as a gap below.
        Poster(
            url = title.posterUrl,
            title = title.primaryTitle,
            modifier = Modifier
                .width(140.dp)
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val lift = overlap.roundToPx()
                    layout(placeable.width, placeable.height - lift) {
                        placeable.place(0, -lift)
                    }
                }
                .shadow(18.dp, RoundedCornerShape(8.dp)),
        )

        Text(
            text = title.primaryTitle,
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .onGloballyPositioned { onNamePlaced(it.positionInParent().y.roundToInt() + it.size.height) }
                .padding(start = 16.dp, end = 16.dp, top = 14.dp)
                .semantics { heading() },
        )

        // "2024 · 44 min", from whichever of the two are known.
        val facts = listOfNotNull(
            title.releaseDate?.year?.toString(),
            title.runtimeMinutes?.let { stringResource(R.string.detail_runtime_minutes, it) },
        )
        if (facts.isNotEmpty()) {
            Text(
                text = facts.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
            )
        }

        // Two rating sources, always labelled so they cannot be confused, and
        // each omitted entirely when absent rather than rendered as 0.0. The
        // database stores two decimal places, so 8.4 arrives as 8.40;
        // scoreText writes one.
        val ratings = listOfNotNull(
            title.providerRating?.let {
                stringResource(R.string.detail_rating_tmdb, scoreText(it))
            },
            title.imdbRating?.let {
                stringResource(R.string.detail_rating_imdb, scoreText(it))
            },
        )
        if (ratings.isNotEmpty()) {
            // Wraps onto a second line when large text would squeeze them.
            FlowRow(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ratings.forEach { label ->
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}

/**
 * Where the user is, and the single action that moves them forward.
 *
 * The whole product is judged on this button, so it is full width, names the
 * episode it records and sits straight under the header: people press it
 * repeatedly, on a sofa, one-handed. The bell beside it is the new-episode
 * switch, which used to be a row of its own further down.
 */
@Composable
private fun EpisodeProgress(
    progress: TitleProgress,
    marking: Boolean,
    onMarkNext: () -> Unit,
    notifying: Boolean?,
    onNotifying: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    // Hoisted: the semantics lambda below is not composable, so the label
    // it needs has to be resolved out here.
    val progressLabel = pluralStringResource(
        R.plurals.cd_progress,
        progress.airedEpisodes,
        progress.watchedEpisodes,
        progress.airedEpisodes,
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val nextCode = progress.nextEpisodeCode
            if (nextCode != null) {
                Button(
                    onClick = {
                        haptics.confirm()
                        onMarkNext()
                    },
                    enabled = !marking,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 54.dp),
                ) {
                    // A check, as on Up Next: this records a viewing, it does not play one.
                    Icon(Icons.Filled.Check, contentDescription = null)
                    // Read short, heard in full (#347).
                    val heard = stringResource(R.string.cd_mark_episode_watched, EpisodePlace.spoken(nextCode, LocalResources.current))
                    Text(
                        text = stringResource(R.string.cd_mark_episode_watched, EpisodePlace.short(nextCode, LocalResources.current)),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .semantics { contentDescription = heard },
                    )
                }
            } else {
                // Caught up is a real state and deserves saying, not an empty gap.
                Text(
                    text = stringResource(R.string.episode_all_caught_up),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }

            notifying?.let { on ->
                val label = stringResource(R.string.detail_notify_new_episodes)
                FilledTonalIconToggleButton(
                    checked = on,
                    onCheckedChange = onNotifying,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .size(54.dp)
                        .semantics { contentDescription = label },
                ) {
                    Icon(
                        imageVector = if (on) Icons.Filled.Notifications else Icons.Outlined.NotificationsNone,
                        contentDescription = null,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LinearProgressIndicator(
                progress = { progress.percentComplete / 100f },
                modifier = Modifier
                    .weight(1f)
                    .widthIn(min = 80.dp)
                    .semantics { contentDescription = progressLabel },
            )
            Text(
                text = pluralStringResource(
                    R.plurals.episode_progress,
                    progress.airedEpisodes,
                    progress.watchedEpisodes,
                    progress.airedEpisodes,
                ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(start = 10.dp)
                    .clearAndSetSemantics {},
            )
        }

        val nextName = progress.nextEpisodeName
        if (progress.nextEpisodeCode != null && nextName != null) {
            Text(
                text = stringResource(R.string.episode_next, nextName),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

package dev.huelin.watchguru.ui.detail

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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.EpisodeResponse
import dev.huelin.watchguru.api.models.SeasonsResponse
import dev.huelin.watchguru.api.models.TitleProgress
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.ui.components.Backdrop
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.social.RecommendAction
import dev.huelin.watchguru.ui.social.TitleQuizzes
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TitleDetailScreen(
    onBack: () -> Unit,
    onOpenQuiz: (Long) -> Unit = {},
    onOpenQuizzes: (Long) -> Unit = {},
    onWriteQuiz: (Long) -> Unit = {},
    viewModel: TitleDetailViewModel = hiltViewModel(),
) {
    val title by viewModel.title.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val marking by viewModel.marking.collectAsStateWithLifecycle()
    val seasons by viewModel.seasons.collectAsStateWithLifecycle()
    val expandedSeason by viewModel.expandedSeason.collectAsStateWithLifecycle()
    val filmLog by viewModel.filmLog.collectAsStateWithLifecycle()
    val notifyNewEpisodes by viewModel.notifyNewEpisodes.collectAsStateWithLifecycle()
    val myServices by viewModel.myServices.collectAsStateWithLifecycle()

    val snackbar = remember { SnackbarHostState() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text((title as? UiState.Content)?.value?.primaryTitle.orEmpty()) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    (title as? UiState.Content)?.value?.let { RecommendAction(titleName = it.primaryTitle, snackbar = snackbar) }
                },
            )
        },
    ) { padding ->
        when (val state = title) {
            is UiState.Loading, is UiState.Refreshing -> Column(
                modifier = Modifier.fillMaxSize().padding(padding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) { CircularProgressIndicator() }

            is UiState.Error -> ErrorView(
                failure = state.failure,
                modifier = Modifier.padding(padding),
                onRetry = viewModel::load,
            )

            is UiState.Content -> TitleDetailContent(
                title = state.value,
                progress = progress,
                marking = marking,
                seasons = seasons,
                expandedSeason = expandedSeason,
                filmLog = filmLog,
                onLogFilm = viewModel::logFilmWatched,
                onDismissFilmLog = viewModel::clearFilmLog,
                onAddToLibrary = { viewModel.addToLibrary(state.value) },
                onStatus = viewModel::setStatus,
                onRating = viewModel::setRating,
                onRemoveFromLibrary = viewModel::removeFromLibrary,
                onMarkNext = viewModel::markNextEpisodeWatched,
                onToggleSeason = viewModel::toggleSeason,
                onToggleEpisode = { episode ->
                    viewModel.toggleEpisode(episode.id, episode.watched)
                },
                onMarkUpTo = { episode -> viewModel.markUpTo(episode.id) },
                notifyNewEpisodes = notifyNewEpisodes,
                onNotifyNewEpisodes = viewModel::setNotifyNewEpisodes,
                myServices = myServices,
                quizzes = {
                    TitleQuizzes(
                        onOpenQuiz = onOpenQuiz,
                        onOpenAll = onOpenQuizzes,
                        onWrite = onWriteQuiz,
                        modifier = Modifier.padding(top = 24.dp),
                    )
                },
                modifier = Modifier.padding(padding),
            )

            UiState.Empty -> Unit
        }
    }
}

@Composable
private fun TitleDetailContent(
    title: TitleResponse,
    progress: TitleProgress?,
    marking: Boolean,
    seasons: SeasonsResponse?,
    expandedSeason: Int?,
    filmLog: TitleDetailViewModel.FilmLog?,
    onLogFilm: (LocalDate) -> Unit,
    onDismissFilmLog: () -> Unit,
    onAddToLibrary: () -> Unit,
    onStatus: (Long, UpdateWatchlistItem.Status) -> Unit,
    onRating: (Long, Int?) -> Unit,
    onRemoveFromLibrary: (Long) -> Unit,
    onMarkNext: () -> Unit,
    onToggleSeason: (Int) -> Unit,
    onToggleEpisode: (EpisodeResponse) -> Unit,
    onMarkUpTo: (EpisodeResponse) -> Unit,
    notifyNewEpisodes: Boolean?,
    onNotifyNewEpisodes: (Boolean) -> Unit,
    myServices: Set<Long>,
    quizzes: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        DetailHeader(title)

        Column(modifier = Modifier.padding(16.dp)) {
            // Before the tracking actions, because whether this is in the library
            // at all is the first thing somebody arriving from the trending shelf
            // needs to know.
            LibraryEntrySection(
                title = title,
                busy = marking,
                onAdd = onAddToLibrary,
                onStatus = onStatus,
                onRating = onRating,
                onRemove = onRemoveFromLibrary,
                modifier = Modifier.padding(top = 24.dp),
            )

            // A film is watched or it is not: there is no next episode to offer, so
            // this is the whole of its tracking, and without it a film could reach
            // the library but never the history.
            if (title.titleType == TitleResponse.TitleType.MOVIE) {
                LogFilmWatched(
                    busy = marking,
                    outcome = filmLog,
                    onLog = onLogFilm,
                    onDismissOutcome = onDismissFilmLog,
                    modifier = Modifier.padding(top = 24.dp),
                )
            }

            if (progress != null && progress.airedEpisodes > 0) {
                EpisodeProgress(
                    progress = progress,
                    marking = marking,
                    onMarkNext = onMarkNext,
                    modifier = Modifier.padding(top = 24.dp),
                )
            }

            // The only place a series can be muted. The settings screen lists what
            // the server holds a row for, and an un-muted series has no row, so it
            // can only undo what is done here.
            //
            // Null means no switch: a film has no next episode to be told about,
            // and a setting that could not be read would make this a guess.
            notifyNewEpisodes?.let { notifying ->
                // One label for both, so the switch is announced by the same words
                // that are printed beside it rather than as a bare "switch".
                val label = stringResource(R.string.detail_notify_new_episodes)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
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

            title.overview?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 24.dp),
                )
            }

            // Above the episode list: for a film this is the only action the
            // screen can offer, and for a series it is what someone does before
            // they start rather than after.
            WhereToWatch(
                offers = title.availability,
                checkedAt = title.availabilityCheckedAt,
                modifier = Modifier.padding(top = 24.dp),
                mine = myServices,
            )

            // After where to watch, before the episodes, which for a long
            // series would bury it.
            quizzes()

            // The episode list. This is the screen's real content for a series --
            // everything above it is context.
            seasons?.seasons?.takeIf { it.isNotEmpty() }?.let { list ->
                Text(
                    text = stringResource(R.string.title_episodes),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 24.dp, bottom = 4.dp),
                )
                list.forEach { season ->
                    SeasonSection(
                        season = season,
                        expanded = expandedSeason == season.seasonNumber,
                        marking = marking,
                        onToggle = { onToggleSeason(season.seasonNumber) },
                        onToggleEpisode = onToggleEpisode,
                        onMarkUpTo = onMarkUpTo,
                    )
                }
            }

            // Required by TMDB's terms of use wherever their data is shown.
            Text(
                text = stringResource(R.string.tmdb_attribution),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 32.dp),
            )
        }
    }
}

/**
 * The backdrop across the top, the poster overlapping its faded lower edge,
 * and the title and its details beside the poster on the plain screen.
 *
 * Only the poster sits on the artwork. Text on a backdrop is only as legible
 * as the image behind it allows, and at a large font scale or with a long
 * title it would climb into the part the fade does not cover. At the largest
 * font scales the details go under the poster instead of beside it, where a
 * column a third of the screen wide would hold two words a line.
 */
@Composable
private fun DetailHeader(title: TitleResponse) {
    val stacked = LocalDensity.current.fontScale >= 1.5f
    val overlap = 88.dp

    Column {
        Backdrop(url = title.backdropUrl)
        // Pulled up over the backdrop by laying the poster out shorter than it
        // is: an offset would move it but leave its whole height as a gap below.
        val poster = Modifier
            .width(120.dp)
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                val lift = overlap.roundToPx()
                layout(placeable.width, placeable.height - lift) {
                    placeable.place(0, -lift)
                }
            }
        val details: @Composable () -> Unit = {
            Text(title.primaryTitle, style = MaterialTheme.typography.headlineSmall)

            title.releaseDate?.let {
                Text("${it.year}", style = MaterialTheme.typography.bodyMedium)
            }
            title.runtimeMinutes?.let {
                Text(
                    text = stringResource(R.string.detail_runtime_minutes, it),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            // The database stores two decimal places, so 8.4 arrives as
            // 8.40; the trailing zero is noise on screen.
            // Two rating sources, always labelled so they cannot be
            // confused, and each omitted entirely when absent rather than
            // rendered as 0.0.
            title.providerRating?.let {
                Text(
                    text = stringResource(R.string.detail_rating_tmdb, it.stripTrailingZeros().toPlainString()),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            title.imdbRating?.let {
                Text(
                    text = stringResource(R.string.detail_rating_imdb, it.stripTrailingZeros().toPlainString()),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        if (stacked) {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Poster(url = title.posterUrl, title = title.primaryTitle, modifier = poster)
                Column(modifier = Modifier.padding(top = 12.dp)) { details() }
            }
        } else {
            Row(modifier = Modifier.padding(horizontal = 16.dp)) {
                Poster(url = title.posterUrl, title = title.primaryTitle, modifier = poster)
                Column(modifier = Modifier.padding(start = 16.dp, top = 12.dp)) { details() }
            }
        }
    }
}

/**
 * Where the user is, and the single action that moves them forward.
 *
 * The whole product is judged on this button. It is full width and reachable
 * without scrolling on a detail screen, because people press it repeatedly,
 * on a sofa, one-handed.
 */
@Composable
private fun EpisodeProgress(
    progress: TitleProgress,
    marking: Boolean,
    onMarkNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Hoisted: the semantics lambda below is not composable, so the label
    // it needs has to be resolved out here.
    val progressLabel = pluralStringResource(
        R.plurals.cd_progress,
        progress.airedEpisodes,
        progress.watchedEpisodes,
        progress.airedEpisodes,
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = pluralStringResource(
                R.plurals.episode_progress,
                progress.airedEpisodes,
                progress.watchedEpisodes,
                progress.airedEpisodes,
            ),
            style = MaterialTheme.typography.titleMedium,
        )

        LinearProgressIndicator(
            progress = { progress.percentComplete / 100f },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .semantics { contentDescription = progressLabel },
        )

        val nextCode = progress.nextEpisodeCode
        if (nextCode != null) {
            Text(
                // The episode is composed first and then put into the
                // sentence, rather than the sentence being built by appending
                // to a prefix: "Next:" does not come first in every language.
                text = stringResource(
                    R.string.episode_next,
                    buildString {
                        append(nextCode)
                        progress.nextEpisodeName?.let { append(" · $it") }
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 12.dp),
            )

            // The label names the episode, so TalkBack announces which one is
            // about to be marked rather than just "button". Hoisted because
            // the semantics lambda cannot call a composable.
            val markLabel = stringResource(R.string.cd_mark_episode_watched, nextCode)

            Button(
                onClick = onMarkNext,
                enabled = !marking,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .semantics { contentDescription = markLabel },
            ) {
                // A check, as on Up Next: this records a viewing, it does not play one.
                Icon(Icons.Outlined.CheckCircle, contentDescription = null)
                Text(
                    text = stringResource(R.string.action_mark_watched),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        } else {
            // Caught up is a real state and deserves saying, not an empty gap.
            Text(
                text = stringResource(R.string.episode_all_caught_up),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

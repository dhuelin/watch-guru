package dev.huelin.watchguru.ui.imports

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.ImportPreviewResponse
import dev.huelin.watchguru.api.models.ImportResultResponse
import dev.huelin.watchguru.ui.notifications.notificationAskCard
import dev.huelin.watchguru.api.models.ImportRowResponse
import dev.huelin.watchguru.data.EpisodePlace
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

// Localised rather than patterned. ofPattern("d MMM yyyy") takes its month
// NAME from the default locale but keeps English field order and punctuation,
// so a German device read "12 Okt. 2026" where German writes "12. Okt. 2026".
// ofLocalizedDate asks the locale for the whole arrangement, which is also
// what the iOS app has always done -- there it is .formatted(date:
// .abbreviated), and the two apps were rendering the same date differently.
private val WatchedOnFormat: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

/**
 * Where a file comes from, for the steps that lead to it. Only words: the
 * format is worked out from the file, whatever was tapped on the way here.
 */
enum class ImportSource {
    TV_TIME,
    LETTERBOXD,

    /** IMDb, Netflix, TodoMovies or Watch Guru's own file. */
    OTHER,
}

/**
 * Bringing an existing history in from a file.
 *
 * The screen is built around one refusal: it will not write anything the user
 * has not looked at. A file becomes a list they can argue with, and only what
 * survives that is sent. Matched rows start selected because agreeing with
 * four hundred correct rows one at a time is not a review, it is a chore;
 * ambiguous ones start unselected, because the app guessing on their behalf is
 * the failure this two-step shape exists to avoid.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(
    onBack: () -> Unit,
    onSeeLibrary: (() -> Unit)?,
    source: ImportSource? = null,
    viewModel: ImportViewModel = hiltViewModel(),
) {
    val stage by viewModel.stage.collectAsStateWithLifecycle()
    val chosen by viewModel.chosen.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val unreadable = stringResource(R.string.error_import_unreadable)
    val tooLarge = stringResource(R.string.error_import_too_large)
    val previewFailed = stringResource(R.string.error_import_preview)
    val commitFailed = stringResource(R.string.error_import_commit)
    val commitPartial = stringResource(R.string.error_import_partial)
    val matchingStopped = stringResource(R.string.error_import_matching_stopped)

    LaunchedEffect(error) {
        val message = when (error) {
            ImportViewModel.ImportError.UNREADABLE -> unreadable
            ImportViewModel.ImportError.TOO_LARGE -> tooLarge
            ImportViewModel.ImportError.PREVIEW_FAILED -> previewFailed
            ImportViewModel.ImportError.COMMIT_FAILED -> commitFailed
            ImportViewModel.ImportError.COMMIT_PARTIAL -> commitPartial
            ImportViewModel.ImportError.MATCHING_STOPPED -> matchingStopped
            null -> return@LaunchedEffect
        }
        snackbarHostState.showSnackbar(message)
        viewModel.dismissError()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::fileChosen)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.import_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        when (val current = stage) {
            is ImportStage.Choosing -> ChooseFile(
                source = source,
                onChoose = { picker.launch(ImportMimeTypes) },
                modifier = Modifier.padding(padding),
            )

            is ImportStage.Reading -> Busy(
                message = stringResource(R.string.import_reading),
                modifier = Modifier.padding(padding),
            )

            // A TV Time export is hundreds of titles, matched a batch at a
            // time, and a moving count says it has not stalled. It stands
            // still while the server is busy (whenNotBusy).
            is ImportStage.Matching -> Busy(
                message = stringResource(R.string.import_matching, current.done, current.total),
                modifier = Modifier.padding(padding),
                progress = fraction(current.done, current.total),
            )

            is ImportStage.Committing -> Busy(
                message = if (current.total > COMMIT_PROGRESS_FROM) {
                    stringResource(R.string.import_committing_progress, current.done, current.total)
                } else {
                    stringResource(R.string.import_committing)
                },
                modifier = Modifier.padding(padding),
                progress = fraction(current.done, current.total).takeIf { current.total > COMMIT_PROGRESS_FROM },
            )

            is ImportStage.Previewing -> Preview(
                preview = current.preview,
                chosen = chosen,
                onToggle = viewModel::toggle,
                onChoose = viewModel::choose,
                onCommit = viewModel::commit,
                modifier = Modifier.padding(padding),
            )

            is ImportStage.Finished -> Finished(
                result = current.result,
                snackbar = snackbarHostState,
                onAnother = viewModel::startOver,
                onDone = onBack,
                onSeeLibrary = onSeeLibrary,
                modifier = Modifier.padding(padding),
            )
        }
    }
}

/** How far along, for the bar; null when there is nothing to measure. */
private fun fraction(done: Int, total: Int): Float? =
    if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null

/** Below this many rows the commit is one request and needs no count. */
private const val COMMIT_PROGRESS_FROM = 250

/**
 * What the file picker will show.
 *
 * `application/octet-stream` is in the list because it is what several
 * document providers label a `.csv` they do not recognise, and a picker that
 * greys out the file the user just downloaded is a dead end with no
 * explanation.
 */
private val ImportMimeTypes = arrayOf(
    "text/csv",
    "text/comma-separated-values",
    "text/plain",
    "application/csv",
    "application/vnd.ms-excel",
    "application/json",
    "application/zip",
    "application/x-zip-compressed",
    "application/octet-stream",
)

@Composable
private fun ChooseFile(source: ImportSource?, onChoose: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 24.dp),
    ) {
        Text(
            text = stringResource(R.string.import_intro),
            style = MaterialTheme.typography.bodyLarge,
        )
        Button(onClick = onChoose, modifier = Modifier.padding(top = 24.dp)) {
            Text(stringResource(R.string.action_choose_file))
        }
        when (source) {
            ImportSource.TV_TIME -> Steps(
                R.string.import_step_tvtime_1,
                R.string.import_step_tvtime_2,
                R.string.import_step_tvtime_3,
            )
            ImportSource.LETTERBOXD -> {
                Steps(
                    R.string.import_step_letterboxd_1,
                    R.string.import_step_letterboxd_2,
                    R.string.import_step_letterboxd_3,
                )
                val uriHandler = LocalUriHandler.current
                TextButton(onClick = { uriHandler.openUri(LETTERBOXD_SETTINGS) }) {
                    Text(stringResource(R.string.import_open_site, LETTERBOXD_SITE))
                }
            }
            ImportSource.OTHER, null -> Origins(all = source == null)
        }
    }
}

/** The numbered way to one service's file. */
@Composable
private fun Steps(@StringRes vararg steps: Int) {
    SourcesTitle(R.string.import_steps_title)
    steps.forEachIndexed { index, step ->
        Row(
            modifier = Modifier.padding(top = 8.dp).semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "${index + 1}.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(text = stringResource(step), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Every service whose files are read, or those without a row of their own on the way here. */
@Composable
private fun Origins(all: Boolean) {
    SourcesTitle(R.string.import_sources_title)
    if (all) {
        Origin(stringResource(R.string.bring_history_tvtime), R.string.import_from_tvtime)
        Origin(stringResource(R.string.bring_history_letterboxd), R.string.import_from_letterboxd)
    }
    Origin(IMDB, R.string.import_from_imdb)
    Origin(NETFLIX, R.string.import_from_netflix)
    Origin(TODO_MOVIES, R.string.import_from_todomovies)
    Origin(stringResource(R.string.app_name), R.string.import_from_watch_guru)
    Text(
        text = stringResource(R.string.import_format_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 16.dp),
    )
}

@Composable
private fun Origin(name: String, @StringRes text: Int) {
    Column(Modifier.padding(top = 12.dp).semantics(mergeDescendants = true) {}) {
        Text(text = name, style = MaterialTheme.typography.bodyLarge)
        Text(
            text = stringResource(text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SourcesTitle(@StringRes title: Int) {
    Text(
        text = stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 32.dp).semantics { heading() },
    )
}

// The services' own names, the same in every language.
private const val IMDB = "IMDb"
private const val NETFLIX = "Netflix"
private const val TODO_MOVIES = "TodoMovies"
private const val LETTERBOXD_SITE = "letterboxd.com"
private const val LETTERBOXD_SETTINGS = "https://letterboxd.com/settings/"

@Composable
private fun Busy(message: String, modifier: Modifier = Modifier, progress: Float? = null) {
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (progress != null) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.widthIn(max = 280.dp).fillMaxWidth(0.7f),
            )
        } else {
            CircularProgressIndicator()
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}

/**
 * The file, as a list the user can disagree with.
 *
 * Rows are grouped by what they need from the reader rather than left in file
 * order: a matched row needs a glance, an ambiguous one needs a decision, and
 * an unmatched one needs nothing at all. Interleaved, the decisions hide among
 * four hundred rows that do not need any.
 */
@Composable
private fun Preview(
    preview: ImportPreviewResponse,
    chosen: Map<String, Long>,
    onToggle: (ImportRowResponse) -> Unit,
    onChoose: (ImportRowResponse, Long) -> Unit,
    onCommit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Split once per preview: a TV Time preview is ten thousand rows, and
    // filtering them on every recomposition is a visible stutter.
    val groups = remember(preview) { preview.rows.groupBy { it.status } }
    val matched = groups[ImportRowResponse.Status.MATCHED].orEmpty()
    val ambiguous = groups[ImportRowResponse.Status.AMBIGUOUS].orEmpty()
    // With the rows of a status this build does not know (#438), so that none goes missing.
    val unmatched = groups[ImportRowResponse.Status.UNMATCHED].orEmpty() +
        groups[ImportRowResponse.Status.unknown_default_open_api].orEmpty()
    // Every selected row, including a choice made under "Needs a choice".
    val summary = remember(preview, chosen) { importSummary(preview.rows, chosen) }
    // Nobody wants to read ten thousand rows to agree with them: what matched
    // is counted, and the list is a tap away for the rare wrong match.
    var showingMatched by rememberSaveable { mutableStateOf(false) }
    var showingUnmatched by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(all = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item {
                Text(
                    text = stringResource(R.string.import_source_label, sourceName(preview.source)),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (preview.alreadyImported > 0) {
                item {
                    Text(
                        text = pluralStringResource(
                            R.plurals.import_already_imported,
                            preview.alreadyImported,
                            preview.alreadyImported,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (preview.warnings.isNotEmpty()) {
                item { Notes(stringResource(R.string.import_warnings_title), preview.warnings) }
            }

            if (preview.rows.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.import_nothing_found),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                }
            }

            if (ambiguous.isNotEmpty()) {
                item {
                    SectionHeader(
                        title = stringResource(R.string.import_section_ambiguous),
                        hint = stringResource(R.string.import_ambiguous_hint),
                    )
                }
                items(ambiguous, key = { it.sourceRef }) { row ->
                    AmbiguousRow(
                        row = row,
                        chosenTitleId = chosen[row.sourceRef],
                        onChoose = { onChoose(row, it) },
                    )
                }
            }

            if (matched.isNotEmpty()) {
                item { SectionHeader(title = stringResource(R.string.import_section_matched)) }
                if (summary.isEmpty) {
                    item {
                        Text(
                            text = stringResource(R.string.import_none_selected),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (summary.episodes > 0) {
                    item { SummaryLine(stringResource(R.string.import_summary_episodes), summary.episodes) }
                    item { SummaryLine(stringResource(R.string.import_summary_shows), summary.shows) }
                }
                if (summary.titles > 0) {
                    item { SummaryLine(stringResource(R.string.import_summary_titles), summary.titles) }
                }
                if (summary.watchlist > 0) {
                    item { SummaryLine(stringResource(R.string.import_summary_watchlist), summary.watchlist) }
                }
                if (summary.lists > 0) {
                    item { SummaryLine(stringResource(R.string.import_summary_lists), summary.lists) }
                }
                item {
                    val state = expandedState(showingMatched)
                    TextButton(
                        onClick = { showingMatched = !showingMatched },
                        modifier = Modifier.semantics { stateDescription = state },
                    ) {
                        Text(
                            if (showingMatched) {
                                stringResource(R.string.import_hide_list)
                            } else {
                                stringResource(R.string.import_review_list, matched.size)
                            },
                        )
                    }
                }
                if (showingMatched) {
                    items(matched, key = { it.sourceRef }) { row ->
                        MatchedRow(
                            row = row,
                            selected = chosen.containsKey(row.sourceRef),
                            onToggle = { onToggle(row) },
                        )
                    }
                }
            }

            if (unmatched.isNotEmpty()) {
                item {
                    SectionHeader(
                        title = stringResource(R.string.import_not_found_count, unmatched.size),
                        hint = stringResource(R.string.import_unmatched_hint),
                    )
                }
                item {
                    val state = expandedState(showingUnmatched)
                    TextButton(
                        onClick = { showingUnmatched = !showingUnmatched },
                        modifier = Modifier.semantics { stateDescription = state },
                    ) {
                        Text(
                            if (showingUnmatched) {
                                stringResource(R.string.import_hide_list)
                            } else {
                                stringResource(R.string.import_show_list)
                            },
                        )
                    }
                }
                if (showingUnmatched) {
                    items(unmatched, key = { it.sourceRef }) { row ->
                        Column(modifier = Modifier.padding(vertical = 4.dp)) {
                            Text(
                                text = rowLabel(row),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            row.note?.let { note ->
                                Text(
                                    text = note,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            if (preview.problems.isNotEmpty()) {
                item { Notes(stringResource(R.string.import_problems_title), preview.problems) }
            }
        }

        HorizontalDivider()
        Button(
            onClick = onCommit,
            enabled = chosen.isNotEmpty(),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Text(
                if (chosen.isEmpty()) {
                    stringResource(R.string.import_none_selected)
                } else {
                    stringResource(R.string.action_import_selected, chosen.size)
                },
            )
        }
    }
}

/** What a show/hide button says to TalkBack about its list. */
@Composable
private fun expandedState(expanded: Boolean): String =
    stringResource(if (expanded) R.string.state_expanded else R.string.state_collapsed)

/** One count in the summary: a label and a number, aligned. */
@Composable
private fun SummaryLine(label: String, count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            // One stop for TalkBack: "Episodes, 1,234", not two.
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
        Text(
            text = java.text.NumberFormat.getIntegerInstance().format(count),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SectionHeader(title: String, hint: String? = null) {
    Column(modifier = Modifier.padding(top = 20.dp, bottom = 4.dp)) {
        Text(text = title, style = MaterialTheme.typography.titleSmall)
        if (hint != null) {
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The parser's own complaints, shown rather than swallowed. */
@Composable
private fun Notes(title: String, lines: List<String>) {
    Column(modifier = Modifier.padding(top = 16.dp)) {
        Text(text = title, style = MaterialTheme.typography.titleSmall)
        lines.forEach { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun MatchedRow(
    row: ImportRowResponse,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    // The row is the control, not the checkbox: that way the title is the
    // label a screen reader reads out, the whole row is the tap target, and
    // the box does not announce itself a second time. Hence
    // `onCheckedChange = null` -- a checkbox that handled its own tap here
    // would be a second, smaller control saying the same thing.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = selected,
                onValueChange = { onToggle() },
                role = Role.Checkbox,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = selected, onCheckedChange = null)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.titleName ?: row.titleText,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val detail = rowDetail(row)
            if (detail != null) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * A row the server could not settle, and the candidates it found.
 *
 * Nothing is preselected. The app choosing here and the user not noticing is
 * precisely how a library ends up with the wrong *Fargo* in it.
 */
@Composable
private fun AmbiguousRow(
    row: ImportRowResponse,
    chosenTitleId: Long?,
    onChoose: (Long) -> Unit,
) {
    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Text(text = rowLabel(row), style = MaterialTheme.typography.bodyLarge)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            row.candidates.forEach { candidate ->
                FilterChip(
                    selected = chosenTitleId == candidate.titleId,
                    onClick = { onChoose(candidate.titleId) },
                    label = {
                        Text(
                            text = if (candidate.year != null) {
                                stringResource(
                                    R.string.import_candidate_year,
                                    candidate.titleName,
                                    candidate.year!!,
                                )
                            } else {
                                candidate.titleName
                            },
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun Finished(
    result: ImportResultResponse,
    snackbar: SnackbarHostState,
    onAnother: () -> Unit,
    onDone: () -> Unit,
    onSeeLibrary: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 24.dp),
    ) {
        Text(
            text = stringResource(R.string.import_done_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = stringResource(
                R.string.import_done_body, result.imported, result.skipped,
            ),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (result.failed > 0) {
            Text(
                text = pluralStringResource(R.plurals.import_done_failed, result.failed, result.failed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (result.problems.isNotEmpty()) {
            Notes(stringResource(R.string.import_problems_title), result.problems)
        }
        notificationAskCard(ready = result.imported > 0, snackbar = snackbar)?.invoke(Modifier.padding(top = 24.dp))
        // Not when nothing in the file was, or is now, in the library.
        if (onSeeLibrary != null && result.imported + result.skipped > 0) {
            Button(onClick = onSeeLibrary, modifier = Modifier.padding(top = 32.dp)) {
                Text(stringResource(R.string.action_see_library))
            }
            TextButton(onClick = onDone) {
                Text(stringResource(R.string.action_done))
            }
        } else {
            Button(onClick = onDone, modifier = Modifier.padding(top = 32.dp)) {
                Text(stringResource(R.string.action_done))
            }
        }
        TextButton(onClick = onAnother) {
            Text(stringResource(R.string.action_import_another))
        }
    }
}

/** The file's own words for the row, which is all an unmatched row has. */
private fun rowLabel(row: ImportRowResponse): String {
    val year = row.year
    return if (year != null) "${row.titleText} ($year)" else row.titleText
}

/**
 * The second line: episode, date, rating, and anything the matcher wants to say.
 *
 * Built from locals rather than inside a builder lambda, because every piece
 * of it is a `stringResource` and composable calls want to be in the body of a
 * composable function, not in a lambda that happens to be inlined into one.
 */
@Composable
private fun rowDetail(row: ImportRowResponse): String? {
    val watchedAt = row.watchedAt
    val rating = row.rating
    val parts = mutableListOf<String>()

    // The server marks a "want to watch" row by its reference: it is added
    // to the Watchlist and records no viewing.
    if (row.sourceRef.startsWith("watchlist:")) parts.add(stringResource(R.string.import_row_watchlist))
    // And a list entry by its list's name (#256): on that list, no viewing.
    importListName(row.sourceRef)?.let { parts.add(stringResource(R.string.import_row_list, it)) }
    row.episodeCode?.let { parts.add(EpisodePlace.short(it, LocalResources.current)) }
    if (watchedAt != null) {
        parts.add(stringResource(R.string.import_row_watched_on, WatchedOnFormat.format(watchedAt)))
    }
    if (rating != null) {
        parts.add(
            stringResource(R.string.import_row_rating, java.text.NumberFormat.getNumberInstance().format(rating)),
        )
    }
    if (row.note != null) parts.add(row.note!!)

    return parts.takeIf { it.isNotEmpty() }?.joinToString("  \u00b7  ")
}

@Composable
private fun sourceName(source: ImportPreviewResponse.Source): String = stringResource(
    when (source) {
        ImportPreviewResponse.Source.WATCH_GURU -> R.string.import_source_watch_guru
        ImportPreviewResponse.Source.IMDB -> R.string.import_source_imdb
        ImportPreviewResponse.Source.LETTERBOXD -> R.string.import_source_letterboxd
        ImportPreviewResponse.Source.NETFLIX -> R.string.import_source_netflix
        ImportPreviewResponse.Source.TV_TIME -> R.string.import_source_tv_time
        ImportPreviewResponse.Source.TODO_MOVIES -> R.string.import_source_todo_movies
        ImportPreviewResponse.Source.UNKNOWN, ImportPreviewResponse.Source.unknown_default_open_api -> R.string.import_source_unknown
    },
)

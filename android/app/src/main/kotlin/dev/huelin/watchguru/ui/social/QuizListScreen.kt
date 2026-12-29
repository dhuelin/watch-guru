package dev.huelin.watchguru.ui.social

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.apis.QuizControllerApi
import dev.huelin.watchguru.api.models.QuizSummaryResponse
import dev.huelin.watchguru.data.QuizLevel
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.PullScrollable
import dev.huelin.watchguru.ui.components.PullToRefresh
import dev.huelin.watchguru.ui.components.UiState

/**
 * Quizzes to take, the service's own first: all of them from Friends, or the
 * ones about one title from its detail screen, with a button to write one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuizListScreen(
    onBack: () -> Unit,
    onOpenQuiz: (Long) -> Unit,
    onWriteQuiz: (Long) -> Unit,
    viewModel: QuizListViewModel = hiltViewModel(),
) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val canWrite by viewModel.canWrite.collectAsStateWithLifecycle()
    val sort by viewModel.sort.collectAsStateWithLifecycle()
    val level by viewModel.level.collectAsStateWithLifecycle()
    ReloadOnReturn(viewModel::load)
    val titleId = viewModel.titleId

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.social_quizzes)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
        floatingActionButton = {
            if (titleId != null && canWrite) {
                ExtendedFloatingActionButton(
                    onClick = { onWriteQuiz(titleId) },
                    icon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                    text = { Text(stringResource(R.string.social_quiz_write)) },
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (titleId != null) {
                SortAndFilter(sort, level, viewModel::setSort, viewModel::setLevel)
            }
            // Under the chips, so a pull starts from the list (#343).
            PullToRefresh(
                busy = items is UiState.Loading || refreshing,
                onRefresh = viewModel::load,
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                QuizListContent(
                    items = items,
                    titleId = titleId,
                    canWrite = canWrite,
                    filtered = level != null,
                    onRetry = viewModel::load,
                    onLoadMore = viewModel::loadMore,
                    onOpenQuiz = onOpenQuiz,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/** Order and difficulty, as chips above the list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SortAndFilter(
    sort: QuizControllerApi.SortListQuizzes,
    level: QuizLevel?,
    onSort: (QuizControllerApi.SortListQuizzes) -> Unit,
    onLevel: (QuizLevel?) -> Unit,
) {
    val sorts = listOf(
        QuizControllerApi.SortListQuizzes.TOP to R.string.social_quiz_sort_top,
        QuizControllerApi.SortListQuizzes.POPULAR to R.string.social_quiz_sort_popular,
        QuizControllerApi.SortListQuizzes.NEW to R.string.social_quiz_sort_new,
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        sorts.forEach { (value, label) ->
            FilterChip(selected = sort == value, onClick = { onSort(value) }, label = { Text(stringResource(label)) })
        }
        // Order on one side, difficulty on the other.
        VerticalDivider(Modifier.height(32.dp).align(Alignment.CenterVertically))
        QuizLevel.entries.forEach { value ->
            FilterChip(
                selected = level == value,
                onClick = { onLevel(if (level == value) null else value) },
                label = { Text(stringResource(levelLabel(value))) },
            )
        }
    }
}

@Composable
private fun QuizListContent(
    items: UiState<List<QuizSummaryResponse>>,
    titleId: Long?,
    canWrite: Boolean,
    filtered: Boolean,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenQuiz: (Long) -> Unit,
    modifier: Modifier,
) {
    when (val state = items) {
        is UiState.Loading -> Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        is UiState.Error -> PullScrollable { SocialErrorView(state.failure, onRetry = onRetry, modifier = modifier) }
        is UiState.Content -> LazyColumn(modifier) {
            itemsIndexed(state.value, key = { _, item -> item.id }) { index, item ->
                if (index >= state.value.size - 5) {
                    LaunchedEffect(state.value.size) { onLoadMore() }
                }
                QuizRow(item, showTitle = titleId == null, onClick = { onOpenQuiz(item.id) })
            }
        }
        else -> PullScrollable {
            FullScreenMessage(
                icon = Icons.Outlined.Quiz,
                message = stringResource(
                    when {
                        filtered -> R.string.social_quizzes_empty_level
                        titleId != null && canWrite -> R.string.social_quizzes_empty_title
                        else -> R.string.social_quizzes_empty
                    },
                ),
                modifier = modifier,
            )
        }
    }
}

/**
 * One quiz: what it is about, who wrote it, how people did, and the caller's
 * own first score once they have one.
 */
@Composable
internal fun QuizRow(item: QuizSummaryResponse, showTitle: Boolean, onClick: () -> Unit) {
    val by = if (item.official) {
        stringResource(R.string.social_quiz_by_service)
    } else {
        quizAuthor(item)
    }
    val details = buildList {
        add(pluralStringResource(R.plurals.social_quiz_questions, item.questionCount, item.questionCount))
        if (item.takers > 0) add(pluralStringResource(R.plurals.social_quiz_takers, item.takers, item.takers))
        item.averagePercent?.let { add(stringResource(R.string.social_quiz_average, it)) }
    }.joinToString(" · ")
    val openLabel = stringResource(R.string.social_quiz_open)
    ListItem(
        supportingContent = {
            Column {
                Text(if (showTitle) "$by · $details" else details, maxLines = 2, overflow = TextOverflow.Ellipsis)
                QuizBadges(item)
            }
        },
        leadingContent = if (showTitle) {
            { Poster(url = item.posterUrl, title = item.title, modifier = Modifier.width(40.dp)) }
        } else {
            { Icon(Icons.Outlined.Quiz, contentDescription = null, modifier = Modifier.size(24.dp)) }
        },
        trailingContent = item.yourScore?.let { score ->
            {
                Text(
                    text = stringResource(R.string.social_quiz_your_score, score, item.yourTotal ?: item.questionCount),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        },
        onClick = onClick,
        modifier = Modifier.semantics {
            // The ListItem's own click has no label or role; these merge into it.
            role = Role.Button
            onClick(label = openLabel, action = null)
        },
        content = {
            Text(
                text = if (showTitle) item.year?.let { "${item.title} ($it)" } ?: item.title else by,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

/** "by Name (@handle)": the handle too, since a name alone can be anybody's. */
@Composable
internal fun quizAuthor(item: QuizSummaryResponse): String =
    stringResource(R.string.social_quiz_by, "${item.authorName.orEmpty()} (${stringResource(R.string.social_handle, item.authorHandle.orEmpty())})")

/** Calls [reload] each time the screen comes back into view, not the first time. */
@Composable
internal fun ReloadOnReturn(reload: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var first = true
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (first) first = false else reload()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

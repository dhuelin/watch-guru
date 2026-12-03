package dev.huelin.watchguru.ui.social

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.QuizSummaryResponse
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.Poster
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
    val canWrite by viewModel.canWrite.collectAsStateWithLifecycle()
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
        val modifier = Modifier.fillMaxSize().padding(padding)
        when (val state = items) {
            is UiState.Loading -> Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            is UiState.Error -> SocialErrorView(state.failure, onRetry = viewModel::load, modifier = modifier)
            is UiState.Content -> LazyColumn(modifier) {
                itemsIndexed(state.value, key = { _, item -> item.id }) { index, item ->
                    if (index >= state.value.size - 5) {
                        LaunchedEffect(state.value.size) { viewModel.loadMore() }
                    }
                    QuizRow(item, showTitle = titleId == null, onClick = { onOpenQuiz(item.id) })
                }
            }
            else -> FullScreenMessage(
                icon = Icons.Outlined.Quiz,
                message = stringResource(
                    if (titleId != null && canWrite) R.string.social_quizzes_empty_title else R.string.social_quizzes_empty,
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
    ListItem(
        headlineContent = {
            Text(
                text = if (showTitle) item.year?.let { "${item.title} ($it)" } ?: item.title else by,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            Text(if (showTitle) "$by · $details" else details, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
        modifier = Modifier.clickable(
            onClickLabel = stringResource(R.string.social_quiz_open),
            role = Role.Button,
            onClick = onClick,
        ),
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

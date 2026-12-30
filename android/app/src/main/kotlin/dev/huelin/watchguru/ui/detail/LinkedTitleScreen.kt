package dev.huelin.watchguru.ui.detail

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.TitleDetailSkeleton
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.navigation.TitleId

/**
 * A title somebody shared (#466), on the way to its own screen.
 *
 * The link names it by TMDB's number, the title screen takes ours, so it looks
 * like that screen loading until the server has said which one it is.
 */
@Composable
fun LinkedTitleScreen(
    onBack: () -> Unit,
    onOpenTitle: (TitleId) -> Unit,
    viewModel: LinkedTitleViewModel = hiltViewModel(),
) {
    val state by viewModel.title.collectAsStateWithLifecycle()
    LaunchedEffect(state) { (state as? UiState.Content)?.let { onOpenTitle(it.value) } }

    Scaffold(
        topBar = { TitleTopBar(onBack = onBack) },
    ) { padding ->
        when (val current = state) {
            is UiState.Error -> ErrorView(
                failure = current.failure,
                modifier = Modifier.padding(padding),
                onRetry = viewModel::resolve,
            )
            else -> TitleDetailSkeleton(
                modifier = Modifier.underTheBar(padding),
                backdropHeight = backdropHeight(padding),
            )
        }
    }
}

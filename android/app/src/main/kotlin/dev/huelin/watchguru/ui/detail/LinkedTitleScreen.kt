package dev.huelin.watchguru.ui.detail

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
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
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkedTitleScreen(
    onBack: () -> Unit,
    onOpenTitle: (TitleId) -> Unit,
    viewModel: LinkedTitleViewModel = hiltViewModel(),
) {
    val state by viewModel.title.collectAsStateWithLifecycle()
    LaunchedEffect(state) { (state as? UiState.Content)?.let { onOpenTitle(it.value) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        when (val current = state) {
            is UiState.Error -> ErrorView(
                failure = current.failure,
                modifier = Modifier.padding(padding),
                onRetry = viewModel::resolve,
            )
            else -> TitleDetailSkeleton(Modifier.padding(padding))
        }
    }
}

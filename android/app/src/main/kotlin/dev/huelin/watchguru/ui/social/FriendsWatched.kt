package dev.huelin.watchguru.ui.social

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.TitleWatcherResponse
import dev.huelin.watchguru.api.models.TitleWatchersResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.ui.components.ReloadOnReturn
import dev.huelin.watchguru.ui.navigation.Routes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** People the caller follows who watched the title on screen; empty outside Friends. */
@HiltViewModel
class FriendsWatchedViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val social: SocialRepository,
) : ViewModel() {

    private val titleId: Long = checkNotNull(savedStateHandle[Routes.ARG_TITLE_ID])

    private val _watchers = MutableStateFlow(TitleWatchersResponse(total = 0, watchers = emptyList()))
    val watchers: StateFlow<TitleWatchersResponse> = _watchers.asStateFlow()

    init {
        load()
    }

    /** Again on coming back, so someone followed meanwhile shows up. */
    fun load() {
        viewModelScope.launch {
            // A failure shows nothing: this row is a bonus, not the screen's point.
            (social.titleWatchers(titleId) as? ApiResult.Success)?.let { _watchers.value = it.value }
        }
    }
}

/**
 * Faces first, then how much each person watched and when, the way the big
 * apps show social proof. Tapping a person opens their profile.
 */
@Composable
fun FriendsWatched(
    onOpenUser: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: FriendsWatchedViewModel = hiltViewModel(key = "friends-watched"),
) {
    val found by viewModel.watchers.collectAsStateWithLifecycle()
    ReloadOnReturn(viewModel::load)
    val watchers = found.watchers
    if (watchers.isEmpty()) return
    val first = watchers.first().name
    // From the total, not the list: the server names only the most recent few.
    val total = maxOf(found.total, watchers.size)
    val summary = when {
        total == 1 -> stringResource(R.string.friends_watched_one, first)
        total == 2 && watchers.size >= 2 -> stringResource(R.string.friends_watched_two, first, watchers[1].name)
        else -> pluralStringResource(R.plurals.friends_watched_many, total - 1, first, total - 1)
    }
    Column(modifier) {
        Text(
            text = stringResource(R.string.friends_watched),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = summary,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(end = 16.dp),
        ) {
            items(watchers, key = { it.handle }) { watcher -> Watcher(watcher, onOpenUser) }
        }
    }
}

@Composable
private fun Watcher(watcher: TitleWatcherResponse, onOpenUser: (String) -> Unit) {
    val time = DateUtils.getRelativeTimeSpanString(
        watcher.lastWatchedAt.toInstant().toEpochMilli(),
        System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS,
    ).toString()
    val detail = if (watcher.episodes > 0) {
        pluralStringResource(R.plurals.friends_watched_episodes, watcher.episodes, watcher.episodes) + " · " + time
    } else {
        time
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(84.dp)
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.friends_watched_open_profile),
            ) { onOpenUser(watcher.handle) }
            .padding(vertical = 4.dp),
    ) {
        Avatar(name = watcher.name, handle = watcher.handle, size = 56.dp)
        Text(
            text = watcher.name,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

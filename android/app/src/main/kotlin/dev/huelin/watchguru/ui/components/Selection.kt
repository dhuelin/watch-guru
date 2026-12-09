package dev.huelin.watchguru.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.WatchlistItemResponse

/**
 * The two statuses a title can be given without opening it (#159), from a
 * selection of one or many.
 *
 * "Watched" is the Completed status, the same thing the taste deck's "seen"
 * sets. It does not tick a series' episodes, as choosing Completed on the
 * title screen does not.
 */
enum class QuickStatus(val status: WatchlistItemResponse.Status) {
    WATCHED(WatchlistItemResponse.Status.COMPLETED),
    WATCHLIST(WatchlistItemResponse.Status.WATCHLIST),
}

/**
 * The contextual top bar while titles are selected, as in Google Photos and
 * Files: close on the left, the count, and what to do with them on the right.
 * Long-pressing a title enters it; the system back gesture leaves it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionTopBar(
    count: Int,
    onClose: () -> Unit,
    onSet: (QuickStatus) -> Unit,
) {
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.cd_close_selection))
            }
        },
        title = { Text(pluralStringResource(R.plurals.selection_count, count, count)) },
        actions = {
            TextButton(onClick = { onSet(QuickStatus.WATCHED) }, enabled = count > 0) {
                Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.action_quick_watched), modifier = Modifier.padding(start = 6.dp))
            }
            TextButton(onClick = { onSet(QuickStatus.WATCHLIST) }, enabled = count > 0) {
                Icon(Icons.Outlined.BookmarkBorder, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.status_watchlist), modifier = Modifier.padding(start = 6.dp))
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    )
}

/**
 * The circle on a selectable title: empty, or filled and ticked. Over a
 * poster it gets a dark disc so it reads on pale art.
 */
@Composable
fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier, onArtwork: Boolean = false) {
    Box(
        modifier = modifier
            .size(24.dp)
            .then(
                if (onArtwork || selected) {
                    Modifier.background(
                        if (selected) Color.White else Color.Black.copy(alpha = 0.3f),
                        CircleShape,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Icon(
            imageVector = if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
            // The row's own semantics say "selected"; the mark is decoration.
            contentDescription = null,
            tint = when {
                selected -> MaterialTheme.colorScheme.primary
                onArtwork -> Color.White
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

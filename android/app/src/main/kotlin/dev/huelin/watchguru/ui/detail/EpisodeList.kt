package dev.huelin.watchguru.ui.detail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.EpisodeResponse
import dev.huelin.watchguru.api.models.SeasonResponse
import dev.huelin.watchguru.ui.components.Still
import dev.huelin.watchguru.ui.components.SwipeToMark

/**
 * The episode list of a series: a row of season chips, the chosen season's
 * count with its "Mark season watched" button, then that season's episodes.
 *
 * One season at a time: long-running series have twenty, and rendering every
 * episode of every one at once is both slow and unreadable. Chips rather than
 * collapsible headers, so moving between seasons is one tap and the list never
 * closes on someone.
 */
@Composable
fun SeasonEpisodes(
    seasons: List<SeasonResponse>,
    selected: Int?,
    nextEpisodeId: Long?,
    fallbackStillUrl: String?,
    marking: Boolean,
    onSelect: (Int) -> Unit,
    onToggleEpisode: (EpisodeResponse) -> Unit,
    onMarkUpTo: (EpisodeResponse) -> Unit,
    onMarkSeason: (Int) -> Unit,
    onOpenEpisode: (EpisodeResponse) -> Unit,
) {
    val ordered = remember(seasons) { orderedSeasons(seasons) }
    val season = ordered.firstOrNull { it.seasonNumber == selected } ?: ordered.firstOrNull() ?: return

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // A single season needs no picker.
        if (ordered.size > 1) {
            SeasonChips(seasons = ordered, selected = season.seasonNumber, onSelect = onSelect)
        }

        SeasonSummary(season = season, marking = marking, onMarkSeason = { onMarkSeason(season.seasonNumber) })

        season.episodes.forEach { episode ->
            EpisodeRow(
                episode = episode,
                isNext = episode.id == nextEpisodeId,
                fallbackStillUrl = fallbackStillUrl,
                marking = marking,
                onToggle = { onToggleEpisode(episode) },
                onMarkUpTo = { onMarkUpTo(episode) },
                onOpen = { onOpenEpisode(episode) },
            )
        }
    }
}

/**
 * The main run in order, then specials: season 0 comes first from the
 * provider, but almost nobody starts a series there.
 */
internal fun orderedSeasons(seasons: List<SeasonResponse>): List<SeasonResponse> =
    seasons.filter { it.seasonNumber > 0 } + seasons.filter { it.seasonNumber == 0 }

/** Every aired episode watched, and at least one aired. */
internal fun SeasonResponse.isFinished(): Boolean = airedEpisodes > 0 && watchedEpisodes >= airedEpisodes

@Composable
private fun SeasonChips(seasons: List<SeasonResponse>, selected: Int, onSelect: (Int) -> Unit) {
    val scroll = rememberScrollState()
    val watched = stringResource(R.string.status_completed)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        seasons.forEach { season ->
            val finished = season.isFinished()
            FilterChip(
                selected = season.seasonNumber == selected,
                onClick = { onSelect(season.seasonNumber) },
                label = { Text(seasonTitle(season)) },
                leadingIcon = if (finished) {
                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
                } else {
                    null
                },
                modifier = Modifier.semantics { if (finished) stateDescription = watched },
            )
        }
    }
    // The season holding the next episode can be the twelfth: bring the
    // chosen chip into view, not only the first few. Approximate, since chip
    // widths differ, but close enough to land it on screen.
    LaunchedEffect(Unit) {
        val index = seasons.indexOfFirst { it.seasonNumber == selected }
        if (index > 2 && seasons.size > 1) {
            scroll.scrollTo(scroll.maxValue * index / (seasons.size - 1))
        }
    }
}

/**
 * The chosen season's count, and the one action on a whole season.
 *
 * A button rather than a menu holding it: a menu with a single item is an
 * extra tap for nothing. It names what it does, so it is not mistaken for the
 * episode ticks.
 */
@Composable
private fun SeasonSummary(season: SeasonResponse, marking: Boolean, onMarkSeason: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            // Specials are shown but excluded from series progress, so saying
            // so here avoids the counts looking wrong. Two whole sentences
            // rather than one plus a glued-on clause: the clause has nowhere to
            // go in a language that puts it somewhere else.
            text = stringResource(
                if (season.seasonNumber == 0) R.string.season_progress_specials else R.string.season_progress,
                season.watchedEpisodes,
                season.airedEpisodes,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 12.dp),
        )
        if (season.episodes.any { it.aired && !it.watched }) {
            TextButton(onClick = onMarkSeason, enabled = !marking) {
                Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.action_mark_season_watched),
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun seasonTitle(season: SeasonResponse): String =
    // "Season 2" rather than the provider's season name: a chip has room for a
    // few words, and names like "The Final Chapter" lose the order.
    if (season.seasonNumber == 0) {
        stringResource(R.string.season_specials)
    } else {
        stringResource(R.string.season_number, season.seasonNumber)
    }

/**
 * One episode: its still, code and length, name, a status line, and the
 * watched control.
 *
 * The watched control is the highest-traffic thing in the app. It is a 48dp
 * target because people press it repeatedly, on a sofa, one-handed, and its
 * accessibility label names the episode rather than announcing "button".
 * Swiping the row from the start edge does the same as the circle, for ticking
 * off a run of episodes without aiming at it each time. A long press offers
 * marking everything up to here, the counterpart of the iOS swipe action, and
 * TalkBack gets it as an action.
 *
 * The next episode is tinted and badged, so it can be found in a long season
 * at a glance.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EpisodeRow(
    episode: EpisodeResponse,
    isNext: Boolean,
    fallbackStillUrl: String?,
    marking: Boolean,
    onToggle: () -> Unit,
    onMarkUpTo: () -> Unit,
    onOpen: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val canMark = episode.aired && !marking
    // Hoisted: stringResource is composable and the semantics lambda is not.
    val openLabel = stringResource(R.string.action_episode_details)
    val markUpToLabel = stringResource(R.string.action_mark_up_to_here)
    val toggleLabel = if (episode.watched) {
        stringResource(R.string.cd_mark_episode_unwatched, episode.code)
    } else {
        stringResource(R.string.cd_mark_episode_watched, episode.code)
    }
    val rowShape = RoundedCornerShape(14.dp)

    SwipeToMark(
        enabled = canMark,
        onSwipe = onToggle,
        undo = episode.watched,
        shape = rowShape,
    ) {
        Box {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // Merged, so TalkBack has one node for the row to carry
                    // the actions; the circle keeps its own focus.
                    .semantics(mergeDescendants = true) {
                        if (canMark) {
                            customActions = listOf(
                                CustomAccessibilityAction(toggleLabel) { onToggle(); true },
                                CustomAccessibilityAction(markUpToLabel) { onMarkUpTo(); true },
                            )
                        }
                    }
                    // Opaque, so the swipe background only shows where the row
                    // has been dragged away from.
                    .clip(rowShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .background(
                        if (isNext) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent,
                    )
                    // Tapping the row opens the episode: its plot, still and
                    // air date have nowhere else to go.
                    .combinedClickable(
                        onClickLabel = openLabel,
                        onClick = onOpen,
                        onLongClickLabel = if (canMark) markUpToLabel else null,
                        onLongClick = if (canMark) {
                            {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                menuOpen = true
                            }
                        } else {
                            null
                        },
                    )
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(104.dp)
                        .clip(RoundedCornerShape(9.dp)),
                ) {
                    Still(
                        url = episode.stillUrl,
                        fallbackUrl = fallbackStillUrl,
                        title = episode.name ?: episode.code,
                        modifier = Modifier.alpha(if (episode.watched) 0.55f else 1f),
                    )
                    if (isNext) {
                        Text(
                            text = stringResource(R.string.episode_up_next_badge),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(5.dp)
                                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = listOfNotNull(
                            episode.code,
                            episode.runtimeMinutes?.takeIf { it > 0 }
                                ?.let { stringResource(R.string.detail_runtime_minutes, it) },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = episode.name ?: episode.code,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = if (episode.watched || !episode.aired) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                    episodeStatus(episode)?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                WatchedControl(
                    watched = episode.watched,
                    isNext = isNext,
                    enabled = canMark,
                    label = toggleLabel,
                    onClick = onToggle,
                )
            }

            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(markUpToLabel) },
                    onClick = {
                        menuOpen = false
                        onMarkUpTo()
                    },
                )
            }
        }
    }
}

/**
 * Filled once watched; a strong ring on the next episode, a faint one on the
 * rest. An unaired episode cannot be watched, so the control is disabled
 * rather than offering something that would be rejected. A watched one
 * unmarks, which is the common correction: people tick the row below the one
 * they meant.
 */
@Composable
private fun WatchedControl(watched: Boolean, isNext: Boolean, enabled: Boolean, label: String, onClick: () -> Unit) {
    val described = Modifier
        .size(48.dp)
        .semantics { contentDescription = label }
    if (watched) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = described,
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) {
            Icon(Icons.Filled.Check, contentDescription = null)
        }
    } else {
        val ring = if (isNext) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        OutlinedIconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = described,
            shape = CircleShape,
            border = BorderStroke(if (isNext) 2.dp else 1.5.dp, ring.copy(alpha = if (enabled) 1f else 0.38f)),
            colors = IconButtonDefaults.outlinedIconButtonColors(
                contentColor = if (isNext) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
            ),
        ) {
            Icon(Icons.Filled.Check, contentDescription = null)
        }
    }
}

/** When it airs, or how often it was watched; null when there is nothing to add. */
@Composable
private fun episodeStatus(episode: EpisodeResponse): String? = when {
    !episode.aired -> episode.airDate
        ?.let { stringResource(R.string.episode_airs_on, it) }
        ?: stringResource(R.string.episode_not_aired)
    episode.watchCount > 1 -> pluralStringResource(
        R.plurals.episode_watch_count,
        episode.watchCount,
        episode.watchCount,
    )
    else -> null
}

package dev.huelin.watchguru.ui.detail

import dev.huelin.watchguru.ui.components.RoomySnackbarHost
import dev.huelin.watchguru.ui.components.reviewPrompt
import dev.huelin.watchguru.ui.components.showRatingDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.StarHalf
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.ReviewWatch
import dev.huelin.watchguru.data.EpisodePlace
import dev.huelin.watchguru.ui.share.ShareCard
import dev.huelin.watchguru.ui.share.rememberShareCardSharer
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * The sheet after "Mark ... watched": the season or series it completed
 * ([MilestoneCard]), what was logged, the streak it kept going, a rating, and the next episode one tap away.
 *
 * The moment after finishing an episode is when people have an opinion and the
 * next one queued, so both are offered here rather than further down the title
 * screen. Nothing on it is required: Done, or a swipe down, leaves the log
 * exactly as the button made it.
 *
 * The review (rating, mood, note) is of this episode, on this viewing. Rating
 * and mood are saved as they are picked; the note when the field is left, and
 * in any case when the sheet closes or moves on to the next episode.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogSheet(
    logged: TitleDetailViewModel.LoggedEpisode,
    /** The mark itself is being written: Next waits. */
    marking: Boolean,
    onReview: ((TitleDetailViewModel.LoggedEpisode.Review) -> TitleDetailViewModel.LoggedEpisode.Review) -> Unit,
    onSaveReview: () -> Unit,
    onMarkNext: () -> Unit,
    onDismiss: () -> Unit,
    /** The title's poster, for the share card. */
    posterUrl: String? = null,
    /** The screen's own sits under the sheet. */
    snackbar: SnackbarHostState,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Done slides the sheet away as a swipe would, then clears it, and at a
    // happy moment asks for a Play rating once it has gone (#255).
    val close: () -> Unit = {
        val ask = reviewPrompt(context)
            .shouldAsk(rating = logged.review.rating, streak = logged.streak?.current)
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            onDismiss()
            if (ask) showRatingDialog(context)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 16.dp)
                .navigationBarsPadding()
                .animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            logged.milestone?.let { MilestoneCard(it, logged.titleName, posterUrl) }
            Header(logged, posterUrl)
            logged.streak?.takeIf { it.current >= 2 }?.let { StreakLine(it) }
            // A viewing still waiting for a network has nothing on the server
            // to attach a review to yet.
            if (!logged.queued) {
                RatingBlock(logged.review.rating, busy = false) { rating ->
                    onReview { it.copy(rating = rating) }
                    onSaveReview()
                }
                MoodChips(logged.review.mood) { mood ->
                    onReview { it.copy(mood = mood) }
                    onSaveReview()
                }
                NoteField(
                    note = logged.review.note,
                    onNote = { note -> onReview { it.copy(note = note.take(MAX_NOTE)) } },
                    onLeave = onSaveReview,
                )
                if (logged.reviewFailed) {
                    Text(
                        stringResource(R.string.log_review_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Actions(next = logged.next, marking = marking, onDone = close, onMarkNext = onMarkNext)
        }
        RoomySnackbarHost(snackbar)
    }
}

/**
 * Done and Next side by side, or stacked at large font scales, where a
 * one-line "Next: S01E04 Name" beside Done would be cut to nothing.
 */
@Composable
private fun Actions(
    next: TitleDetailViewModel.LoggedEpisode.Next?,
    marking: Boolean,
    onDone: () -> Unit,
    onMarkNext: () -> Unit,
) {
    val stacked = LocalDensity.current.fontScale >= 1.5f
    val done: @Composable (Modifier) -> Unit = { modifier ->
        OutlinedButton(onClick = onDone, modifier = modifier) { Text(stringResource(R.string.action_done)) }
    }
    val nextButton: @Composable (Modifier) -> Unit = { modifier ->
        if (next != null) {
            Button(onClick = onMarkNext, enabled = !marking, modifier = modifier) {
                // Read short, heard in full (#347).
                val resources = LocalResources.current
                fun label(place: String) = if (next.name != null) {
                    resources.getString(R.string.log_next, place, next.name)
                } else {
                    resources.getString(R.string.cd_mark_episode_watched, place)
                }
                val heard = label(EpisodePlace.spoken(next.code, resources))
                Text(
                    text = label(EpisodePlace.short(next.code, resources)),
                    modifier = Modifier.semantics { contentDescription = heard },
                    maxLines = if (stacked) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    if (stacked) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            nextButton(Modifier.fillMaxWidth())
            done(Modifier.fillMaxWidth())
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            done(if (next == null) Modifier.weight(1f) else Modifier)
            if (next != null) nextButton(Modifier.weight(1f))
        }
    }
}

/**
 * "You've watched all of season 2", with what comes next and a card of its own
 * to share (#482). Being caught up on a series that goes on is said the same
 * way, without the card: that happens every week.
 */
@Composable
private fun MilestoneCard(milestone: Milestone, titleName: String, posterUrl: String?) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(modifier = Modifier.padding(16.dp)) {
            Icon(
                if (milestone.kind == Milestone.Kind.CaughtUp) Icons.Filled.CheckCircle else Icons.Filled.EmojiEvents,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(start = 12.dp),
            ) {
                Text(
                    text = when (val kind = milestone.kind) {
                        is Milestone.Kind.Season -> stringResource(R.string.log_season_watched, kind.number)
                        Milestone.Kind.Series -> stringResource(R.string.log_series_watched)
                        Milestone.Kind.CaughtUp -> stringResource(R.string.episode_all_caught_up)
                    },
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
                milestone.next?.let { NextAiringLine(it) }
                ShareMilestoneButton(milestone.kind, titleName, posterUrl)
            }
        }
    }
}

@Composable
private fun ShareMilestoneButton(kind: Milestone.Kind, titleName: String, posterUrl: String?) {
    val season = when (kind) {
        is Milestone.Kind.Season -> stringResource(R.string.season_number, kind.number)
        Milestone.Kind.Series -> null
        Milestone.Kind.CaughtUp -> return
    }
    val sharer = rememberShareCardSharer()
    // No rating or mood: those are of the episode.
    val card = ShareCard.Log(
        watched = season?.let { stringResource(R.string.log_watched_code, it) } ?: stringResource(R.string.log_watched),
        headline = titleName,
        subtitle = null,
        rating = null,
        mood = null,
        poster = ShareCard.Poster(titleName, posterUrl),
    )
    val message = stringResource(R.string.share_card_log_message, season?.let { "$titleName · $it" } ?: titleName)
    TextButton(onClick = { sharer.share(card, message) }, enabled = !sharer.busy) {
        Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.stats_share), modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun Header(logged: TitleDetailViewModel.LoggedEpisode, posterUrl: String?) {
    Row(verticalAlignment = Alignment.Top) {
        HeaderText(logged, modifier = Modifier.weight(1f))
        ShareLogButton(logged, posterUrl)
    }
}

/** Shares this viewing as a story-sized card (#257); never the note. */
@Composable
private fun ShareLogButton(logged: TitleDetailViewModel.LoggedEpisode, posterUrl: String?) {
    val sharer = rememberShareCardSharer()
    val mood = logged.review.mood?.let { chosen ->
        MOODS.firstOrNull { it.first == chosen }?.second?.let { (emoji, label) ->
            stringResource(R.string.mood_chip, emoji, stringResource(label))
        }
    }
    val card = ShareCard.Log(
        watched = logged.code?.let { stringResource(R.string.log_watched_code, EpisodePlace.short(it, LocalResources.current)) }
            ?: stringResource(R.string.log_watched),
        // The episode's name as the headline; else the title's own.
        headline = logged.name ?: logged.titleName,
        subtitle = logged.titleName.takeIf { logged.name != null },
        rating = logged.review.rating,
        mood = mood,
        poster = ShareCard.Poster(logged.titleName, posterUrl),
    )
    val watched = logged.code?.let { "${logged.titleName} ${EpisodePlace.short(it, LocalResources.current)}" } ?: logged.titleName
    val message = stringResource(R.string.share_card_log_message, watched)
    IconButton(onClick = { sharer.share(card, message) }, enabled = !sharer.busy) {
        if (sharer.busy) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.share_card_log_share))
        }
    }
}

@Composable
private fun HeaderText(logged: TitleDetailViewModel.LoggedEpisode, modifier: Modifier = Modifier) {
    val time = logged.watchedAt.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = logged.code?.let { stringResource(R.string.log_watched_code, EpisodePlace.short(it, LocalResources.current)) }
                    ?: stringResource(R.string.log_watched),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        logged.name?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = stringResource(R.string.log_when, logged.titleName, time),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (logged.queued) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Icon(
                    Icons.Filled.CloudUpload,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.log_queued),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

/**
 * "6-day streak. Your best is 9 days." Only from two days: a one-day streak is
 * just today, and congratulating it would be noise.
 */
@Composable
private fun StreakLine(streak: TitleDetailViewModel.LoggedEpisode.Streak) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics(mergeDescendants = true) {},
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
        ) {
            Icon(
                Icons.Filled.LocalFireDepartment,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Column(modifier = Modifier.padding(start = 12.dp)) {
            Text(
                text = pluralStringResource(R.plurals.log_streak, streak.current, streak.current),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = if (streak.current >= streak.longest) {
                    stringResource(R.string.log_streak_longest)
                } else {
                    pluralStringResource(R.plurals.log_streak_best, streak.longest, streak.longest)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Five stars holding the ten-point scale: half a star is the odd number, a
 * whole star the even one, as rating apps people already know do it. A finger
 * can slide across the row to pick a value, so the halves need no precise tap;
 * tapping the current value again takes the rating back.
 */
@Composable
internal fun RatingBlock(
    rating: Int?,
    busy: Boolean,
    title: String = stringResource(R.string.log_rate_episode),
    onRating: (Int?) -> Unit,
) {
    val label = stringResource(R.string.cd_your_rating)
    val spoken = rating?.let { stringResource(R.string.log_rating_spoken, it) }
        ?: stringResource(R.string.library_not_rated)
    val haptics = LocalHapticFeedback.current
    var width by remember { mutableIntStateOf(1) }
    // The value under the finger while it is down, null otherwise.
    var dragging by remember { mutableStateOf<Int?>(null) }
    val shown = dragging ?: rating
    val latestBusy by rememberUpdatedState(busy)
    val latestRating by rememberUpdatedState(rating)
    val latestOnRating by rememberUpdatedState(onRating)
    val removeLabel = stringResource(R.string.cd_remove_rating)

    fun commit(picked: Int?, toggles: Boolean): Boolean {
        if (latestBusy) return false
        val next = if (toggles && picked == latestRating) null else picked
        if (next == latestRating) return false
        latestOnRating(next)
        return true
    }

    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    // Touches are measured from the left edge; in a right-to-left layout the
    // first star is on the right.
    fun valueAt(x: Float): Int {
        val fromStart = if (rtl) width - x else x
        return ceil(fromStart / (width / 10f)).toInt().coerceIn(1, 10)
    }

    fun preview(x: Float) {
        val value = valueAt(x)
        if (value != dragging) {
            dragging = value
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = shown?.let { stringResource(R.string.library_rating_value, it) }
                    ?: stringResource(R.string.library_not_rated),
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            modifier = Modifier
                .onSizeChanged { width = it.width.coerceAtLeast(1) }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (commit(valueAt(offset.x), toggles = true)) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset -> if (!latestBusy) preview(offset.x) },
                        onHorizontalDrag = { change, _ -> if (!latestBusy) preview(change.position.x) },
                        onDragEnd = {
                            dragging?.let { commit(it, toggles = false) }
                            dragging = null
                        },
                        onDragCancel = { dragging = null },
                    )
                }
                .clearAndSetSemantics {
                    contentDescription = label
                    stateDescription = spoken
                    progressBarRangeInfo = ProgressBarRangeInfo((rating ?: 0).toFloat(), 0f..10f, steps = 9)
                    setProgress { target ->
                        val rounded = target.roundToInt().coerceIn(0, 10)
                        commit(rounded.takeIf { it > 0 }, toggles = false)
                    }
                    if (rating != null) {
                        customActions = listOf(
                            CustomAccessibilityAction(removeLabel) { commit(null, toggles = false) },
                        )
                    }
                },
        ) {
            for (star in 1..5) {
                val fill = ((shown ?: 0) - (star - 1) * 2).coerceIn(0, 2)
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(52.dp)) {
                    Icon(
                        imageVector = when (fill) {
                            2 -> Icons.Filled.Star
                            1 -> Icons.AutoMirrored.Filled.StarHalf
                            else -> Icons.Outlined.StarOutline
                        },
                        contentDescription = null,
                        tint = if (fill > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(38.dp),
                    )
                }
            }
        }
        Text(
            text = stringResource(R.string.log_rating_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The moods on offer, each with an emoji and its label. */
internal val MOODS = listOf(
    ReviewWatch.Mood.HOOKED to ("🍿" to R.string.mood_hooked),
    ReviewWatch.Mood.MIND_BLOWN to ("🤯" to R.string.mood_mind_blown),
    ReviewWatch.Mood.LAUGHED to ("😂" to R.string.mood_laughed),
    ReviewWatch.Mood.MOVED to ("🥹" to R.string.mood_moved),
    ReviewWatch.Mood.TENSE to ("😬" to R.string.mood_tense),
    ReviewWatch.Mood.MEH to ("😐" to R.string.mood_meh),
)

/** One mood for the episode, as chips that wrap; the chosen one again takes it back. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MoodChips(mood: ReviewWatch.Mood?, onMood: (ReviewWatch.Mood?) -> Unit) {
    val haptics = LocalHapticFeedback.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            stringResource(R.string.log_mood_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MOODS.forEach { (option, look) ->
                val (emoji, label) = look
                val selected = option == mood
                FilterChip(
                    selected = selected,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onMood(if (selected) null else option)
                    },
                    label = { Text(stringResource(R.string.mood_chip, emoji, stringResource(label))) },
                )
            }
        }
    }
}

/** A short private note, saved when the field is left or the sheet closes. */
@Composable
internal fun NoteField(note: String, onNote: (String) -> Unit, onLeave: () -> Unit) {
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.log_note_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        OutlinedTextField(
            value = note,
            onValueChange = onNote,
            placeholder = { Text(stringResource(R.string.log_note_hint)) },
            minLines = 3,
            maxLines = 6,
            supportingText = { Text(stringResource(R.string.log_note_count, note.length, MAX_NOTE)) },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { state ->
                    if (focused && !state.isFocused) onLeave()
                    focused = state.isFocused
                },
        )
    }
}

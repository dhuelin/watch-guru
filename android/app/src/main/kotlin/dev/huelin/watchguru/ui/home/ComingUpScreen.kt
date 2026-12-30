package dev.huelin.watchguru.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.ComingUpResponse
import dev.huelin.watchguru.data.ComingUpLayout
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.PullScrollable
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.notifications.rememberListStateBelow
import dev.huelin.watchguru.ui.theme.card
import dev.huelin.watchguru.ui.theme.positive
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * Coming up: new episodes of the series in the library by the day they air,
 * as a list of the days with something on, a week strip or a month grid.
 *
 * Days only: the catalogue records the day an episode airs and not the hour,
 * so no time is ever shown.
 */
@Composable
fun ComingUpContent(
    byDay: Map<LocalDate, List<ComingUpGroup>>,
    layout: ComingUpLayout,
    window: ClosedRange<LocalDate>,
    onOpen: (ComingUpGroup) -> Unit,
    onOpenSearch: () -> Unit,
    card: (@Composable (Modifier) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val today = LocalDate.now()
    when (layout) {
        ComingUpLayout.LIST -> ComingUpList(byDay, today, onOpen, onOpenSearch, card, modifier)
        ComingUpLayout.WEEK -> ComingUpWeek(byDay, today, window, onOpen, card, modifier)
        ComingUpLayout.MONTH -> ComingUpMonth(byDay, today, window, onOpen, card, modifier)
    }
}

// region List

@Composable
private fun ComingUpList(
    byDay: Map<LocalDate, List<ComingUpGroup>>,
    today: LocalDate,
    onOpen: (ComingUpGroup) -> Unit,
    onOpenSearch: () -> Unit,
    card: (@Composable (Modifier) -> Unit)?,
    modifier: Modifier,
) {
    val upcoming = byDay.filterKeys { !it.isBefore(today) }
    if (upcoming.isEmpty()) {
        PullScrollable {
            FullScreenMessage(
                icon = Icons.Outlined.Event,
                message = stringResource(R.string.coming_up_empty),
                actionLabel = stringResource(R.string.action_find_something),
                onAction = onOpenSearch,
            )
        }
        return
    }
    val weekEnd = today.plusDays(7)
    val soon = upcoming.filterKeys { it.isBefore(weekEnd) }
    val later = upcoming.filterKeys { !it.isBefore(weekEnd) }.values.flatten()
    val todayLabel = stringResource(R.string.coming_up_today)
    val tomorrowLabel = stringResource(R.string.coming_up_tomorrow)

    LazyColumn(
        state = rememberListStateBelow(card),
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (card != null) item(key = "notifications") { card(Modifier) }
        soon.forEach { (day, entries) ->
            item(key = "head-$day") {
                DayHeader(dayTitle(day, today, todayLabel, tomorrowLabel), shortDate(day))
            }
            episodeCard(key = "day-$day", entries = entries, showDate = false, onOpen = onOpen)
        }
        if (later.isNotEmpty()) {
            // By month, one item per row, so months of a daily show load as
            // they scroll rather than all at once.
            item(key = "head-later") { DayHeader(stringResource(R.string.coming_up_later), null) }
            later.groupBy { YearMonth.from(it.first.airDate) }.forEach { (month, rows) ->
                item(key = "later-$month") {
                    Text(
                        text = monthTitle(month),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                }
                rows.forEach { row ->
                    item(key = "later-${row.first.episodeId}") {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.card),
                        ) {
                            ComingUpRow(row, showDate = true) { onOpen(row) }
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.episodeCard(
    key: String,
    entries: List<ComingUpGroup>,
    showDate: Boolean,
    onOpen: (ComingUpGroup) -> Unit,
) {
    item(key = key) { EpisodeCard(entries, showDate, onOpen) }
}

private fun dayTitle(day: LocalDate, today: LocalDate, todayLabel: String, tomorrowLabel: String): String = when (day) {
    today -> todayLabel
    today.plusDays(1) -> tomorrowLabel
    else -> day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
        .replaceFirstChar { it.titlecase(Locale.getDefault()) }
}

private fun monthTitle(month: YearMonth): String =
    month.format(DateTimeFormatter.ofPattern("LLLL yyyy", Locale.getDefault()))
        .replaceFirstChar { it.titlecase(Locale.getDefault()) }

private fun shortDate(day: LocalDate): String =
    day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()) + " " +
        day.format(DateTimeFormatter.ofPattern(dayMonthPattern(), Locale.getDefault()))

/** "9 Dec" or "Dec 9", in the order the locale writes it. */
private fun dayMonthPattern(): String =
    android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "dMMM")

// endregion

// region Week

@Composable
private fun ComingUpWeek(
    byDay: Map<LocalDate, List<ComingUpGroup>>,
    today: LocalDate,
    window: ClosedRange<LocalDate>,
    onOpen: (ComingUpGroup) -> Unit,
    card: (@Composable (Modifier) -> Unit)?,
    modifier: Modifier,
) {
    val firstDay = WeekFields.of(LocalLocale.current.platformLocale).firstDayOfWeek
    var weekStart by rememberSaveable { mutableStateOf(today.with(TemporalAdjusters.previousOrSame(firstDay))) }
    var selected by rememberSaveable { mutableStateOf(today) }
    val days = (0L until 7L).map { weekStart.plusDays(it) }
    val todayLabel = stringResource(R.string.coming_up_today)
    val tomorrowLabel = stringResource(R.string.coming_up_tomorrow)

    val canGoBack = !weekStart.minusDays(7).isBefore(window.start)
    val canGoForward = !weekStart.plusDays(13).isAfter(window.endInclusive)

    fun page(to: LocalDate) {
        weekStart = to
        val week = (0L until 7L).map { to.plusDays(it) }
        selected = week.firstOrNull { it == today }
            ?: week.firstOrNull { !byDay[it].isNullOrEmpty() }
            ?: to
    }

    LazyColumn(
        state = rememberListStateBelow(card),
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (card != null) item(key = "notifications") { card(Modifier) }
        item(key = "header") {
            val title = if (today in days) {
                stringResource(R.string.coming_up_this_week)
            } else {
                "${days.first().format(DateTimeFormatter.ofPattern(dayMonthPattern()))} – " +
                    days.last().format(DateTimeFormatter.ofPattern(dayMonthPattern()))
            }
            PagingHeader(
                title = title,
                previousDescription = stringResource(R.string.cd_previous_week),
                nextDescription = stringResource(R.string.cd_next_week),
                canGoBack = canGoBack,
                canGoForward = canGoForward,
                onBack = { page(weekStart.minusDays(7)) },
                onForward = { page(weekStart.plusDays(7)) },
                onToday = if (today in days) null else ({ page(today.with(TemporalAdjusters.previousOrSame(firstDay))) }),
            )
        }
        item(key = "strip") {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.pageSwipe(
                    onBack = if (canGoBack) ({ page(weekStart.minusDays(7)) }) else null,
                    onForward = if (canGoForward) ({ page(weekStart.plusDays(7)) }) else null,
                ),
            ) {
                days.forEach { day ->
                    DayCell(
                        day = day,
                        weekday = day.dayOfWeek.getDisplayName(TextStyle.SHORT, LocalLocale.current.platformLocale),
                        hasEpisodes = !byDay[day].isNullOrEmpty(),
                        isSelected = day == selected,
                        isToday = day == today,
                        isPast = day.isBefore(today),
                        onSelect = { selected = day },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        selectedDay(selected, byDay[selected].orEmpty(), dayTitle(selected, today, todayLabel, tomorrowLabel), onOpen)
    }
}

// endregion

// region Month

@Composable
private fun ComingUpMonth(
    byDay: Map<LocalDate, List<ComingUpGroup>>,
    today: LocalDate,
    window: ClosedRange<LocalDate>,
    onOpen: (ComingUpGroup) -> Unit,
    card: (@Composable (Modifier) -> Unit)?,
    modifier: Modifier,
) {
    var month by rememberSaveable { mutableStateOf(YearMonth.from(today)) }
    var selected by rememberSaveable { mutableStateOf(today) }
    val firstDay = WeekFields.of(LocalLocale.current.platformLocale).firstDayOfWeek
    val todayLabel = stringResource(R.string.coming_up_today)
    val tomorrowLabel = stringResource(R.string.coming_up_tomorrow)

    // Only months wholly inside what was loaded: half a month outside it
    // would show days as empty that were never asked for.
    val canGoBack = !month.minusMonths(1).atDay(1).isBefore(window.start)
    val canGoForward = !month.plusMonths(1).atEndOfMonth().isAfter(window.endInclusive)

    fun page(to: YearMonth) {
        month = to
        selected = if (YearMonth.from(today) == to) today else to.atDay(1)
    }

    LazyColumn(
        state = rememberListStateBelow(card),
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (card != null) item(key = "notifications") { card(Modifier) }
        item(key = "header") {
            PagingHeader(
                title = monthTitle(month),
                previousDescription = stringResource(R.string.cd_previous_month),
                nextDescription = stringResource(R.string.cd_next_month),
                canGoBack = canGoBack,
                canGoForward = canGoForward,
                onBack = { page(month.minusMonths(1)) },
                onForward = { page(month.plusMonths(1)) },
                onToday = if (YearMonth.from(today) == month) null else ({ page(YearMonth.from(today)) }),
            )
        }
        item(key = "weekdays") {
            Row {
                (0L until 7L).map { firstDay.plus(it) }.forEach { weekday ->
                    Text(
                        text = weekday.getDisplayName(TextStyle.NARROW, LocalLocale.current.platformLocale),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f).clearAndSetSemantics { },
                    )
                }
            }
        }
        item(key = "grid-$month") {
            Box(
                Modifier.pageSwipe(
                    onBack = if (canGoBack) ({ page(month.minusMonths(1)) }) else null,
                    onForward = if (canGoForward) ({ page(month.plusMonths(1)) }) else null,
                ),
            ) {
                MonthGrid(month, firstDay, byDay, selected, today) { selected = it }
            }
        }
        selectedDay(selected, byDay[selected].orEmpty(), dayTitle(selected, today, todayLabel, tomorrowLabel), onOpen)
    }
}

@Composable
private fun MonthGrid(
    month: YearMonth,
    firstDay: DayOfWeek,
    byDay: Map<LocalDate, List<ComingUpGroup>>,
    selected: LocalDate,
    today: LocalDate,
    onSelect: (LocalDate) -> Unit,
) {
    val leading = (month.atDay(1).dayOfWeek.value - firstDay.value + 7) % 7
    val slots: List<LocalDate?> = List(leading) { null } + (1..month.lengthOfMonth()).map { month.atDay(it) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        slots.chunked(7).forEach { week ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                week.forEach { day ->
                    if (day == null) {
                        Spacer(Modifier.weight(1f))
                    } else {
                        DayCell(
                            day = day,
                            weekday = null,
                            hasEpisodes = !byDay[day].isNullOrEmpty(),
                            isSelected = day == selected,
                            isToday = day == today,
                            isPast = day.isBefore(today),
                            onSelect = { onSelect(day) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                repeat(7 - week.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

// endregion

// region Shared pieces

private fun LazyListScope.selectedDay(
    day: LocalDate,
    entries: List<ComingUpGroup>,
    title: String,
    onOpen: (ComingUpGroup) -> Unit,
) {
    item(key = "selected-head") { DayHeader(title, shortDate(day)) }
    if (entries.isEmpty()) {
        item(key = "selected-empty") {
            Text(
                text = stringResource(R.string.coming_up_nothing_this_day),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        item(key = "selected-$day") { EpisodeCard(entries, showDate = false, onOpen = onOpen) }
    }
}

@Composable
private fun DayHeader(title: String, subtitle: String?) {
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .semantics(mergeDescendants = true) { heading() },
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PagingHeader(
    title: String,
    previousDescription: String,
    nextDescription: String,
    canGoBack: Boolean,
    canGoForward: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    /** Back to the page with today; null while that page is on screen. */
    onToday: (() -> Unit)? = null,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        IconButton(onClick = onBack, enabled = canGoBack) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = previousDescription)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f, fill = false).semantics { heading() },
            )
            if (onToday != null) {
                OutlinedButton(
                    onClick = onToday,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) { Text(stringResource(R.string.coming_up_today)) }
            }
        }
        IconButton(onClick = onForward, enabled = canGoForward) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = nextDescription)
        }
    }
}

/** One day of the week strip or month grid: its number and a dot when something airs. */
@Composable
private fun DayCell(
    day: LocalDate,
    weekday: String?,
    hasEpisodes: Boolean,
    isSelected: Boolean,
    isToday: Boolean,
    isPast: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    val content = when {
        isSelected -> MaterialTheme.colorScheme.onPrimary
        isPast -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurface
    }
    val shape = RoundedCornerShape(12.dp)
    val description = day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(LocalLocale.current.platformLocale))
    val newEpisodes = stringResource(R.string.cd_new_episodes)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
        modifier = modifier
            .heightIn(min = if (weekday == null) 48.dp else 64.dp)
            .clip(shape)
            .background(if (isSelected) accent else Color.Transparent)
            .then(if (isToday && !isSelected) Modifier.border(1.5.dp, accent, shape) else Modifier)
            .clickable(role = Role.Button, onClick = onSelect)
            .clearAndSetSemantics {
                contentDescription = if (hasEpisodes) "$description, $newEpisodes" else description
                selected = isSelected
            }
            .padding(vertical = 6.dp),
    ) {
        if (weekday != null) {
            Text(weekday, style = MaterialTheme.typography.labelSmall, color = content)
        }
        Text(
            text = day.dayOfMonth.toString(),
            style = if (weekday == null) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = content,
        )
        Box(
            Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(
                    when {
                        !hasEpisodes -> Color.Transparent
                        isSelected -> MaterialTheme.colorScheme.onPrimary
                        else -> accent
                    },
                ),
        )
    }
}

/** A day's episodes on one card, a divider between rows. */
@Composable
private fun EpisodeCard(entries: List<ComingUpGroup>, showDate: Boolean, onOpen: (ComingUpGroup) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.card),
    ) {
        entries.forEachIndexed { index, entry ->
            ComingUpRow(entry, showDate) { onOpen(entry) }
            if (index < entries.lastIndex) HorizontalDivider(Modifier.padding(start = 66.dp))
        }
    }
}

/** Poster, series, episode and badge; on the right where it streams, or in Later the date. */
@Composable
private fun ComingUpRow(group: ComingUpGroup, showDate: Boolean, onOpen: () -> Unit) {
    val entry = group.first
    val resources = LocalResources.current
    val place = group.firstPlace(resources)
    val episodeLine = group.placeRange(resources)?.let { range ->
        "$range · " + pluralStringResource(R.plurals.coming_up_episode_count, group.episodes.size, group.episodes.size)
    } ?: (entry.episodeName?.let { "$place · $it" } ?: place)
    // At large font scales the lines wrap instead of being cut.
    val maxLines = if (LocalDensity.current.fontScale > 1.3f) 3 else 1
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.coming_up_open_series), onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Poster(
            url = entry.posterUrl,
            title = entry.primaryTitle,
            // The title is read next to it; the poster would only repeat it.
            modifier = Modifier.width(42.dp).clearAndSetSemantics { },
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = entry.primaryTitle,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = episodeLine,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
            badgeText(group.kind)?.let { badge ->
                Text(
                    text = badge.uppercase(LocalLocale.current.platformLocale),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier
                        .padding(top = 3.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.tertiaryContainer)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (group.watched) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = stringResource(R.string.coming_up_watched),
                    tint = MaterialTheme.colorScheme.positive,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (showDate) {
                Text(
                    text = entry.airDate.format(DateTimeFormatter.ofPattern(dayMonthPattern())),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            entry.serviceName?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun badgeText(kind: ComingUpResponse.Kind): String? = when (kind) {
    ComingUpResponse.Kind.EPISODE, ComingUpResponse.Kind.unknown_default_open_api -> null
    ComingUpResponse.Kind.SERIES_PREMIERE -> stringResource(R.string.badge_series_premiere)
    ComingUpResponse.Kind.SEASON_PREMIERE -> stringResource(R.string.badge_new_season)
    ComingUpResponse.Kind.MID_SEASON_FINALE -> stringResource(R.string.badge_mid_season_finale)
    ComingUpResponse.Kind.SEASON_FINALE -> stringResource(R.string.badge_season_finale)
}

// endregion

/**
 * A sideways swipe pages like the arrows: towards the start edge is forward,
 * so right-to-left languages swipe the other way. Null stops at the edge of
 * what was loaded. The arrows stay for TalkBack and Switch Access.
 */
private fun Modifier.pageSwipe(onBack: (() -> Unit)?, onForward: (() -> Unit)?): Modifier = composed {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val threshold = with(LocalDensity.current) { 60.dp.toPx() }
    val back by rememberUpdatedState(onBack)
    val forward by rememberUpdatedState(onForward)
    var dragged by remember { mutableFloatStateOf(0f) }
    pointerInput(rtl, threshold) {
        detectHorizontalDragGestures(
            onDragStart = { dragged = 0f },
            onDragEnd = {
                if (kotlin.math.abs(dragged) > threshold) {
                    val towardsStart = if (rtl) dragged > 0 else dragged < 0
                    (if (towardsStart) forward else back)?.invoke()
                }
            },
            onHorizontalDrag = { _, amount -> dragged += amount },
        )
    }
}

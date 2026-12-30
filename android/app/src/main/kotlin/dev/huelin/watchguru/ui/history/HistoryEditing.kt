package dev.huelin.watchguru.ui.history

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.ReviewWatch
import dev.huelin.watchguru.api.models.StreamingServiceResponse
import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.data.EpisodePlace
import dev.huelin.watchguru.ui.components.DatesUntil
import dev.huelin.watchguru.ui.components.RoomySnackbarHost
import dev.huelin.watchguru.ui.detail.MAX_NOTE
import dev.huelin.watchguru.ui.detail.MOODS
import dev.huelin.watchguru.ui.detail.MoodChips
import dev.huelin.watchguru.ui.detail.NoteField
import dev.huelin.watchguru.ui.detail.RatingBlock
import dev.huelin.watchguru.ui.detail.TitleDetailViewModel
import dev.huelin.watchguru.ui.services.ServicePickerContent
import dev.huelin.watchguru.ui.services.ServicePickerSheet
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

// Localised rather than patterned. ofPattern("d MMM yyyy") takes its month
// NAME from the default locale but keeps English field order and punctuation,
// so a German device read "12 Okt. 2026" where German writes "12. Okt. 2026".
// ofLocalizedDate asks the locale for the whole arrangement, which is also
// what the iOS app has always done -- there it is .formatted(date:
// .abbreviated), and the two apps were rendering the same date differently.
private val EditDayFormat: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

/**
 * One filter row, above everything it scopes.
 *
 * Search, then what kind of thing, then where it was watched -- the same order
 * somebody would say them. Every change is a fresh request rather than a filter
 * over the page already loaded: the history is paged, and filtering a page
 * would search the last fifty viewings while calling itself a search of the
 * history.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Filters(
    query: String,
    type: HistoryType,
    serviceId: Long?,
    range: DateRange,
    services: List<StreamingServiceResponse>,
    onQuery: (String) -> Unit,
    onType: (HistoryType) -> Unit,
    onService: (Long?) -> Unit,
    onRange: (DateRange) -> Unit,
) {
    var pickingRange by rememberSaveable { mutableStateOf(false) }
    var pickingService by rememberSaveable { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            singleLine = true,
            label = { Text(stringResource(R.string.history_search_label)) },
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).horizontalScroll(rememberScrollState()),
        ) {
            HistoryType.entries.forEach { option ->
                FilterChip(
                    selected = type == option,
                    onClick = { onType(option) },
                    label = { Text(stringResource(option.label())) },
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            // "What did I watch last October" is the question, so the span of
            // days is a filter like any other rather than something buried in a
            // menu.
            FilterChip(
                selected = !range.isAnyTime,
                onClick = { pickingRange = true },
                label = { Text(range.label()) },
            )
            if (!range.isAnyTime) {
                TextButton(onClick = { onRange(DateRange.any()) }) {
                    Text(stringResource(R.string.history_clear_dates))
                }
            }
        }

        if (services.isNotEmpty()) {
            // One chip that opens a searchable list (#537), not a chip per
            // service: a country's sixty services are a row nobody scrolls.
            FilterChip(
                selected = serviceId != null,
                onClick = { pickingService = true },
                label = {
                    Text(services.firstOrNull { it.id == serviceId }?.name
                        ?: stringResource(R.string.history_any_service))
                },
                trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null) },
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }

    if (pickingService) {
        ServicePickerSheet(
            title = stringResource(R.string.history_service_title),
            noneLabel = stringResource(R.string.history_any_service),
            services = services,
            selected = serviceId,
            onPick = {
                pickingService = false
                if (it != serviceId) onService(it)
            },
            onDismiss = { pickingService = false },
        )
    }

    if (pickingRange) {
        DateRangeDialog(
            range = range,
            onDismiss = { pickingRange = false },
            onPick = { picked ->
                onRange(picked)
                pickingRange = false
            },
        )
    }
}

/**
 * Picking the span of days, both bounds inclusive.
 *
 * One range picker rather than two date fields: the pair is a single idea, and
 * two fields invite a start after its end -- a state that has to be either
 * validated or rendered as an empty history, and neither is worth the fields.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateRangeDialog(
    range: DateRange,
    onDismiss: () -> Unit,
    onPick: (DateRange) -> Unit,
) {
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = range.from?.let { utcMillis(it) },
        initialSelectedEndDateMillis = range.to?.let { utcMillis(it) },
    )

    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                // An end alone is a bound too: "everything up to March" is a
                // question people ask. Only both being absent means any time.
                onPick(DateRange(state.selectedStartDateMillis?.let(::utcDate),
                        state.selectedEndDateMillis?.let(::utcDate)))
            }) { Text(stringResource(R.string.action_done)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    ) {
        DateRangePicker(state = state)
    }
}

/**
 * The picker works in UTC midnights, so both directions convert in UTC.
 *
 * Reading a selection back in the local zone is what slides the day the user
 * tapped by one for anybody east or west of it.
 */
private fun utcMillis(date: LocalDate): Long =
    date.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()

private fun utcDate(millis: Long): LocalDate =
    Instant.ofEpochMilli(millis).atZone(ZoneId.of("UTC")).toLocalDate()

@Composable
private fun DateRange.label(): String = when {
    isAnyTime -> stringResource(R.string.history_any_time)
    from != null && to != null ->
        from.format(EditDayFormat) + " – " + to.format(EditDayFormat)
    from != null -> stringResource(R.string.history_since, from.format(EditDayFormat))
    else -> stringResource(R.string.history_until, to!!.format(EditDayFormat))
}

private fun HistoryType.label() = when (this) {
    HistoryType.ALL -> R.string.history_filter_all
    HistoryType.FILMS -> R.string.history_filter_films
    HistoryType.SERIES -> R.string.history_filter_series
}

/**
 * Correcting one entry: when it was watched, where, and what was said of it.
 *
 * A date rather than a date and a time. Nobody remembers that they started a
 * film at 20:47, and asking for a precision the user does not have invites a
 * wrong answer; the time of day is kept from the original event so a correction
 * to the date changes only the date.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditEventSheet(
    event: WatchEventResponse,
    services: List<StreamingServiceResponse>,
    onDismiss: () -> Unit,
    onSave: (Instant?, Long?, ReviewWatch?) -> Unit,
    /** The screen's own sits under the sheet. */
    snackbar: SnackbarHostState,
) {
    val zone = remember { ZoneId.systemDefault() }
    val originalDate = remember(event.id) { event.watchedAt.atZoneSameInstant(zone).toLocalDate() }
    val originalTime = remember(event.id) { event.watchedAt.atZoneSameInstant(zone).toLocalTime() }

    // As it was when the sheet opened, like the date: the list may be read
    // again meanwhile, and a service left alone must not be sent.
    val originalService = remember(event.id) { event.streamingServiceId }

    var date by rememberSaveable(event.id) { mutableStateOf(originalDate) }
    var service by rememberSaveable(event.id) { mutableStateOf(originalService) }
    var pickingDate by rememberSaveable(event.id) { mutableStateOf(false) }
    var pickingService by rememberSaveable(event.id) { mutableStateOf(false) }
    val said = remember(event.id) {
        TitleDetailViewModel.LoggedEpisode.Review(
            rating = event.rating,
            // One this app does not know cannot be sent back: saving clears it.
            mood = MOODS.firstOrNull { (mood, _) -> mood.name == event.mood?.name }?.first,
            note = event.note.orEmpty(),
        )
    }
    var rating by rememberSaveable(event.id) { mutableStateOf(said.rating) }
    var mood by rememberSaveable(event.id) { mutableStateOf(said.mood) }
    var note by rememberSaveable(event.id) { mutableStateOf(said.note) }
    val review = TitleDetailViewModel.LoggedEpisode.Review(rating, mood, note)
    val reviewChanged = !review.sameContentAs(said)
    // The service already on the entry stays a choice even when this
    // country's list leaves it out (#537): a viewing synced from abroad, or
    // recorded before the list was trimmed, must still show where it was.
    val choices = remember(event.id, services) { servicesWithCurrent(event, services) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // Whole at once: half open, Save would be below the edge.
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
        // Only Cancel drops a note that was typed, as on iOS.
        sheetGesturesEnabled = !reviewChanged,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = !reviewChanged,
            shouldDismissOnClickOutside = !reviewChanged,
        ),
    ) {
        if (pickingService) {
            // In place of the editor, not a second sheet on top of it (#537).
            BackHandler { pickingService = false }
            ServicePickerContent(
                title = stringResource(R.string.history_watched_where),
                // No "not recorded" row: an edit sends only what changed, and
                // a missing service means "leave it as it is" to the server.
                noneLabel = null,
                services = choices,
                selected = service,
                onPick = {
                    service = it
                    pickingService = false
                },
                modifier = Modifier.weight(1f, fill = false).padding(bottom = 24.dp),
                onBack = { pickingService = false },
            )
        } else {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
            ) {
                Text(text = event.primaryTitle, style = MaterialTheme.typography.titleMedium)
                event.episodeCode?.let {
                    // Read short, heard in full (#381).
                    val heard = listOfNotNull(EpisodePlace.spoken(it, LocalResources.current), event.episodeName).joinToString(" · ")
                    Text(
                        text = listOfNotNull(EpisodePlace.short(it, LocalResources.current), event.episodeName).joinToString(" · "),
                        modifier = Modifier.clearAndSetSemantics { contentDescription = heard },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text(
                    text = stringResource(R.string.history_watched_on),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(top = 16.dp),
                )
                AssistChip(
                    onClick = { pickingDate = true },
                    label = { Text(date.format(EditDayFormat)) },
                    modifier = Modifier.padding(top = 4.dp),
                )

                if (choices.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.history_watched_where),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    // A chip that opens a searchable list (#537), as the date
                    // chip above opens a calendar.
                    AssistChip(
                        onClick = { pickingService = true },
                        label = {
                            Text(choices.firstOrNull { it.id == service }?.name
                                ?: stringResource(R.string.history_not_recorded))
                        },
                        trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null) },
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }

                // As on the sheet after "Mark watched" (#456).
                Column(
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier.padding(top = 24.dp),
                ) {
                    RatingBlock(rating, busy = false, title = stringResource(R.string.library_your_rating)) { rating = it }
                    MoodChips(mood) { mood = it }
                    NoteField(note = note, onNote = { note = it.take(MAX_NOTE) }, onLeave = {})
                }

                Row(modifier = Modifier.padding(top = 24.dp)) {
                    Button(
                        onClick = {
                            // Only what changed is sent: null leaves a field alone
                            // server-side, so an untouched service is not resent
                            // and cannot be got wrong on the way.
                            val movedTo = if (date == originalDate) null
                            // Today at a time still to come is the future too.
                            else date.atTime(originalTime).atZone(zone).toInstant().coerceAtMost(Instant.now())
                            val movedService = if (service == originalService) null else service
                            onSave(movedTo, movedService, if (reviewChanged) review.asSent() else null)
                        },
                        enabled = date != originalDate || service != originalService || reviewChanged,
                    ) {
                        Text(stringResource(R.string.action_save))
                    }
                    TextButton(onClick = onDismiss, modifier = Modifier.padding(start = 8.dp)) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
            }
        }
        // An earlier correction that was refused, while this one is open.
        RoomySnackbarHost(snackbar)
    }

    if (pickingDate) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli(),
            selectableDates = DatesUntil(LocalDate.now(zone)),
        )
        DatePickerDialog(
            onDismissRequest = { pickingDate = false },
            confirmButton = {
                TextButton(onClick = {
                    // The picker works in UTC midnights; reading it back in UTC
                    // is what keeps the date the user tapped from sliding by a
                    // day for anybody east or west of it.
                    state.selectedDateMillis?.let { millis ->
                        date = Instant.ofEpochMilli(millis).atZone(ZoneId.of("UTC")).toLocalDate()
                    }
                    pickingDate = false
                }) { Text(stringResource(R.string.action_done)) }
            },
            dismissButton = {
                TextButton(onClick = { pickingDate = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        ) {
            DatePicker(state = state)
        }
    }
}

/** The services to choose from, with the one already on the entry first if the list lacks it. */
internal fun servicesWithCurrent(
    event: WatchEventResponse,
    services: List<StreamingServiceResponse>,
): List<StreamingServiceResponse> {
    val id = event.streamingServiceId ?: return services
    val name = event.streamingServiceName ?: return services
    if (services.any { it.id == id }) return services
    return listOf(StreamingServiceResponse(id = id, name = name, slug = "", supportsSync = false)) + services
}

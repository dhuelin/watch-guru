package dev.huelin.watchguru.ui.home

import android.content.res.Resources
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.ComingUpResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.ComingUpLayout
import dev.huelin.watchguru.data.EpisodePlace
import dev.huelin.watchguru.data.HomePrefs
import dev.huelin.watchguru.data.HomeSection
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.ui.components.UiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale
import javax.inject.Inject

/**
 * Coming up: episodes of the series in the library by the day they air, and
 * which half of Home is showing.
 *
 * Loads one window of days, from the start of the week holding the 1st of
 * this month to as far ahead as the server serves in one go, so the list,
 * the week strip and the month grid all read from the same answer.
 */
@HiltViewModel
class ComingUpViewModel @Inject constructor(
    private val repository: WatchGuruRepository,
    private val prefs: HomePrefs,
) : ViewModel() {

    val section: StateFlow<HomeSection> = prefs.section
    val layout: StateFlow<ComingUpLayout> = prefs.layout

    private val _state = MutableStateFlow<UiState<Map<LocalDate, List<ComingUpGroup>>>>(UiState.Loading)
    /** Rows by day, days in calendar order. */
    val state: StateFlow<UiState<Map<LocalDate, List<ComingUpGroup>>>> = _state.asStateFlow()

    /** When the last load finished, so returning from a title screen does not refetch 200 days every time. */
    private var loadedAt = 0L

    private val _window = MutableStateFlow(window(LocalDate.now(), Locale.getDefault()))
    /** The days loaded; week and month paging stop at its edges. */
    val window: StateFlow<ClosedRange<LocalDate>> = _window.asStateFlow()

    private var loading: Job? = null

    init {
        if (prefs.section.value == HomeSection.COMING_UP) refresh()
    }

    fun selectSection(section: HomeSection) {
        prefs.setSection(section)
        if (section == HomeSection.COMING_UP && _state.value !is UiState.Content) refresh()
    }

    fun selectLayout(layout: ComingUpLayout) = prefs.setLayout(layout)

    /**
     * Back on screen: reload only if Coming up is the half showing, and at
     * most once a minute. Air dates move in days, not seconds.
     */
    fun onResume() {
        if (prefs.section.value != HomeSection.COMING_UP) return
        if (_state.value !is UiState.Content || System.currentTimeMillis() - loadedAt > RESUME_REFRESH_MS) refresh()
    }

    fun refresh() {
        loading?.cancel()
        val range = window(LocalDate.now(), Locale.getDefault())
        _window.value = range
        loading = viewModelScope.launch {
            _state.value = when (val current = _state.value) {
                is UiState.Content -> UiState.Refreshing(current.value)
                is UiState.Refreshing -> current
                else -> UiState.Loading
            }
            _state.value = when (val result = repository.comingUp(range.start, range.endInclusive)) {
                // Content even when empty: the week and month views still
                // draw their calendar, and say there is nothing on it.
                is ApiResult.Success -> {
                    loadedAt = System.currentTimeMillis()
                    UiState.Content(group(result.value))
                }
                // A failed refresh keeps the calendar that was on screen.
                is ApiResult.Failure -> (_state.value as? UiState.Refreshing)
                    ?.let { UiState.Content(it.stale) }
                    ?: UiState.Error(result)
            }
        }
    }

    companion object {
        /** The longest window the server serves in one request. */
        const val WINDOW_DAYS = 200L

        private const val RESUME_REFRESH_MS = 60_000L

        /**
         * One row per series per day, days in order. A whole season dropped
         * at once is one row rather than eight saying the same thing.
         */
        fun group(episodes: List<ComingUpResponse>): Map<LocalDate, List<ComingUpGroup>> =
            episodes.groupBy { it.airDate }.toSortedMap().mapValues { (_, day) ->
                day.groupBy { it.titleId }.values.map { ComingUpGroup(it) }
            }

        fun window(today: LocalDate, locale: Locale): ClosedRange<LocalDate> {
            val firstDay: DayOfWeek = WeekFields.of(locale).firstDayOfWeek
            val start = today.withDayOfMonth(1).with(TemporalAdjusters.previousOrSame(firstDay))
            return start..start.plusDays(WINDOW_DAYS - 1)
        }
    }
}

/** A series' episodes airing on one day, in broadcast order; never empty. */
data class ComingUpGroup(val episodes: List<ComingUpResponse>) {
    val first: ComingUpResponse get() = episodes.first()

    /** Every episode on the row is in the watch history; false when the server is too old to say. */
    val watched: Boolean get() = episodes.all { it.watched == true }

    /** The one badge: a premiere before a finale, since a dropped season holds both and the start is the news. */
    val kind: ComingUpResponse.Kind
        get() = listOf(
            ComingUpResponse.Kind.SERIES_PREMIERE,
            ComingUpResponse.Kind.SEASON_PREMIERE,
            ComingUpResponse.Kind.SEASON_FINALE,
            ComingUpResponse.Kind.MID_SEASON_FINALE,
        ).firstOrNull { kind -> episodes.any { it.kind == kind } } ?: ComingUpResponse.Kind.EPISODE

    /** First and last episode of a dropped season, shown as "S2 E1–E8"; null for a single episode. */
    val range: Pair<EpisodePlace, EpisodePlace>?
        get() {
            if (episodes.size == 1) return null
            val last = episodes.last()
            return EpisodePlace(first.seasonNumber, first.episodeNumber) to
                EpisodePlace(last.seasonNumber, last.episodeNumber)
        }

    /** "S2 E1–E8", or "S2 E9–S3 E2" across seasons; null for a single episode. */
    fun placeRange(resources: Resources): String? = range?.let { (from, to) -> from.rangeTo(to, resources) }

    /** The first episode's place, "S2 E5". */
    fun firstPlace(resources: Resources): String = EpisodePlace(first.seasonNumber, first.episodeNumber).short(resources)
}

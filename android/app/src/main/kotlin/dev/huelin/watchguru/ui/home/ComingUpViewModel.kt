package dev.huelin.watchguru.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.ComingUpResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.ComingUpLayout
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

    private val _state = MutableStateFlow<UiState<Map<LocalDate, List<ComingUpResponse>>>>(UiState.Loading)
    /** Episodes by day, days in calendar order. */
    val state: StateFlow<UiState<Map<LocalDate, List<ComingUpResponse>>>> = _state.asStateFlow()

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

    /** Back on screen: reload only if Coming up is the half showing. */
    fun onResume() {
        if (prefs.section.value == HomeSection.COMING_UP) refresh()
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
                is ApiResult.Success -> UiState.Content(result.value.groupBy { it.airDate }.toSortedMap())
                is ApiResult.Failure -> UiState.Error(result)
            }
        }
    }

    companion object {
        /** The longest window the server serves in one request. */
        const val WINDOW_DAYS = 200L

        fun window(today: LocalDate, locale: Locale): ClosedRange<LocalDate> {
            val firstDay: DayOfWeek = WeekFields.of(locale).firstDayOfWeek
            val start = today.withDayOfMonth(1).with(TemporalAdjusters.previousOrSame(firstDay))
            return start..start.plusDays(WINDOW_DAYS - 1)
        }
    }
}

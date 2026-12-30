package dev.huelin.watchguru.ui.detail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.apis.TitleControllerApi
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.navigation.Routes
import dev.huelin.watchguru.ui.navigation.TitleId
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Finds our title for a link that names it by TMDB's kind and number (#466). */
@HiltViewModel
class LinkedTitleViewModel @Inject constructor(
    private val repository: WatchGuruRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val type = when (savedStateHandle.get<String>(Routes.ARG_TITLE_KIND)) {
        "movie" -> TitleControllerApi.TitleTypeImportTitle.MOVIE
        "tv" -> TitleControllerApi.TitleTypeImportTitle.TV_SERIES
        else -> null
    }
    private val providerId: Long = checkNotNull(savedStateHandle[Routes.ARG_PROVIDER_ID])

    private val _title = MutableStateFlow<UiState<TitleId>>(UiState.Loading)
    val title: StateFlow<UiState<TitleId>> = _title.asStateFlow()

    init {
        resolve()
    }

    fun resolve() {
        if (type == null) {
            _title.value = UiState.Error(ApiResult.Failure.NotFound)
            return
        }
        _title.value = UiState.Loading
        viewModelScope.launch {
            _title.value = when (val result = repository.importTitle(type, providerId)) {
                is ApiResult.Success -> UiState.Content(TitleId(result.value.id))
                is ApiResult.Failure -> UiState.Error(result)
            }
        }
    }
}

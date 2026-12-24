package dev.huelin.watchguru.ui.lists

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.ListDetailResponse
import dev.huelin.watchguru.api.models.ListSummaryResponse
import dev.huelin.watchguru.api.models.SharedListResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.ListsRepository
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.navigation.Routes
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The user's custom lists (#256), most recently changed first. */
@HiltViewModel
class ListsViewModel @Inject constructor(
    private val repository: ListsRepository,
) : ViewModel() {

    private val _lists = MutableStateFlow<UiState<List<ListSummaryResponse>>>(UiState.Loading)
    val lists: StateFlow<UiState<List<ListSummaryResponse>>> = _lists.asStateFlow()

    /** A change the server refused, for a snackbar. */
    private val _failure = MutableStateFlow<ApiResult.Failure?>(null)
    val failure: StateFlow<ApiResult.Failure?> = _failure.asStateFlow()

    /** A list just made, for the screen to open. */
    private val _created = MutableStateFlow<ListDetailResponse?>(null)
    val created: StateFlow<ListDetailResponse?> = _created.asStateFlow()

    private var loading: Job? = null

    /** Also on every return to the screen, so a list changed on its own screen shows as it is. */
    fun refresh() {
        loading?.cancel()
        loading = viewModelScope.launch {
            val current = _lists.value.contentOrNull()
            if (current != null) _lists.value = UiState.Refreshing(current)
            _lists.value = when (val result = repository.lists()) {
                is ApiResult.Success -> if (result.value.isEmpty()) UiState.Empty else UiState.Content(result.value)
                is ApiResult.Failure -> if (current != null) UiState.Content(current) else UiState.Error(result)
            }
        }
    }

    fun create(name: String, description: String) {
        viewModelScope.launch {
            when (val result = repository.create(name.trim(), description.trim().ifEmpty { null })) {
                is ApiResult.Success -> {
                    _created.value = result.value
                    refresh()
                }
                is ApiResult.Failure -> _failure.value = result
            }
        }
    }

    fun createdOpened() {
        _created.value = null
    }

    /** At once; back if the server refuses. */
    fun delete(list: ListSummaryResponse) {
        val before = _lists.value.contentOrNull() ?: return
        val remaining = before.filterNot { it.id == list.id }
        _lists.value = if (remaining.isEmpty()) UiState.Empty else UiState.Content(remaining)
        viewModelScope.launch {
            val result = repository.delete(list.id)
            if (result is ApiResult.Failure) {
                _lists.value = UiState.Content(before)
                _failure.value = result
            }
        }
    }

    fun failureShown() {
        _failure.value = null
    }
}

/** One list and its titles, in the owner's order. */
@HiltViewModel
class ListDetailViewModel @Inject constructor(
    private val repository: ListsRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val listId: Long = checkNotNull(savedStateHandle[Routes.ARG_LIST_ID])

    private val _list = MutableStateFlow<UiState<ListDetailResponse>>(UiState.Loading)
    val list: StateFlow<UiState<ListDetailResponse>> = _list.asStateFlow()

    private val _failure = MutableStateFlow<ApiResult.Failure?>(null)
    val failure: StateFlow<ApiResult.Failure?> = _failure.asStateFlow()

    /** Set once the list is deleted, so the screen can go back. */
    private val _deleted = MutableStateFlow(false)
    val deleted: StateFlow<Boolean> = _deleted.asStateFlow()

    private var loading: Job? = null

    fun refresh() {
        loading?.cancel()
        loading = viewModelScope.launch {
            val current = _list.value.contentOrNull()
            _list.value = current?.let { UiState.Refreshing(it) } ?: UiState.Loading
            val result = repository.list(listId)
            // A drag made while this loaded wins over the server's older
            // order; the drag's own save brings the server up to date.
            if (orderChanged || sending?.isActive == true) {
                _list.value.contentOrNull()?.let { _list.value = UiState.Content(it) }
                return@launch
            }
            _list.value = when (result) {
                is ApiResult.Success -> UiState.Content(result.value)
                is ApiResult.Failure -> if (current != null) UiState.Content(current) else UiState.Error(result)
            }
        }
    }

    fun remove(titleId: Long) {
        val before = _list.value.contentOrNull() ?: return
        _list.value = UiState.Content(before.copy(items = before.items.filterNot { it.titleId == titleId }))
        viewModelScope.launch {
            val result = repository.remove(listId, titleId)
            if (result is ApiResult.Failure) {
                _list.value = UiState.Content(before)
                _failure.value = result
            }
        }
    }

    /** Moves a title on screen at once; the order is sent when the drag ends. */
    fun move(fromTitleId: Long, toTitleId: Long) {
        val current = _list.value.contentOrNull() ?: return
        val items = current.items.toMutableList()
        val from = items.indexOfFirst { it.titleId == fromTitleId }
        val to = items.indexOfFirst { it.titleId == toTitleId }
        if (from < 0 || to < 0 || from == to) return
        items.add(to, items.removeAt(from))
        _list.value = UiState.Content(current.copy(items = items))
        orderChanged = true
    }

    /** Moves one place up or down, for TalkBack's actions and the row menu. */
    fun step(titleId: Long, by: Int) {
        val current = _list.value.contentOrNull() ?: return
        val index = current.items.indexOfFirst { it.titleId == titleId }
        val target = index + by
        if (index < 0 || target !in current.items.indices) return
        move(titleId, current.items[target].titleId)
        saveOrder()
    }

    private var pendingOrder: List<Long>? = null
    private var orderChanged = false
    private var sending: Job? = null

    /**
     * Sends the order on screen. Moves made while one is on its way wait and
     * go as one, so an older answer never undoes a newer move. A 409 means
     * another device changed the list: the screen then shows it as it is.
     */
    fun saveOrder() {
        // A tap on the handle, or a drag that ends where it began, sends nothing.
        if (!orderChanged) return
        orderChanged = false
        pendingOrder = _list.value.contentOrNull()?.items?.map { it.titleId } ?: return
        if (sending?.isActive == true) return
        sending = viewModelScope.launch {
            while (true) {
                val order = pendingOrder ?: break
                pendingOrder = null
                when (val result = repository.reorder(listId, order)) {
                    is ApiResult.Success -> {
                        // A title removed while this was on its way must not come back.
                        val shown = _list.value.contentOrNull()?.items?.map { it.titleId }?.toSet()
                        if (pendingOrder == null && shown == result.value.items.map { it.titleId }.toSet()) {
                            _list.value = UiState.Content(result.value)
                        }
                    }
                    is ApiResult.Failure -> {
                        pendingOrder = null
                        if (!(result is ApiResult.Failure.Unexpected && result.status == 409)) _failure.value = result
                        refresh()
                    }
                }
            }
        }
    }

    fun setNote(titleId: Long, note: String) {
        viewModelScope.launch {
            when (val result = repository.setNote(listId, titleId, note.trim())) {
                is ApiResult.Success -> {
                    val current = _list.value.contentOrNull() ?: return@launch
                    _list.value = UiState.Content(
                        current.copy(items = current.items.map { if (it.titleId == titleId) result.value else it }),
                    )
                }
                is ApiResult.Failure -> _failure.value = result
            }
        }
    }

    fun update(name: String, description: String) {
        viewModelScope.launch {
            when (val result = repository.update(listId, name.trim(), description.trim())) {
                is ApiResult.Success -> _list.value = UiState.Content(result.value)
                is ApiResult.Failure -> _failure.value = result
            }
        }
    }

    /** A link to hand to the share sheet, once sharing has just been turned on. */
    private val _shareLink = MutableStateFlow<String?>(null)
    val shareLink: StateFlow<String?> = _shareLink.asStateFlow()

    /** Shares the list by link (then offers the share sheet) or takes the link back. */
    fun setShared(shared: Boolean) {
        viewModelScope.launch {
            when (val result = repository.setShared(listId, shared)) {
                is ApiResult.Success -> {
                    _list.value = UiState.Content(result.value)
                    if (shared) _shareLink.value = result.value.shareToken?.let(::sharedListUrl)
                }
                is ApiResult.Failure -> _failure.value = result
            }
        }
    }

    fun shareLinkShown() {
        _shareLink.value = null
    }

    fun delete() {
        viewModelScope.launch {
            when (val result = repository.delete(listId)) {
                is ApiResult.Success -> _deleted.value = true
                is ApiResult.Failure -> _failure.value = result
            }
        }
    }

    fun failureShown() {
        _failure.value = null
    }
}

/** Somebody's list, read-only, opened from the link they shared (#295). */
@HiltViewModel
class SharedListViewModel @Inject constructor(
    private val repository: ListsRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val token: String = checkNotNull(savedStateHandle[Routes.ARG_SHARE_TOKEN])

    private val _list = MutableStateFlow<UiState<SharedListResponse>>(UiState.Loading)
    val list: StateFlow<UiState<SharedListResponse>> = _list.asStateFlow()

    // Before init, whose refresh sets it.
    private var loading: Job? = null

    init {
        refresh()
    }

    /** The newest request wins, so two quick pulls cannot answer out of order. */
    fun refresh() {
        loading?.cancel()
        loading = viewModelScope.launch {
            val current = _list.value.contentOrNull()
            _list.value = current?.let { UiState.Refreshing(it) } ?: UiState.Loading
            _list.value = when (val result = repository.shared(token)) {
                is ApiResult.Success -> UiState.Content(result.value)
                is ApiResult.Failure -> if (current != null) UiState.Content(current) else UiState.Error(result)
            }
        }
    }
}

/**
 * "Add to list" for the title on screen: every list, ticked where the title
 * is on it already; a tap puts it on or takes it off at once.
 */
@HiltViewModel
class AddToListViewModel @Inject constructor(
    private val repository: ListsRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val titleId: Long = checkNotNull(savedStateHandle[Routes.ARG_TITLE_ID])

    private val _lists = MutableStateFlow<UiState<List<ListSummaryResponse>>>(UiState.Loading)
    val lists: StateFlow<UiState<List<ListSummaryResponse>>> = _lists.asStateFlow()

    /** Lists with a change on its way, so a second tap waits for the first. */
    private val _busy = MutableStateFlow<Set<Long>>(emptySet())
    val busy: StateFlow<Set<Long>> = _busy.asStateFlow()

    private val _failure = MutableStateFlow<ApiResult.Failure?>(null)
    val failure: StateFlow<ApiResult.Failure?> = _failure.asStateFlow()

    fun load() {
        viewModelScope.launch {
            _lists.value = when (val result = repository.lists(containing = titleId)) {
                is ApiResult.Success -> if (result.value.isEmpty()) UiState.Empty else UiState.Content(result.value)
                is ApiResult.Failure -> _lists.value.contentOrNull()?.let { UiState.Content(it) } ?: UiState.Error(result)
            }
        }
    }

    /**
     * In place rather than reloaded: the server sorts by the latest change,
     * and a list jumping to the top under the finger would make the next tap
     * land on another one.
     */
    fun toggle(list: ListSummaryResponse) {
        if (list.id in _busy.value) return
        _busy.value = _busy.value + list.id
        viewModelScope.launch {
            val wasOn = list.containsTitle == true
            val result = if (wasOn) repository.remove(list.id, titleId) else repository.add(list.id, titleId)
            when (result) {
                is ApiResult.Success -> {
                    val current = _lists.value.contentOrNull()
                    if (current != null) {
                        _lists.value = UiState.Content(
                            current.map {
                                if (it.id == list.id) {
                                    it.copy(containsTitle = !wasOn, itemCount = it.itemCount + if (wasOn) -1 else 1)
                                } else {
                                    it
                                }
                            },
                        )
                    }
                }
                is ApiResult.Failure -> _failure.value = result
            }
            _busy.value = _busy.value - list.id
        }
    }

    /** A list just made gets the title at once: that is why it was made. */
    fun createWithTitle(name: String, description: String) {
        viewModelScope.launch {
            when (val made = repository.create(name.trim(), description.trim().ifEmpty { null })) {
                is ApiResult.Success -> {
                    val added = repository.add(made.value.id, titleId)
                    if (added is ApiResult.Failure) _failure.value = added
                    load()
                }
                is ApiResult.Failure -> _failure.value = made
            }
        }
    }

    fun failureShown() {
        _failure.value = null
    }
}

package dev.huelin.watchguru.ui.trakt

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.SyncResultResponse
import dev.huelin.watchguru.api.models.TraktStatusResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.TraktCallback
import dev.huelin.watchguru.data.TraktCallbacks
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Connecting Trakt.
 *
 * Authorising happens in a browser, so this screen cannot watch it happen: the
 * user leaves, approves, and Trakt sends the browser back to the app through
 * [dev.huelin.watchguru.TraktCallbackActivity]. [load] runs again when the
 * screen resumes, and that is when it finishes the flow with whatever callback
 * arrived -- under this app's session, which is what stops a forwarded
 * authorisation link from connecting somebody else's Trakt account.
 */
@HiltViewModel
class TraktViewModel @Inject constructor(
    private val repository: WatchGuruRepository,
    private val callbacks: TraktCallbacks,
    private val profileEvents: ProfileEvents,
) : ViewModel() {

    private val _status = MutableStateFlow<UiState<TraktStatusResponse>>(UiState.Loading)
    val status: StateFlow<UiState<TraktStatusResponse>> = _status.asStateFlow()

    /** Where to send the user to approve; consumed by the screen once opened. */
    private val _authorizeUrl = MutableStateFlow<String?>(null)
    val authorizeUrl: StateFlow<String?> = _authorizeUrl.asStateFlow()

    /** What the last manual sync did, shown until the user leaves. */
    private val _lastSync = MutableStateFlow<SyncResultResponse?>(null)
    val lastSync: StateFlow<SyncResultResponse?> = _lastSync.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** A string resource, looked up by the screen, so it follows the app's language. */
    private val _error = MutableStateFlow<Int?>(null)
    val error: StateFlow<Int?> = _error.asStateFlow()

    private var loading: Job? = null

    init {
        load()
    }

    fun load() {
        callbacks.take()?.let {
            complete(it)
            return
        }
        loading?.cancel()
        loading = viewModelScope.launch {
            _status.value = when (val current = _status.value) {
                is UiState.Content -> UiState.Refreshing(current.value)
                else -> UiState.Loading
            }
            _status.value = when (val result = repository.traktStatus()) {
                is ApiResult.Success -> UiState.Content(result.value)
                is ApiResult.Failure -> UiState.Error(result)
            }
            followIfRunning()
        }
    }

    private var following: Job? = null

    /**
     * Starts following a sync the server says is running, unless already
     * following one: back on the screen mid-sync, the spinner must still end.
     */
    private fun followIfRunning() {
        val sync = _status.value.contentOrNull()?.watchlistSync ?: return
        if (!sync.running || following?.isActive == true) return
        following = viewModelScope.launch { followWatchlistSync() }
    }

    fun connect() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            when (val result = repository.authorizeTrakt()) {
                is ApiResult.Success ->
                    // Whatever the server sent, the app only ever sends the
                    // user to Trakt: a sign-in page anywhere else is not one
                    // to trust.
                    if (isTraktAuthorizeUrl(result.value.authorizeUrl)) {
                        _authorizeUrl.value = result.value.authorizeUrl
                    } else {
                        _error.value = R.string.trakt_unavailable
                    }
                // A 409 here is the honest case: this server has no Trakt
                // application, and no amount of retrying changes that.
                is ApiResult.Failure -> _error.value =
                    R.string.trakt_unavailable
            }
            _busy.value = false
        }
    }

    private fun complete(callback: TraktCallback) {
        loading?.cancel()
        loading = viewModelScope.launch {
            _busy.value = true
            when (val result = repository.completeTrakt(callback.code, callback.state)) {
                is ApiResult.Success -> {
                    _status.value = UiState.Content(result.value)
                    // A new connection reads the history now rather than at
                    // the next scheduled run (#254): somebody connecting during
                    // setup is about to be asked about titles, and should not
                    // be asked about ones they already logged on Trakt.
                    if (result.value.account?.lastSyncAt == null) {
                        _busy.value = false
                        syncNow()
                        return@launch
                    }
                }
                is ApiResult.Failure -> {
                    _error.value = R.string.trakt_finish_failed
                    _status.value = when (val status = repository.traktStatus()) {
                        is ApiResult.Success -> UiState.Content(status.value)
                        is ApiResult.Failure -> UiState.Error(status)
                    }
                }
            }
            _busy.value = false
        }
    }

    /** Called once the browser has been opened, so it is not opened twice. */
    fun authorizeUrlOpened() {
        _authorizeUrl.value = null
    }

    fun syncNow() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            val before = _status.value.contentOrNull()?.account?.lastSyncAt
            when (val result = repository.syncTrakt()) {
                is ApiResult.Success -> {
                    // A sync already going (the switch's first one, say) is
                    // followed instead of reporting counts it has not made.
                    if (result.value.running != true) {
                        _lastSync.value = result.value
                        profileEvents.watchesChanged()
                    }
                    load()
                    // A queued run already over by now (a quick one) has
                    // nothing following it, so let the library reload here.
                    loading?.join()
                    if (result.value.running == true && following?.isActive != true) {
                        profileEvents.watchesChanged()
                    }
                }
                is ApiResult.Failure -> {
                    // No answer in time is not a failed sync: the first one
                    // can take longer than a request waits (#439). While the
                    // server says it is at it, that is followed.
                    val status = if (result is ApiResult.Failure.Offline) repository.traktStatus() else null
                    if (status is ApiResult.Success) {
                        _status.value = UiState.Content(status.value)
                        followIfRunning()
                    }
                    val account = (status as? ApiResult.Success)?.value?.account
                    when {
                        status is ApiResult.Success && following?.isActive == true -> Unit
                        // Or over by the time it was asked.
                        status is ApiResult.Success && account?.lastSyncAt != before -> profileEvents.watchesChanged()
                        else -> _error.value = R.string.trakt_sync_failed
                    }
                }
            }
            _busy.value = false
        }
    }

    /** The position just chosen, shown until the server answers (#305). */
    private val _watchlistSyncPending = MutableStateFlow<Boolean?>(null)
    val watchlistSyncPending: StateFlow<Boolean?> = _watchlistSyncPending.asStateFlow()

    /**
     * Turns two-way Watchlist sync on or off (#305). Turning it on starts the
     * first sync on the server in the background; this follows it until it
     * has run, then lets the library reload.
     */
    fun setWatchlistSync(enabled: Boolean) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            _watchlistSyncPending.value = enabled
            val result = repository.setTraktWatchlistSync(enabled)
            _watchlistSyncPending.value = null
            _busy.value = false
            when (result) {
                is ApiResult.Success -> {
                    _status.value = UiState.Content(result.value)
                    if (enabled) followIfRunning()
                }
                is ApiResult.Failure -> {
                    // The server may have changed it anyway (a timeout after
                    // the fact), so show what it holds now rather than guess.
                    _error.value = R.string.trakt_watchlist_sync_failed
                    load()
                }
            }
        }
    }

    /**
     * Looks every two seconds (every fifteen after five minutes, for a long
     * first sync) until the server says no sync is running, then lets the
     * library reload. Any Trakt sync counts, with the switch on or off: Sync
     * now waits for it. A failed look is skipped: the screen already says
     * what it knows. Ends with the screen, since it runs in [viewModelScope].
     */
    private suspend fun followWatchlistSync() {
        var looks = 0
        while (_status.value.contentOrNull()?.watchlistSync?.running == true) {
            looks += 1
            delay(if (looks <= 150) 2_000 else 15_000)
            val result = repository.traktStatus()
            if (result is ApiResult.Success) _status.value = UiState.Content(result.value)
        }
        profileEvents.watchesChanged()
    }

    fun disconnect() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            when (repository.disconnectTrakt()) {
                is ApiResult.Success -> {
                    _lastSync.value = null
                    load()
                }
                is ApiResult.Failure -> _error.value = R.string.trakt_action_failed
            }
            _busy.value = false
        }
    }

    fun dismissError() {
        _error.value = null
    }
}

/** Only an https page on trakt.tv is somewhere to send the user to approve. */
internal fun isTraktAuthorizeUrl(url: String): Boolean {
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host = uri.host?.lowercase() ?: return false
    return host == "trakt.tv" || host.endsWith(".trakt.tv")
}

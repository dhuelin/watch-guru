package dev.huelin.watchguru.ui.plex

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.PlexAccountStatusResponse
import dev.huelin.watchguru.api.models.SyncResultResponse
import dev.huelin.watchguru.api.models.SyncRunResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.ui.components.UiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Signing in with Plex, so the server's watch history syncs without Plex Pass.
 *
 * Plex's sign-in is a PIN the user approves on plex.tv in the browser. Nothing
 * comes back through the browser, so when the screen resumes with a sign-in
 * pending, [load] asks the server whether it was approved -- a few times,
 * because the approval can land a moment after the user is back.
 */
@HiltViewModel
class PlexAccountViewModel @Inject constructor(
    private val repository: WatchGuruRepository,
    private val saved: SavedStateHandle,
    private val profileEvents: ProfileEvents,
) : ViewModel() {

    private val _status = MutableStateFlow<UiState<PlexAccountStatusResponse>>(UiState.Loading)
    val status: StateFlow<UiState<PlexAccountStatusResponse>> = _status.asStateFlow()

    /** Where to send the user to sign in; consumed by the screen once opened. */
    private val _authorizeUrl = MutableStateFlow<String?>(null)
    val authorizeUrl: StateFlow<String?> = _authorizeUrl.asStateFlow()

    private val _lastSync = MutableStateFlow<SyncResultResponse?>(null)
    val lastSync: StateFlow<SyncResultResponse?> = _lastSync.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** A string resource to show once, or null. */
    private val _error = MutableStateFlow<Int?>(null)
    val error: StateFlow<Int?> = _error.asStateFlow()

    private var loading: Job? = null
    private var finishing: Job? = null

    /** Whether the pending sign-in has had its full round of checks already. */
    private var checkedPending = false

    /**
     * The sign-in the user left to approve, kept until it succeeds or Plex's
     * PIN would have expired. Kept in saved state, because the browser is
     * exactly where Android is likely to reclaim this process -- and coming
     * back before approving, then approving, must still work.
     */
    private var pending: Pending?
        get() {
            val state = saved.get<String>(KEY_STATE) ?: return null
            val pinId = saved.get<Long>(KEY_PIN) ?: return null
            val code = saved.get<String>(KEY_CODE) ?: return null
            val started = saved.get<Long>(KEY_STARTED) ?: return null
            if (System.currentTimeMillis() - started > PIN_LIFETIME_MILLIS) {
                pending = null
                return null
            }
            return Pending(state, pinId, code)
        }
        set(value) {
            saved[KEY_STATE] = value?.state
            saved[KEY_PIN] = value?.pinId
            saved[KEY_CODE] = value?.code
            saved[KEY_STARTED] = value?.let { System.currentTimeMillis() }
        }

    private data class Pending(val state: String, val pinId: Long, val code: String)

    init {
        // Whatever loaded the status (following the run, coming back to the
        // screen, a sync now), a run that was running and is not any more is
        // a finished sync: Up Next and the library reload on it.
        viewModelScope.launch {
            var runningId: Long? = null
            var watchlistRunning = false
            _status.collect { state ->
                val status = (state as? UiState.Content)?.value ?: return@collect
                val now = status.syncInProgress()?.id
                val nowWatchlist = status.watchlistSync.running
                if ((runningId != null && now != runningId) || (watchlistRunning && !nowWatchlist)) {
                    profileEvents.watchesChanged()
                }
                runningId = now
                watchlistRunning = nowWatchlist
            }
        }
        load()
    }

    fun load() {
        pending?.let {
            finish(it)
            return
        }
        loading?.cancel()
        loading = viewModelScope.launch { refresh() }
    }

    private suspend fun refresh() {
        _status.value = when (val current = _status.value) {
            is UiState.Content -> UiState.Refreshing(current.value)
            else -> UiState.Loading
        }
        _status.value = when (val result = repository.plexAccountStatus()) {
            is ApiResult.Success -> UiState.Content(result.value)
            is ApiResult.Failure -> UiState.Error(result)
        }
        followRunningSync()
    }

    private var following: Job? = null

    /**
     * While a sync is running, asks how far it has got every couple of
     * seconds, so the progress bar moves. Stops once the run has ended, when
     * the screen is no longer seen ([stopFollowing]), or after a few failed
     * asks in a row, so an offline phone does not keep trying.
     */
    private fun followRunningSync() {
        if (following?.isActive == true) return
        if ((_status.value as? UiState.Content)?.value?.isSyncing() != true) return
        following = viewModelScope.launch {
            var failures = 0
            while (failures < MAX_PROGRESS_FAILURES) {
                delay(PROGRESS_MILLIS * (failures + 1))
                when (val result = repository.plexAccountStatus()) {
                    is ApiResult.Success -> {
                        failures = 0
                        _status.value = UiState.Content(result.value)
                        if (!result.value.isSyncing()) break
                    }
                    is ApiResult.Failure -> failures++
                }
            }
        }
    }

    /** Called when the screen is no longer seen. */
    fun stopFollowing() {
        following?.cancel()
    }

    fun signIn() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            when (val result = repository.authorizePlexAccount()) {
                is ApiResult.Success ->
                    // Whatever the server sent, the app only ever sends the
                    // user to Plex: a sign-in page anywhere else is not one to
                    // trust.
                    if (isPlexSignInUrl(result.value.authorizeUrl)) {
                        pending = Pending(result.value.state, result.value.pinId, result.value.code)
                        checkedPending = false
                        _authorizeUrl.value = result.value.authorizeUrl
                    } else {
                        _error.value = R.string.plex_unavailable
                    }
                is ApiResult.Failure -> _error.value = R.string.plex_unavailable
            }
            _busy.value = false
        }
    }

    /** Called once the browser has been opened, so it is not opened twice. */
    fun authorizeUrlOpened() {
        _authorizeUrl.value = null
    }

    private fun finish(authorization: Pending) {
        // A second resume while one check is running must not restart it:
        // the restarted call could arrive after the first had finished.
        if (finishing?.isActive == true) return
        loading?.cancel()
        finishing = viewModelScope.launch {
            _busy.value = true
            try {
                // The first check after the browser waits a while for the
                // approval to land; later returns to the screen ask once, so a
                // sign-in left unapproved does not keep the screen busy.
                val attempts = if (checkedPending) 1 else ATTEMPTS
                checkedPending = true
                repeat(attempts) { attempt ->
                    if (attempt > 0) delay(RETRY_MILLIS)
                    when (val result = repository.completePlexAccount(
                        authorization.state, authorization.pinId, authorization.code,
                    )) {
                        is ApiResult.Success -> if (result.value.connected) {
                            pending = null
                            _status.value = UiState.Content(result.value)
                            // The first sync starts with the sign-in.
                            followRunningSync()
                            return@launch
                        }
                        is ApiResult.Failure -> {
                            pending = null
                            _error.value = R.string.plex_finish_failed
                            refresh()
                            return@launch
                        }
                    }
                }
                // Not approved yet. Coming back without signing in is an
                // answer, not a fault, so nothing is shown -- and the sign-in
                // stays pending, so approving it later and returning still
                // finishes it.
                refresh()
            } finally {
                _busy.value = false
            }
        }
    }

    /**
     * @param full read the whole history again rather than what is new. Only
     *   adds what is missing; nothing watched is unmarked (#187).
     */
    fun syncNow(full: Boolean = false) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            val answer = if (full) repository.fullSyncPlexAccount() else repository.syncPlexAccount()
            when (val result = answer) {
                is ApiResult.Success -> {
                    // A sync carrying on in the background has nothing to
                    // report yet; its progress shows on the running run.
                    _lastSync.value = result.value.takeUnless { it.running == true }
                    // An older server syncs before answering: it is done.
                    if (result.value.running != true) profileEvents.watchesChanged()
                    refresh()
                }
                is ApiResult.Failure -> _error.value = R.string.plex_sync_failed
            }
            _busy.value = false
        }
    }

    private val _watchlistSyncPending = MutableStateFlow<Boolean?>(null)
    /** The Watchlist switch position just chosen, shown until the server answers. */
    val watchlistSyncPending: StateFlow<Boolean?> = _watchlistSyncPending.asStateFlow()

    /**
     * Turns two-way Watchlist sync on or off (#307). Turning it on starts the
     * first sync on the server, which the screen then follows.
     */
    fun setWatchlistSync(enabled: Boolean) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            _watchlistSyncPending.value = enabled
            val result = repository.setPlexWatchlistSync(enabled)
            _watchlistSyncPending.value = null
            _busy.value = false
            when (result) {
                is ApiResult.Success -> {
                    _status.value = UiState.Content(result.value)
                    followRunningSync()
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

    fun disconnect() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            when (repository.disconnectPlexAccount()) {
                is ApiResult.Success -> {
                    _lastSync.value = null
                    refresh()
                }
                is ApiResult.Failure -> _error.value = R.string.plex_action_failed
            }
            _busy.value = false
        }
    }

    fun dismissError() {
        _error.value = null
    }

    private companion object {
        const val ATTEMPTS = 6
        const val RETRY_MILLIS = 2_000L
        const val PROGRESS_MILLIS = 2_000L
        const val MAX_PROGRESS_FAILURES = 5
        /** Plex's PIN lives as long as the server's pin-ttl, 15 minutes. */
        const val PIN_LIFETIME_MILLIS = 15 * 60 * 1000L
        const val KEY_STATE = "plex.pending.state"
        const val KEY_PIN = "plex.pending.pin"
        const val KEY_CODE = "plex.pending.code"
        const val KEY_STARTED = "plex.pending.started"
    }
}

/** The sync under way, if the newest run is still running. */
internal fun PlexAccountStatusResponse.syncInProgress(): SyncRunResponse? =
    recentRuns.firstOrNull()?.takeIf { it.status == SyncRunResponse.Status.RUNNING }

/**
 * Whether anything is syncing: the history run, or the Watchlist sync that
 * follows it (#307), which the recent runs do not show.
 */
internal fun PlexAccountStatusResponse.isSyncing(): Boolean =
    syncInProgress() != null || watchlistSync.running

/** How far a running sync has got, 0 to 1, or null while it cannot say. */
internal fun SyncRunResponse.progressFraction(): Float? {
    val total = itemsTotal ?: return null
    if (total <= 0) return null
    return ((itemsProcessed ?: 0).toFloat() / total).coerceIn(0f, 1f)
}

/** Only an https page on plex.tv is somewhere to sign in to Plex. */
internal fun isPlexSignInUrl(url: String): Boolean {
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host = uri.host?.lowercase() ?: return false
    return host == "plex.tv" || host.endsWith(".plex.tv")
}

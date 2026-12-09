package dev.huelin.watchguru.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.apis.WatchHistoryControllerApi
import dev.huelin.watchguru.api.models.UpdateProfile
import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.api.models.WatchStats
import dev.huelin.watchguru.api.models.UserResponse
import dev.huelin.watchguru.data.AccountIdentity
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.Appearance
import dev.huelin.watchguru.data.AppearanceStore
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.data.valueOrNull
import dev.huelin.watchguru.ui.components.UiState
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val repository: WatchGuruRepository,
    private val profileEvents: ProfileEvents,
    private val appearanceStore: AppearanceStore,
) : ViewModel() {

    val appearance: StateFlow<Appearance> = appearanceStore.appearance

    fun setAppearance(appearance: Appearance) = appearanceStore.set(appearance)

    val wallpaperColours: StateFlow<Boolean> = appearanceStore.wallpaperColours

    fun setWallpaperColours(on: Boolean) = appearanceStore.setWallpaperColours(on)

    private val _profile = MutableStateFlow<UiState<UserResponse>>(UiState.Loading)
    val profile: StateFlow<UiState<UserResponse>> = _profile.asStateFlow()

    private val _savingRegion = MutableStateFlow(false)
    val savingRegion: StateFlow<Boolean> = _savingRegion.asStateFlow()

    /**
     * A failure that must leave the profile on screen.
     *
     * It travels as a flag rather than as [UiState.Error]: the profile loaded
     * fine and is still valid, so replacing the whole screen with an error --
     * including the sign-out button -- would be a heavy answer to a rejected
     * PATCH. The screen turns it into a snackbar.
     */
    private val _regionError = MutableStateFlow(false)
    val regionError: StateFlow<Boolean> = _regionError.asStateFlow()

    /**
     * Whether each connection is live, by slug ("plex", "jellyfin", "emby",
     * "trakt"). A slug is missing while its status loads or when it could not
     * be read; the row then says nothing rather than guess.
     */
    private val _connections = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val connections: StateFlow<Map<String, Boolean>> = _connections.asStateFlow()

    /** The figures under the header; null until read, or when they could not be. */
    private val _stats = MutableStateFlow<WatchStats?>(null)
    val stats: StateFlow<WatchStats?> = _stats.asStateFlow()

    /** The last few viewings, newest first; null until read. */
    private val _diary = MutableStateFlow<List<WatchEventResponse>?>(null)
    val diary: StateFlow<List<WatchEventResponse>?> = _diary.asStateFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _profile.value = when (val result = repository.profile()) {
                is ApiResult.Success -> UiState.Content(result.value)
                is ApiResult.Failure -> UiState.Error(result)
            }
        }
        loadConnections()
        loadSummary()
    }

    /**
     * The stats strip and the diary, each allowed to fail on its own: the
     * settings below them matter more than the figures, and must not wait or
     * vanish because of them. A failed refresh keeps what is shown.
     *
     * Also called when the screen comes back, since a viewing logged
     * elsewhere belongs at the top of the diary.
     */
    fun loadSummary() {
        viewModelScope.launch {
            coroutineScope {
                val stats = async { repository.stats(1, WatchHistoryControllerApi.PeriodGetStats.ALL_TIME).valueOrNull() }
                val diary = async { repository.history(page = 0, size = 5).valueOrNull() }
                stats.await()?.let { _stats.value = it }
                diary.await()?.let { _diary.value = it }
            }
        }
    }

    /**
     * Reads every connection's state, all at once.
     *
     * Also called when the screen comes back, because the place a connection
     * changes is the screen this one opens. In parallel: four sequential
     * round trips would make the last row's state arrive noticeably late.
     */
    fun loadConnections() {
        viewModelScope.launch {
            _connections.value = coroutineScope {
                val servers = MEDIA_SERVERS.map { slug ->
                    async { slug to repository.mediaServerStatus(slug).valueOrNull()?.connected }
                }
                val trakt = async { TRAKT to repository.traktStatus().valueOrNull()?.connected }
                val plexAccount = async { repository.plexAccountStatus().valueOrNull()?.connected }
                val known = (servers.map { it.await() } + trakt.await())
                    .mapNotNull { (slug, connected) -> connected?.let { slug to it } }
                    .toMap()
                // The Plex row stands for both ways of connecting Plex: signed
                // in, or a webhook.
                if (plexAccount.await() == true) known + ("plex" to true) else known
            }
        }
    }

    /**
     * Changes which country's streaming offers the user is shown.
     *
     * Deliberately not optimistic. The screen is the only place the region is
     * visible, so showing the new one before the server has taken it would
     * leave someone believing they had changed it when they had not -- and the
     * symptom, offers for the wrong country, is exactly what they were trying
     * to fix. The server's own response is what lands in the state.
     */
    fun setRegion(code: String) {
        val current = (_profile.value as? UiState.Content)?.value ?: return
        if (code.equals(current.region, ignoreCase = true)) return

        viewModelScope.launch {
            _savingRegion.value = true
            when (val result = repository.updateProfile(UpdateProfile(region = code))) {
                is ApiResult.Success -> {
                    _profile.value = UiState.Content(result.value)
                    // Any title screen still on the back stack is now showing
                    // offers for the country the user just left.
                    profileEvents.profileChanged()
                }
                is ApiResult.Failure -> _regionError.value = true
            }
            _savingRegion.value = false
        }
    }

    private val _nameError = MutableStateFlow(false)
    val nameError: StateFlow<Boolean> = _nameError.asStateFlow()

    /**
     * Renames the account. Like the region, not optimistic: the header shows
     * the server's answer, and a rejected PATCH keeps the old name and says so.
     */
    fun setDisplayName(name: String) {
        val current = (_profile.value as? UiState.Content)?.value ?: return
        val clean = AccountIdentity.cleanName(name) ?: return
        if (clean == current.displayName) return

        viewModelScope.launch {
            when (val result = repository.updateProfile(UpdateProfile(displayName = clean))) {
                is ApiResult.Success -> _profile.value = UiState.Content(result.value)
                is ApiResult.Failure -> _nameError.value = true
            }
        }
    }

    /** Acknowledges the snackbar shown after a failed rename. */
    fun dismissNameError() {
        _nameError.value = false
    }

    /** Acknowledges the snackbar shown after a failed region change. */
    fun dismissRegionError() {
        _regionError.value = false
    }
}

/** The media servers Profile offers, in the order it lists them. */
internal val MEDIA_SERVERS = listOf("plex", "jellyfin", "emby")

internal const val TRAKT = "trakt"

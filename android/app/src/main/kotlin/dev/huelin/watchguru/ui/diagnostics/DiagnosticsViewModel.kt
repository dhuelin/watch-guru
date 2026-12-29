package dev.huelin.watchguru.ui.diagnostics

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.huelin.watchguru.BuildConfig
import dev.huelin.watchguru.R
import dev.huelin.watchguru.ads.AdsConsent
import dev.huelin.watchguru.ads.AdsSwitch
import dev.huelin.watchguru.analytics.Analytics
import dev.huelin.watchguru.analytics.CrashReporting
import dev.huelin.watchguru.api.models.MediaServerStatusResponse
import dev.huelin.watchguru.api.models.PlexAccountStatusResponse
import dev.huelin.watchguru.api.models.SyncRunResponse
import dev.huelin.watchguru.api.models.TraktStatusResponse
import dev.huelin.watchguru.data.ApiLog
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.CoilDataCleaner
import dev.huelin.watchguru.data.PushTokens
import dev.huelin.watchguru.data.TokenStore
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.di.AuthStack
import dev.huelin.watchguru.ui.diagnostics.Diagnostics.Row
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject

/**
 * Settings → Diagnostics (#323): why something does not work on this
 * device, without a debugger. Read-only apart from its few actions; it shows
 * the user's own account number and nothing else about them, never a token.
 */
@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: WatchGuruRepository,
    private val tokens: TokenStore,
    private val pushTokens: PushTokens,
    private val analytics: Analytics,
    private val crashReporting: CrashReporting,
    private val ads: AdsConsent,
    private val adsSwitch: AdsSwitch,
    private val log: ApiLog,
    @AuthStack private val http: OkHttpClient,
) : ViewModel() {

    data class State(
        val groups: List<Diagnostics.Group> = emptyList(),
        val requests: List<ApiLog.Entry> = emptyList(),
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        load()
    }

    fun load() {
        // The log is local: shown at once, while the server is asked.
        _state.value = _state.value.copy(requests = log.recent())
        viewModelScope.launch {
            _state.value = State(groups = collect(), requests = log.recent())
        }
    }

    /** The report in English, whatever the app's language. */
    fun report(): String {
        val english = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) },
        )
        val current = state.value
        return Diagnostics.report(current.groups, current.requests, english::getString)
    }

    fun clearImages() {
        viewModelScope.launch { CoilDataCleaner(context).clear() }
    }

    /**
     * Tips, the rating prompt and dismissed notices start over, as on a new
     * install. The same keys GestureTipStore, ReviewPrompt, AppUpdate and
     * WrapStore keep.
     */
    fun resetTipsAndPrompts() {
        val settings = context.getSharedPreferences("watch_guru_settings", Context.MODE_PRIVATE)
        settings.edit().apply {
            settings.all.keys.filter { it.startsWith("tip_") || it == "wrap_dismissed" }.forEach(::remove)
        }.apply()
        context.getSharedPreferences("review_prompt", Context.MODE_PRIVATE).edit().clear().apply()
        context.getSharedPreferences("app_update", Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun crash(): Nothing = throw IllegalStateException("Diagnostics test crash")

    private suspend fun collect(): List<Diagnostics.Group> = coroutineScope {
        val server = async { serverGroup() }
        val account = async { accountGroup() }
        val connections = async { connectionsGroup() }
        listOf(appGroup(), server.await(), account.await(), privacyGroup(), connections.await())
    }

    private fun appGroup() = Diagnostics.Group(
        R.string.diagnostics_group_app,
        listOf(
            Row(R.string.diagnostics_version, Diagnostics.versionAndBuild),
            Row(R.string.diagnostics_build_type, BuildConfig.BUILD_TYPE),
            Row(R.string.diagnostics_system, "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"),
            Row(R.string.diagnostics_device, "${Build.MANUFACTURER} ${Build.MODEL}"),
            Row(R.string.diagnostics_language, Locale.getDefault().toLanguageTag()),
            Row(R.string.diagnostics_phone_region, Locale.getDefault().country.ifEmpty { "?" }),
            Row(R.string.diagnostics_time_zone, ZoneId.systemDefault().id),
        ),
    )

    private suspend fun serverGroup(): Diagnostics.Group {
        val base = BuildConfig.API_BASE_URL.trimEnd('/')
        val start = System.nanoTime()
        val reachable = withContext(Dispatchers.IO) {
            runCatching {
                http.newCall(Request.Builder().url("$base/actuator/health").build()).execute().use { it.isSuccessful }
            }.getOrDefault(false)
        }
        val milliseconds = (System.nanoTime() - start) / 1_000_000
        return Diagnostics.Group(
            R.string.diagnostics_group_server,
            listOf(
                Row(R.string.diagnostics_address, base.substringAfter("://")),
                yesNo(R.string.diagnostics_reachable, reachable),
                Row(R.string.diagnostics_response_time, Diagnostics.duration(milliseconds)),
            ),
        )
    }

    private suspend fun accountGroup(): Diagnostics.Group {
        val rows = mutableListOf<Row>()
        val user = (repository.profile() as? ApiResult.Success)?.value
        if (user != null) {
            rows += Row(R.string.diagnostics_account_number, user.id.toString())
            rows += Row(R.string.diagnostics_account_region, user.region)
            rows += Row(R.string.diagnostics_account_time_zone, user.timeZone)
        }
        tokens.tokens()?.let {
            rows += Row(R.string.diagnostics_session_renews, Diagnostics.timestamp(it.accessTokenExpiresAt))
        }
        return Diagnostics.Group(R.string.diagnostics_group_account, rows)
    }

    private suspend fun privacyGroup(): Diagnostics.Group {
        val notifications = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val adsState = ads.state.value
        return Diagnostics.Group(
            R.string.diagnostics_group_privacy,
            listOf(
                Row(
                    R.string.diagnostics_notifications,
                    Row.Value.Word(if (notifications) R.string.diagnostics_allowed else R.string.diagnostics_not_allowed),
                ),
                yesNo(R.string.diagnostics_push_token, pushTokens.registered() != null),
                // The backend's switch (#214), as last read: off explains "no
                // banner" before consent or fill do.
                yesNo(R.string.diagnostics_ads_switch, adsSwitch.enabled.value),
                yesNo(R.string.diagnostics_ads_allowed, adsState.canShowAds),
                yesNo(R.string.action_ad_privacy, adsState.privacyOptionsRequired),
                yesNo(R.string.diagnostics_usage_statistics, analytics.isCollecting),
                yesNo(R.string.diagnostics_crash_reports, crashReporting.enabled.value),
            ),
        )
    }

    /** Every connection and its last sync, fetched side by side. */
    private suspend fun connectionsGroup(): Diagnostics.Group = coroutineScope {
        val plexAccount = async { repository.plexAccountStatus() }
        val plex = async { repository.mediaServerStatus("plex") }
        val jellyfin = async { repository.mediaServerStatus("jellyfin") }
        val emby = async { repository.mediaServerStatus("emby") }
        val trakt = async { repository.traktStatus() }

        val rows = mutableListOf<Row>()
        fun <T : Any> add(name: String, result: ApiResult<T>, connected: (T) -> Boolean, runs: (T) -> List<SyncRunResponse>) {
            val value = (result as? ApiResult.Success<T>)?.value
            when {
                value == null -> rows += Row(0, Row.Value.Word(R.string.diagnostics_unknown), name)
                connected(value) -> rows += Row(0, Row.Value.Text(Diagnostics.lastRun(runs(value))), name)
            }
        }
        add("Plex account", plexAccount.await(), PlexAccountStatusResponse::connected, PlexAccountStatusResponse::recentRuns)
        add("Plex webhook", plex.await(), MediaServerStatusResponse::connected, MediaServerStatusResponse::recentRuns)
        add("Jellyfin", jellyfin.await(), MediaServerStatusResponse::connected, MediaServerStatusResponse::recentRuns)
        add("Emby", emby.await(), MediaServerStatusResponse::connected, MediaServerStatusResponse::recentRuns)
        add("Trakt", trakt.await(), TraktStatusResponse::connected, TraktStatusResponse::recentRuns)
        if (rows.isEmpty()) rows += Row(R.string.diagnostics_connected, Row.Value.Word(R.string.diagnostics_none))
        Diagnostics.Group(R.string.diagnostics_group_connections, rows)
    }

    private fun yesNo(title: Int, flag: Boolean) =
        Row(title, Row.Value.Word(if (flag) R.string.diagnostics_yes else R.string.diagnostics_no))
}

package dev.huelin.watchguru

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import dev.huelin.watchguru.analytics.Analytics
import dev.huelin.watchguru.data.Appearance
import dev.huelin.watchguru.data.AppearanceStore
import dev.huelin.watchguru.data.HomePrefs
import dev.huelin.watchguru.data.HomeSection
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.push.EpisodeNotifications
import dev.huelin.watchguru.ui.WatchGuruApp
import dev.huelin.watchguru.ui.signin.AuthState
import dev.huelin.watchguru.ui.signin.SignInViewModel
import dev.huelin.watchguru.ui.theme.WatchGuruTheme
import dev.huelin.watchguru.ui.update.UpdateGate
import dev.huelin.watchguru.ui.update.UpdateViewModel
import dev.huelin.watchguru.widget.HomeScreenWidgets
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var appearanceStore: AppearanceStore
    @Inject lateinit var analytics: Analytics
    @Inject lateinit var homePrefs: HomePrefs
    @Inject lateinit var widgets: HomeScreenWidgets

    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge to edge before setContent, so the first frame already accounts
        // for the system bars rather than shifting once insets arrive.
        // A watchguru:// link (a widget's, #281) carries NEW_TASK. With
        // CLEAR_TASK as well, Navigation builds Home and then the link's
        // screen in place, so Back returns to Home; with NEW_TASK alone it
        // would restart the activity first. A shared list's web address (an
        // App Link, #256) arrives from the browser the same way.
        if (isAppLink(intent?.data)) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // The Coming up widget's header (#281): Home opens on Coming up. Set
        // before the first frame, so Home never shows Up Next first; the link
        // itself takes the app to Home (WatchGuruNavHost).
        if (savedInstanceState == null) arrivedWith(intent)
        addOnNewIntentListener { arrivedWith(it) }
        setContent {
            val appearance by appearanceStore.appearance.collectAsStateWithLifecycle()
            val wallpaperColours by appearanceStore.wallpaperColours.collectAsStateWithLifecycle()
            val darkTheme = when (appearance) {
                Appearance.SYSTEM -> isSystemInDarkTheme()
                Appearance.LIGHT -> false
                Appearance.DARK -> true
            }

            // The same instance WatchGuruApp uses: both are scoped to this
            // Activity. Read here because the welcome is always dark (see
            // SignInScreen), so the system bars must be dark-styled while it
            // shows, whatever the theme.
            val signIn: SignInViewModel = hiltViewModel()
            val authState by signIn.state.collectAsStateWithLifecycle()
            val welcomeShowing = authState != AuthState.SignedIn && authState != AuthState.Checking
            val barsDark = darkTheme || welcomeShowing

            // The home screen follows the session at once (#417): what a
            // widget shows of one person must not outlast their sign-out.
            LaunchedEffect(authState) {
                when (authState) {
                    AuthState.SignedIn -> widgets.signedIn()
                    AuthState.SignedOut, is AuthState.Failed -> widgets.signedOut()
                    else -> Unit
                }
            }

            // Again whenever that changes: by default the bar icons follow the
            // system, which leaves dark icons on a dark app when the phone is
            // light and the app was set to dark.
            DisposableEffect(barsDark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(
                        Color.TRANSPARENT,
                        Color.TRANSPARENT,
                    ) { barsDark },
                    navigationBarStyle = SystemBarStyle.auto(
                        LIGHT_SCRIM,
                        DARK_SCRIM,
                    ) { barsDark },
                )
                onDispose {}
            }

            WatchGuruTheme(darkTheme = darkTheme, dynamicColor = wallpaperColours) {
                // A version the backend no longer serves shows only the update
                // screen (#327).
                UpdateGate(viewModel = hiltViewModel<UpdateViewModel>()) {
                    WatchGuruApp()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        widgets.appOpened()
    }

    private fun arrivedWith(intent: Intent?) {
        showComingUpIfAsked(intent)
        if (EpisodeNotifications.opened(intent)) {
            analytics.logOnceConsented(UsageEvent.notificationOpened(UsageEvent.NotificationKind.NEW_EPISODE))
        }
    }

    private fun showComingUpIfAsked(intent: Intent?) {
        val link = intent?.data ?: return
        if (link.scheme == "watchguru" && link.host == "coming-up") homePrefs.setSection(HomeSection.COMING_UP)
    }

    private companion object {
        // The scrims enableEdgeToEdge uses by default for three-button
        // navigation, which it does not expose.
        val LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        val DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    }
}

/** A link this app opens itself: watchguru://, or the page of a shared list (#256) or title (#466). */
internal fun isAppLink(uri: android.net.Uri?): Boolean = when {
    uri == null -> false
    uri.scheme == "watchguru" -> true
    else -> uri.scheme == "https" && uri.host.equals("watchguru.moonwiselabs.com", ignoreCase = true) &&
        uri.path.orEmpty().let { it.startsWith("/l/") || it.startsWith("/t/") }
}

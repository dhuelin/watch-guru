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
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import dev.huelin.watchguru.data.Appearance
import dev.huelin.watchguru.data.AppearanceStore
import dev.huelin.watchguru.data.HomePrefs
import dev.huelin.watchguru.data.HomeSection
import dev.huelin.watchguru.ui.WatchGuruApp
import dev.huelin.watchguru.ui.signin.AuthState
import dev.huelin.watchguru.ui.signin.SignInViewModel
import dev.huelin.watchguru.ui.theme.WatchGuruTheme
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var appearanceStore: AppearanceStore
    @Inject lateinit var homePrefs: HomePrefs

    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge to edge before setContent, so the first frame already accounts
        // for the system bars rather than shifting once insets arrive.
        // A watchguru:// link opens in this task without rebuilding it:
        // Navigation restarts the task when it sees NEW_TASK, which a widget's
        // or launcher's intent always carries (#281).
        if (intent?.data?.scheme == "watchguru") intent.removeFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // The Coming up widget's header (#281): Home opens on Coming up. Set
        // before the first frame, so Home never shows Up Next first; the link
        // itself takes the app to Home (WatchGuruNavHost).
        if (savedInstanceState == null) showComingUpIfAsked(intent)
        addOnNewIntentListener { showComingUpIfAsked(it) }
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
                WatchGuruApp()
            }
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

package dev.huelin.watchguru.ads

import android.util.Log
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAd
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import dev.huelin.watchguru.BuildConfig

/**
 * One small banner, for the bottom of the signed-in app.
 *
 * The standard 320x50 size rather than an adaptive one: adaptive anchored
 * banners grow to as much as a fifth of the screen, and this is meant to be the
 * smallest thing Google sells. Takes no space at all until an ad has actually
 * arrived -- no grey placeholder, and nothing before consent has settled,
 * before the SDK has started, or when there is no fill. (A refusal in a
 * consent region still allows Google's limited, non-personalised ads.)
 *
 * A hairline above it keeps it visibly apart from the app's own content and
 * from the navigation bar below, so it never reads as part of the UI and is
 * not tapped by mistake on the way to a tab.
 *
 * @param atBottomEdge nothing is below it, so it clears the gesture area itself
 */
@Composable
fun AdBanner(canShowAds: Boolean, atBottomEdge: Boolean, modifier: Modifier = Modifier) {
    if (!canShowAds) return

    val context = LocalContext.current
    var loaded by remember { mutableStateOf(false) }
    // Per Activity: a rotation or theme switch recreates the Activity, and a
    // view cannot outlive the window it belongs to, so it reloads then.
    val adView = remember(context) { AdView(context) }

    DisposableEffect(adView) {
        val main = Handler(Looper.getMainLooper())
        adView.loadAd(
            BannerAdRequest.Builder(BuildConfig.ADMOB_BANNER_ID, AdSize.BANNER).build(),
            object : AdLoadCallback<BannerAd> {
                // To the main thread: the SDK does not promise it for these.
                // Not through adView.post, which waits for the view to be
                // attached, and it is attached all along only at zero height.
                override fun onAdLoaded(ad: BannerAd) {
                    main.post { loaded = true }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    Log.i("AdBanner", "No banner: ${adError.message}")
                    main.post { loaded = false }
                }
            },
        )
        onDispose {
            main.removeCallbacksAndMessages(null)
            adView.destroy()
        }
    }

    // Always composed, so the view is in the window from the start, and
    // collapsed to nothing until an ad has arrived.
    val below = if (atBottomEdge) {
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    } else {
        0.dp
    }
    val height by animateDpAsState(
        targetValue = if (loaded) BANNER_SLOT_HEIGHT + below else 0.dp,
        label = "banner height",
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clipToBounds(),
    ) {
        HorizontalDivider()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                // Clear space above the navigation bar as well as below the
                // divider: AdMob's commonest placement strike is an ad too
                // close to something tappable.
                .padding(top = 4.dp, bottom = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                factory = { adView },
                // Required, not preferred: the view always measures 320x50,
                // even while the slot is collapsed, so the SDK loads into a
                // real size and the clipped column only decides how much of
                // it shows.
                modifier = Modifier.requiredSize(
                    width = AdSize.BANNER_WIDTH.dp,
                    height = AdSize.BANNER_HEIGHT.dp,
                ),
            )
        }
    }
}

/** Divider, padding and the 50dp banner. */
private val BANNER_SLOT_HEIGHT = (1 + 4 + AdSize.BANNER_HEIGHT + 8).dp

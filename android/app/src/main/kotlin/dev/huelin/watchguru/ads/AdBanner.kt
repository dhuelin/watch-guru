package dev.huelin.watchguru.ads

import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
 * arrived -- no grey placeholder, and nothing if consent was refused in a
 * region that needs it, the SDK has not started, or there is no fill.
 *
 * A hairline above it keeps it visibly apart from the app's own content and
 * from the navigation bar below, so it never reads as part of the UI and is
 * not tapped by mistake on the way to a tab.
 */
@Composable
fun AdBanner(canShowAds: Boolean, modifier: Modifier = Modifier) {
    if (!canShowAds) return

    val context = LocalContext.current
    var loaded by remember { mutableStateOf(false) }
    val adView = remember(context) { AdView(context) }

    DisposableEffect(adView) {
        adView.loadAd(
            BannerAdRequest.Builder(BuildConfig.ADMOB_BANNER_ID, AdSize.BANNER).build(),
            object : AdLoadCallback<BannerAd> {
                // Posted to the view: the SDK does not promise the main thread
                // for these, and Compose state should change there.
                override fun onAdLoaded(ad: BannerAd) {
                    adView.post { loaded = true }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    Log.i("AdBanner", "No banner: ${adError.message}")
                    adView.post { loaded = false }
                }
            },
        )
        onDispose { adView.destroy() }
    }

    AnimatedVisibility(
        visible = loaded,
        enter = expandVertically(),
        exit = shrinkVertically(),
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                AndroidView(
                    factory = { adView },
                    modifier = Modifier
                        .width(AdSize.BANNER_WIDTH.dp)
                        .height(AdSize.BANNER_HEIGHT.dp),
                )
            }
        }
    }
}

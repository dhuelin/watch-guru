package dev.huelin.watchguru.ui.components

import android.content.Context
import androidx.lifecycle.Lifecycle
import com.google.android.play.core.review.ReviewManagerFactory
import dev.huelin.watchguru.BuildConfig
import dev.huelin.watchguru.data.review.ReviewPrompt
import dev.huelin.watchguru.ui.findActivity

/**
 * Asks for a rating at a moment that is happy by itself (#430), if it is time.
 *
 * Not while the app is behind another or the phone is locked: the wait before
 * such a moment runs on there, and an ask nobody saw uses up the next months'.
 */
internal fun askForRating(context: Context, lifecycle: Lifecycle) {
    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
    if (reviewPrompt(context).shouldAsk()) showRatingDialog(context)
}

/** This app's [ReviewPrompt]. */
internal fun reviewPrompt(context: Context): ReviewPrompt = ReviewPrompt.forApp(context, BuildConfig.VERSION_NAME)

/** Play's rating dialog (#255), which Play may decide not to show. Ask [ReviewPrompt.shouldAsk] first. */
internal fun showRatingDialog(context: Context) {
    val activity = context.findActivity()
    val manager = ReviewManagerFactory.create(activity)
    manager.requestReviewFlow().addOnSuccessListener { info ->
        manager.launchReviewFlow(activity, info)
    }
}

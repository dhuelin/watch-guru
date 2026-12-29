package dev.huelin.watchguru.ui.components

import android.content.Context
import com.google.android.play.core.review.ReviewManagerFactory
import dev.huelin.watchguru.BuildConfig
import dev.huelin.watchguru.data.review.ReviewPrompt
import dev.huelin.watchguru.ui.findActivity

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

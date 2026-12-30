package dev.huelin.watchguru.ui.detail

import android.content.Context
import android.content.Intent
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.ui.share.countedShareChooser

/**
 * The title's page on the web (website/, #466), by TMDB's kind and number.
 * iOS builds the same address in DeepLinks.swift.
 *
 * Null for a kind this build does not know: there is no page to name.
 */
internal fun titleUrl(type: TitleResponse.TitleType, providerId: Long): String? {
    val kind = when (type) {
        TitleResponse.TitleType.MOVIE -> "movie"
        TitleResponse.TitleType.TV_SERIES -> "tv"
        TitleResponse.TitleType.unknown_default_open_api -> return null
    }
    return "https://watchguru.moonwiselabs.com/t/$kind/$providerId"
}

/** The share sheet for a title's page. */
internal fun shareTitle(context: Context, url: String, name: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
        putExtra(Intent.EXTRA_TITLE, name)
        putExtra(Intent.EXTRA_SUBJECT, name)
    }
    context.startActivity(countedShareChooser(context, send, UsageEvent.ShareContent.TITLE))
}

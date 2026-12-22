package dev.huelin.watchguru.ui.social

import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.ui.share.countedShareChooser

/**
 * The public web page of a profile whose owner turned on "Show my profile on
 * the web" (#258), served by website/ in this repository. iOS has the same
 * base in Features/Friends/WebProfile.swift; change both with website/.
 */
internal const val WEB_PROFILE_BASE = "https://watchguru.moonwiselabs.com/u/"

internal fun webProfileUrl(handle: String): String = WEB_PROFILE_BASE + Uri.encode(handle)

/** The address as people read it, without the scheme. */
internal fun webProfileAddress(handle: String): String = webProfileUrl(handle).substringAfter("//")

/** The share sheet for the profile's public web page. */
internal fun shareWebProfile(context: Context, handle: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, webProfileUrl(handle))
        putExtra(Intent.EXTRA_TITLE, "@$handle")
    }
    context.startActivity(countedShareChooser(context, send, UsageEvent.ShareContent.PROFILE))
}

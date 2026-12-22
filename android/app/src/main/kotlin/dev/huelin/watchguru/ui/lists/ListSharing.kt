package dev.huelin.watchguru.ui.lists

import android.content.Context
import android.content.Intent
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.ui.share.countedShareChooser

/** The web address that hands a shared list over to the app (website/, #295). */
internal fun sharedListUrl(token: String): String = "https://watchguru.moonwiselabs.com/l/$token"

/** The share sheet for a list's link. */
internal fun shareListLink(context: Context, url: String, name: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
        putExtra(Intent.EXTRA_TITLE, name)
        putExtra(Intent.EXTRA_SUBJECT, name)
    }
    context.startActivity(countedShareChooser(context, send, UsageEvent.ShareContent.LIST))
}

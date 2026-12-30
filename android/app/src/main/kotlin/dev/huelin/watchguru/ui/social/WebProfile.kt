package dev.huelin.watchguru.ui.social

import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.OwnSocialProfileResponse
import dev.huelin.watchguru.api.models.Visibility
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.ui.share.APP_ADDRESS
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

/**
 * What "Invite friends" shares (#467): a sentence with one link, to the
 * inviter's page on the web if they have one, and to the app otherwise. The
 * same on iOS (Features/Friends/WebProfile.swift).
 */
internal fun shareInvite(context: Context, own: OwnSocialProfileResponse?) {
    val link = inviteLink(own)
    val handle = inviteHandle(own)
    val text = if (handle == null) {
        context.getString(R.string.social_invite_text, link)
    } else {
        context.getString(R.string.social_invite_text_profile, handle, link)
    }
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(countedShareChooser(context, send, UsageEvent.ShareContent.INVITE))
}

/**
 * The handle an invitation names. Nobody finds a profile a moderator has
 * hidden, or one that is for its owner only: that handle is not the app's to
 * hand out.
 */
internal fun inviteHandle(own: OwnSocialProfileResponse?): String? =
    own?.takeIf { !it.hidden && (it.visibility == Visibility.APPROVED || it.visibility == Visibility.EVERYONE) }?.handle

/** "invite" is one of the sources website/src/get.js counts. */
internal fun inviteLink(own: OwnSocialProfileResponse?): String {
    val handle = inviteHandle(own)
    return if (handle != null && own?.webProfile == true) webProfileUrl(handle) else "https://$APP_ADDRESS?src=invite"
}

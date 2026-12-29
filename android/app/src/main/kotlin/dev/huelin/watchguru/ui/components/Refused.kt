package dev.huelin.watchguru.ui.components

/**
 * A change the server would not take; the screen shows what it did before.
 *
 * @param episode the code of the one episode it was about, or null
 * @param title the title it was about, where the screen shows several
 * @param retry makes the same change again, if it is still to be made
 */
class Refused(val episode: String? = null, val title: String? = null, val retry: () -> Unit) {

    /**
     * This one and [earlier], if that is still being told: a second message in
     * place of the first would hide that change, and its retry with it. The
     * two have one message, about both, and one retry.
     */
    fun after(earlier: Refused?): Refused {
        if (earlier == null) return this
        val same = episode == earlier.episode && title == earlier.title
        return Refused(episode = episode.takeIf { same }, title = title.takeIf { same }) {
            earlier.retry()
            retry()
        }
    }
}

package dev.huelin.watchguru.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The one-way channel from "the user changed their region" to "every screen
 * showing regional data is now wrong".
 *
 * Streaming offers are per country, and a title screen loads them once when it
 * is created. The navigation host keeps destinations on the back stack, so
 * without this, changing region in Profile and going back to an open title
 * still shows the offers for the country the user just left -- which is
 * precisely the thing they went to Profile to fix.
 *
 * A counter rather than the region itself: what a screen needs to know is
 * "something about the profile changed, reload", and a counter cannot be
 * misread as the current value of anything.
 *
 * No Android types, so it is testable on a plain JVM.
 */
class ProfileEvents {

    private val _changes = MutableStateFlow(0)

    /** Increments whenever the profile changes in a way screens must reflect. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun profileChanged() {
        _changes.update { it + 1 }
    }

    private val _filling = MutableStateFlow(false)

    /**
     * The taste setup has closed with its last answers still on their way:
     * until they have arrived, an empty screen is not yet known to be empty.
     */
    val filling: StateFlow<Boolean> = _filling.asStateFlow()

    fun filling(on: Boolean) {
        _filling.value = on
    }

    private val _watches = MutableStateFlow(0)

    /**
     * Increments when watch history or the library changed outside the
     * screens showing it: a Plex or Trakt sync that finished, or a mark, an
     * add, a status change or a removal on a title screen. Up Next and the
     * library reload on it, so the row behind the title screen is right on
     * the way back without a pull to refresh.
     */
    val watches: StateFlow<Int> = _watches.asStateFlow()

    fun watchesChanged() {
        // From whichever thread a sync ended on, so not a read and a write.
        _watches.update { it + 1 }
    }
}

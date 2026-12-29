package dev.huelin.watchguru.ui.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.data.OfflineRepository
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Sends whatever was made offline, and says how much is still waiting.
 *
 * Driven by the app coming to the foreground and by the network coming back,
 * rather than a timer. A timer would either be too slow to feel immediate
 * when the signal returns, or fast enough to be a battery cost for something
 * that is usually a no-op.
 */
@HiltViewModel
class SyncViewModel @Inject constructor(
    private val offline: OfflineRepository,
) : ViewModel() {

    /**
     * Changes not yet accepted by the server. Zero almost always. The
     * repository's own count, so it moves when a change is queued or sent,
     * whoever did it.
     */
    val pending: StateFlow<Int> = offline.pending

    /** Changes the server would not take, until the user has been told. */
    val lost: StateFlow<Int> = offline.lost

    // Both only ever touched on the main thread, inside the launch below:
    // the network callback asks from a thread of its own.
    private var running = false
    private var askedAgain = false

    fun syncNow() {
        viewModelScope.launch {
            if (running) {
                // Not dropped: the run in hand may already have given up on a
                // connection that has just come back.
                askedAgain = true
                return@launch
            }
            running = true
            try {
                do {
                    askedAgain = false
                    offline.sync()
                } while (askedAgain)
            } finally {
                running = false
            }
        }
    }

    fun lostShown() = offline.lostShown()
}

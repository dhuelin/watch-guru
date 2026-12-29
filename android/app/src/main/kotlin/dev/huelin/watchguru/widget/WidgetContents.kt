package dev.huelin.watchguru.widget

import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What a widget has to draw, and how it came by it.
 *
 * @param artwork the decoded images that go with [state]
 * @param fresh whether the server said so, rather than the last copy kept on
 *   the phone
 * @param readAt when it was read
 */
internal data class WidgetContent<S, A>(
    val state: S,
    val artwork: A,
    val fresh: Boolean,
    val readAt: Instant,
)

/** One reading of a widget's state. */
internal data class WidgetReading<S>(val state: S, val fresh: Boolean)

/**
 * What one kind of widget shows, held once for the whole app (#417).
 *
 * Glance runs `provideGlance` once per session and then keeps the content
 * alive for some 45 seconds. An update in that time only recomposes it, so a
 * value read in `provideGlance` stays what it was: ticking a second episode
 * from the home screen left the first one's successor on show, and the
 * natural second tap was a rewatch. The content is collected from here
 * instead, and a refresh reaches a running session and a new one alike.
 *
 * No Android types, so it is tested on a plain JVM.
 *
 * @param signedOut the state shown from the moment the session ends
 * @param bare the artwork of a state that has none
 * @param kept the last state there is on the phone, or null
 * @param read asks for the state; never throws
 * @param held what of the artwork in hand goes with a new state, so that it
 *   can be shown before the missing images have arrived
 * @param fetch the artwork for a state, given what is in hand
 */
internal class WidgetContents<S : Any, A>(
    private val signedOut: S,
    private val bare: A,
    private val kept: suspend () -> S?,
    private val read: suspend () -> WidgetReading<S>,
    private val held: (S, A) -> A,
    private val fetch: suspend (S, A) -> A,
    private val clock: () -> Instant = Instant::now,
) {

    private val _shown = MutableStateFlow<WidgetContent<S, A>?>(null)

    /** Null until the first reading in this process. */
    val shown: StateFlow<WidgetContent<S, A>?> = _shown.asStateFlow()

    /** One reading at a time, in the order they were asked for. */
    private val reading = Mutex()
    private val lock = Any()

    // All under [lock]. Changes are counted when they happen, not when a
    // reading for them begins: one reading then answers all it has seen.
    private var changes = 0L
    private var answered = 0L
    private var user = 0
    private var open = true

    /** What is shown may no longer be right. [catchUp] reads again for it. */
    fun changed() {
        synchronized(lock) { changes += 1 }
    }

    /**
     * Reads again if anything has [changed] since the last reading began. Ten
     * marks in a row are not ten requests, and a mark reported by the tap and
     * by the write it made is not two.
     */
    suspend fun catchUp() {
        val mine = synchronized(lock) { changes }
        reading.withLock {
            if (synchronized(lock) { answered >= mine }) return
            readNow()
        }
    }

    /** Reads again. */
    suspend fun refresh() {
        changed()
        catchUp()
    }

    /**
     * Shows the last list kept on the phone when nothing has been read in
     * this process yet. It ends whenever Android wants the memory, which on a
     * home screen is most of the time: the widget must not wait for the
     * network to know what it is showing.
     */
    suspend fun showKept() {
        if (_shown.value != null) return
        val whose = synchronized(lock) { if (open) user else return }
        val state = kept() ?: return
        synchronized(lock) {
            if (user == whose && _shown.value == null) {
                _shown.value = WidgetContent(state, bare, fresh = false, readAt = clock())
            }
        }
    }

    /**
     * Reads unless what is shown is a server's answer younger than [age].
     * One that is on its way is waited for rather than repeated.
     */
    suspend fun refreshIfOlder(age: Duration) {
        if (isYounger(age)) return
        reading.withLock { if (!isYounger(age)) readNow() }
    }

    /** Whether what is shown is a server's answer younger than [age]. */
    fun isYounger(age: Duration): Boolean {
        val content = _shown.value ?: return false
        // A clock set back must not make an old answer young for ever.
        val since = Duration.between(content.readAt, clock())
        return content.fresh && !since.isNegative && since < age
    }

    private suspend fun readNow() {
        val (upTo, whose) = synchronized(lock) {
            if (!open) return
            changes to user
        }
        val at = clock()
        val reading = read()
        val inHand = _shown.value?.artwork ?: bare
        // The text first: the next episode is what somebody ticking on is
        // waiting for, and its picture may take seconds.
        show(whose, WidgetContent(reading.state, held(reading.state, inHand), reading.fresh, at))
        show(whose, WidgetContent(reading.state, fetch(reading.state, inHand), reading.fresh, at))
        synchronized(lock) { answered = maxOf(answered, upTo) }
    }

    /** Not for whoever comes next: a reading begun before a sign-out is dropped. */
    private fun show(whose: Int, content: WidgetContent<S, A>) = synchronized(lock) {
        if (user == whose) _shown.value = content
    }

    /**
     * The session has ended: shows so at once, and nothing else until
     * [signedIn]. The token may outlive this by a moment, and a reading made
     * with it would bring the previous person's series back.
     */
    fun signedOut() = synchronized(lock) {
        user += 1
        open = false
        _shown.value = WidgetContent(signedOut, bare, fresh = true, readAt = clock())
    }

    /** @return whether a session had ended before, so that there is something to read. */
    fun signedIn(): Boolean = synchronized(lock) {
        val closed = !open
        open = true
        // What is shown is "signed out", which is no longer an answer.
        if (closed) _shown.value = _shown.value?.copy(fresh = false)
        closed
    }
}

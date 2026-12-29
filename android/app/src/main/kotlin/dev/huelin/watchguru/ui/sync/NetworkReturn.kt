package dev.huelin.watchguru.ui.sync

import android.os.Looper
import android.os.Handler
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/**
 * Runs [onReturn] each time the phone gets a working connection back while
 * this is on screen (#412).
 *
 * Changes made in a tunnel used to wait for the next time the app came to the
 * foreground: someone who kept it open on the way out of the tunnel watched
 * "3 changes waiting to sync" stay put with full signal. The system says when
 * the connection is back, so nothing here polls.
 *
 * Only while the app is in use. What a widget queued while the app is closed
 * is sent by [dev.huelin.watchguru.widget.WidgetRefreshWorker].
 */
@Composable
fun OnNetworkReturn(onReturn: () -> Unit) {
    val context = LocalContext.current
    val current by rememberUpdatedState(onReturn)
    DisposableEffect(context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            // From what is true now, so that registering does not count as a
            // return: the system reports the current network straight away.
            private val edge = ReturnEdge(online = manager?.isValidated() == true)

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (edge.now(capabilities.isValidated())) current()
            }

            override fun onLost(network: Network) {
                edge.now(false)
            }
        }
        // The system refuses a callback to an app that holds too many; then
        // the queue goes on the next return to the foreground, as before.
        val registered = manager != null &&
            // On the main thread, where what onReturn touches belongs.
            runCatching {
                manager.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
            }.isSuccess
        onDispose {
            if (registered) runCatching { manager.unregisterNetworkCallback(callback) }
        }
    }
}

/**
 * Tells a connection that came back from one that was there all along.
 *
 * A network's capabilities change many times while it is up (signal, speed,
 * metering); only the step from "cannot reach the internet" to "can" is a
 * return.
 */
internal class ReturnEdge(private var online: Boolean) {

    /** @return true when [reachable] is the first "yes" after a "no". */
    fun now(reachable: Boolean): Boolean {
        val returned = reachable && !online
        online = reachable
        return returned
    }
}

/**
 * Connected and found to reach the internet, not merely attached: a hotel
 * network before its sign-in page is a network without being a connection.
 */
private fun NetworkCapabilities.isValidated(): Boolean =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

private fun ConnectivityManager.isValidated(): Boolean =
    getNetworkCapabilities(activeNetwork)?.isValidated() == true

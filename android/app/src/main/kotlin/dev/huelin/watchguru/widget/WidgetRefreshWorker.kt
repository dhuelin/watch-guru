package dev.huelin.watchguru.widget

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Reads the widgets' content again while the app is closed (#417).
 *
 * Episodes air, and Plex, Trakt, another phone or the iPad record them,
 * without this phone knowing. Every few hours is what a home screen needs;
 * the changes made on this phone reach the widget by themselves. It also
 * sends what was marked without a connection, which used to wait for the next
 * time the app was opened.
 *
 * Not `updatePeriodMillis`: that wakes the phone, and has no way to wait for
 * a network.
 */
class WidgetRefreshWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result {
        val dependencies = applicationContext.widgetDependencies()
        val offline = dependencies.offline()
        val signedIn = dependencies.tokens().tokens() != null
        if (signedIn && offline.pending.value > 0) offline.sync()
        // In case the word that the last widget has gone was missed.
        stopIfUnused(applicationContext)
        val reached = dependencies.widgets().refresh()
        // What was marked while this ran has asked for a run that is not
        // started beside this one.
        if (reached && (!signedIn || offline.pending.value == 0)) return Result.success()
        // A server that does not answer is asked again, further apart each
        // time, but not all night: the next round comes anyway.
        return if (runAttemptCount < ATTEMPTS) Result.retry() else Result.success()
    }

    companion object {
        private const val ROUND = "widget-refresh"
        private const val CONNECTED = "widget-refresh-connected"
        private const val HOURS = 4L
        private const val ATTEMPTS = 4

        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Every few hours from now on, unless that is so already. */
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                ROUND,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<WidgetRefreshWorker>(HOURS, TimeUnit.HOURS)
                    // Placing a widget reads for itself.
                    .setInitialDelay(HOURS, TimeUnit.HOURS)
                    .setConstraints(online)
                    .build(),
            )
        }

        /**
         * Once, as soon as there is a connection. One that waits already, or
         * is trying, is enough.
         */
        fun whenConnected(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                CONNECTED,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<WidgetRefreshWorker>()
                    .setInitialDelay(SOON_SECONDS, TimeUnit.SECONDS)
                    .setConstraints(online)
                    .build(),
            )
        }

        /** Once, for news that came while the app is closed (#422); nothing without a widget. */
        fun refreshSoon(context: Context) {
            if (context.hasWidget<UpNextWidgetReceiver>() || context.hasWidget<ComingUpWidgetReceiver>()) {
                whenConnected(context)
            }
        }

        /**
         * Ends the rounds once no widget is left on the home screen. Asked
         * when Android says so, and again at each round and when the app is
         * opened, in case that word was missed.
         */
        fun stopIfUnused(context: Context) {
            if (context.hasWidget<UpNextWidgetReceiver>() || context.hasWidget<ComingUpWidgetReceiver>()) return
            WorkManager.getInstance(context).cancelUniqueWork(ROUND)
        }

        /** Not at once: the connection that has just failed often still says it is there. */
        private const val SOON_SECONDS = 15L
    }
}

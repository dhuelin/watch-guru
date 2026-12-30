package dev.huelin.watchguru.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.huelin.watchguru.BuildConfig
import dev.huelin.watchguru.analytics.Analytics
import dev.huelin.watchguru.data.ApiFailureReporter
import dev.huelin.watchguru.data.CoilDataCleaner
import dev.huelin.watchguru.data.GoogleSignIn
import dev.huelin.watchguru.data.LocalDataCleaner
import dev.huelin.watchguru.data.MyServices
import dev.huelin.watchguru.data.RecentSearches
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.SessionEvents
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.data.offline.AndroidFileStore
import dev.huelin.watchguru.data.offline.DataOwner
import dev.huelin.watchguru.data.offline.FileStore
import dev.huelin.watchguru.data.offline.MutationQueue
import dev.huelin.watchguru.data.offline.SnapshotCache
import dev.huelin.watchguru.data.review.ReviewPrompt
import dev.huelin.watchguru.widget.widgetDependencies
import kotlinx.serialization.json.Json
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AuthModule {

    /**
     * No context here on purpose: Credential Manager needs the Activity, which
     * is supplied per call. Binding the application context would compile and
     * then fail at runtime when the sheet tries to appear.
     */
    @Provides
    @Singleton
    fun googleSignIn(): GoogleSignIn = GoogleSignIn(BuildConfig.GOOGLE_WEB_CLIENT_ID)

    @Provides
    @Singleton
    fun localDataCleaner(
        @ApplicationContext context: Context,
        offline: OfflineRepository,
        myServices: MyServices,
        recentSearches: RecentSearches,
        social: SocialRepository,
        owner: DataOwner,
    ): LocalDataCleaner = object : LocalDataCleaner {
        private val images = CoilDataCleaner(context)

        override fun forgetSession() {
            // Whether they are in Friends, which the title screen remembers.
            social.forgetStatus()
        }

        override suspend fun clear() {
            // First: it cannot fail, the others can.
            forgetSession()
            owner.forget()
            // All of them. The cached library is the previous user's watch
            // history in all but name, the queue may still hold changes that
            // would otherwise be replayed against whoever signs in next --
            // attributing one person's viewing to another's account -- and
            // which services somebody subscribes to is a fact about them, not
            // about the phone.
            offline.clearLocalData()
            myServices.clear()
            recentSearches.clear()
            images.clear()
        }
    }

    @Provides
    @Singleton
    fun sessionEvents(): SessionEvents = SessionEvents()

    @Provides
    @Singleton
    fun fileStore(@ApplicationContext context: Context): FileStore = AndroidFileStore(context)

    @Provides
    @Singleton
    fun dataOwner(files: FileStore): DataOwner = DataOwner(files)

    @Provides
    @Singleton
    fun snapshotCache(files: FileStore, json: Json): SnapshotCache = SnapshotCache(files, json)

    @Provides
    @Singleton
    fun mutationQueue(files: FileStore, json: Json): MutationQueue = MutationQueue(files, json)

    @Provides
    @Singleton
    fun offlineRepository(
        network: WatchGuruRepository,
        cache: SnapshotCache,
        queue: MutationQueue,
        @ApplicationContext context: Context,
        analytics: Analytics,
        profileEvents: ProfileEvents,
    ): OfflineRepository {
        // Fire and forget: the widgets read again on a scope of their own,
        // which outlives whichever screen made the write. The user may well be
        // leaving the app at that moment, to look at the home screen.
        // Looked up at each write rather than injected: the widgets read
        // through the repository being built here.
        val redrawWidgets = { context.widgetDependencies().widgets().refreshSoon() }
        val reviewPrompt = ReviewPrompt.forApp(context, BuildConfig.VERSION_NAME)
        return OfflineRepository(
            network, cache, queue,
            onUsage = { event ->
                analytics.log(event)
                if (event.isViewing) reviewPrompt.record()
            },
            onSynced = { outcome ->
                // What waited has reached the server, or never will: either
                // way Up Next, the Library and the widget no longer show what
                // is true (#412). A run that moved nothing changes nothing.
                if (outcome.sent > 0 || outcome.dropped > 0) {
                    profileEvents.watchesChanged()
                    redrawWidgets()
                }
                // Counted, never described: which change it was stays here.
                if (outcome.lost > 0) ApiFailureReporter.report("sync.lost", outcome.lost)
            },
            onWrite = { redrawWidgets() },
        )
    }
}

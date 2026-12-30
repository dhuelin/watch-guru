package dev.huelin.watchguru.di

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.huelin.watchguru.data.DeviceRegistrar
import dev.huelin.watchguru.data.LocalDataCleaner
import dev.huelin.watchguru.data.PushTokens
import dev.huelin.watchguru.data.SessionEnd
import dev.huelin.watchguru.data.SessionRepository
import dev.huelin.watchguru.data.SessionStart
import dev.huelin.watchguru.data.TokenStore
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.data.offline.DataOwner
import dev.huelin.watchguru.push.FirebasePushTokens
import dev.huelin.watchguru.ui.notifications.NotificationAskPreferences
import dev.huelin.watchguru.ui.notifications.NotificationAskStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

/** Where this install's push address comes from, and who tells the backend about it. */
@Module
@InstallIn(SingletonComponent::class)
abstract class NotificationModule {

    @Binds
    abstract fun pushTokens(firebase: FirebasePushTokens): PushTokens

    @Binds
    abstract fun askStore(preferences: NotificationAskPreferences): NotificationAskStore

    companion object {
        @Provides
        @Singleton
        fun deviceRegistrar(tokens: PushTokens, repository: WatchGuruRepository) =
            DeviceRegistrar(tokens, repository, CoroutineScope(SupervisorJob() + Dispatchers.Default))

        @Provides
        @Singleton
        fun sessionEnd(
            tokens: TokenStore,
            devices: DeviceRegistrar,
            sessions: SessionRepository,
            localData: LocalDataCleaner,
        ) = SessionEnd(
            tokens,
            devices,
            sessions,
            localData::clear,
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )

        @Provides
        @Singleton
        fun sessionStart(
            tokens: TokenStore,
            sessionEnd: SessionEnd,
            owner: DataOwner,
            localData: LocalDataCleaner,
        ) = SessionStart(tokens, sessionEnd, owner, localData::clear, Dispatchers.IO)
    }
}

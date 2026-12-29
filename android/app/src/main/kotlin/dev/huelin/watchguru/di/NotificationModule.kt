package dev.huelin.watchguru.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.huelin.watchguru.data.PushTokens
import dev.huelin.watchguru.push.FirebasePushTokens

/** Where this install's push address comes from; tests put their own in its place. */
@Module
@InstallIn(SingletonComponent::class)
abstract class NotificationModule {

    @Binds
    abstract fun pushTokens(firebase: FirebasePushTokens): PushTokens
}

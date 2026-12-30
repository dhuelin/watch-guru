package dev.huelin.watchguru.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.huelin.watchguru.BuildConfig
import dev.huelin.watchguru.analytics.Analytics
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.api.apis.AppConfigControllerApi
import dev.huelin.watchguru.api.apis.AuthenticationApi
import dev.huelin.watchguru.api.apis.ExportControllerApi
import dev.huelin.watchguru.api.apis.ImportControllerApi
import dev.huelin.watchguru.api.apis.MeControllerApi
import dev.huelin.watchguru.api.apis.MediaServerControllerApi
import dev.huelin.watchguru.api.apis.NotificationControllerApi
import dev.huelin.watchguru.api.apis.QuizControllerApi
import dev.huelin.watchguru.api.apis.SocialControllerApi
import dev.huelin.watchguru.api.apis.StreamingControllerApi
import dev.huelin.watchguru.api.apis.PlexAccountControllerApi
import dev.huelin.watchguru.api.apis.TraktControllerApi
import dev.huelin.watchguru.api.apis.TasteControllerApi
import dev.huelin.watchguru.api.apis.FavouritesControllerApi
import dev.huelin.watchguru.api.apis.ListsControllerApi
import dev.huelin.watchguru.api.apis.CastControllerApi
import dev.huelin.watchguru.api.apis.TitleControllerApi
import dev.huelin.watchguru.api.apis.WatchHistoryControllerApi
import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.infrastructure.Serializer
import dev.huelin.watchguru.R
import dev.huelin.watchguru.data.ApiLog
import dev.huelin.watchguru.data.ApiLogInterceptor
import dev.huelin.watchguru.data.AuthInterceptor
import dev.huelin.watchguru.data.ContentLanguageInterceptor
import dev.huelin.watchguru.data.DeviceRegionInterceptor
import dev.huelin.watchguru.data.EncryptedTokenStore
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.TasteRepository
import dev.huelin.watchguru.data.FavouritesRepository
import dev.huelin.watchguru.data.ListsRepository
import dev.huelin.watchguru.data.CastRepository
import dev.huelin.watchguru.data.SessionAuthenticator
import dev.huelin.watchguru.data.SessionEvents
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.data.SessionRepository
import dev.huelin.watchguru.data.TokenStore
import dev.huelin.watchguru.data.AppleCallbacks
import dev.huelin.watchguru.data.TraktCallbacks
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.data.apiDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.overwriteWith
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
// The reified extension. Without it retrofit.create() resolves to Retrofit's
// Java create(Class<T>) and the compiler asks for the argument that the Kotlin
// form exists to avoid.
import retrofit2.create
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.math.BigDecimal
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

/**
 * Marks the client and Retrofit used only for the token endpoints.
 *
 * That stack has no [SessionAuthenticator] and no [AuthInterceptor]. Both would
 * be wrong here: the token endpoints take their credential in the body, and a
 * refusal from the refresh endpoint must not itself trigger a refresh.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AuthStack

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun tokenStore(@ApplicationContext context: Context): TokenStore = EncryptedTokenStore(context)

    @Provides
    @Singleton
    fun json(): Json = Json {
        // The backend may add response fields before this app is updated; a
        // shipped app cannot be forced to upgrade, so unknown keys must never
        // be fatal.
        ignoreUnknownKeys = true
        explicitNulls = false
        // The generated models mark every date, timestamp and decimal
        // @Contextual, so this Json must carry the client's adapters. Without
        // them any response containing a timestamp fails to decode, which on
        // screen is "Something went wrong" over a 200.
        serializersModule = apiSerializers()
    }

    /**
     * The generated client's adapters, with the decimal one replaced.
     *
     * overwriteWith rather than a second contextual() for the same class,
     * which throws: a SerializersModule refuses to register one type twice.
     * Overwriting keeps every other generated adapter -- the date ones in
     * particular -- and survives regenerating the client, which an edit to the
     * generated BigDecimalAdapter would not. See [DecimalSerializer].
     */
    @OptIn(ExperimentalSerializationApi::class)
    private fun apiSerializers(): SerializersModule =
        Serializer.kotlinxSerializationAdapters overwriteWith SerializersModule {
            contextual(BigDecimal::class, DecimalSerializer)
        }

    private fun logging(): HttpLoggingInterceptor = HttpLoggingInterceptor().apply {
        // BASIC, not BODY: bodies carry the tokens themselves and the user's
        // viewing history, neither of which belongs in logcat.
        level = HttpLoggingInterceptor.Level.BASIC
    }

    @Provides
    @Singleton
    @AuthStack
    fun authOkHttp(): OkHttpClient = OkHttpClient.Builder()
        // The token exchange is where a first sign-in creates the account, so
        // this stack is the one that needs it; see DeviceRegionInterceptor.
        .addInterceptor(DeviceRegionInterceptor())
        .apply { if (BuildConfig.DEBUG) addInterceptor(logging()) }
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    @AuthStack
    fun authRetrofit(@AuthStack client: OkHttpClient, json: Json): Retrofit = Retrofit.Builder()
        .baseUrl(BuildConfig.API_BASE_URL)
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()

    @Provides
    @Singleton
    fun authApi(@AuthStack retrofit: Retrofit): AuthenticationApi = retrofit.create()

    /** The update check (#327): public, so on the stack without a session. */
    @Provides
    @Singleton
    fun appConfigApi(@AuthStack retrofit: Retrofit): AppConfigControllerApi = retrofit.create()

    @Provides
    @Singleton
    fun sessionRepository(auth: AuthenticationApi): SessionRepository =
        SessionRepository(auth, Dispatchers.IO)

    /**
     * Shared, because the screen that changes the profile and the screens that
     * have to reload afterwards never meet.
     */
    @Provides
    @Singleton
    fun profileEvents(): ProfileEvents = ProfileEvents()

    /** Shared, because the activity the browser opens and the Trakt screen never meet. */
    @Provides
    @Singleton
    fun traktCallbacks(): TraktCallbacks = TraktCallbacks()

    /** Shared for the same reason: Sign in with Apple's browser return (#208). */
    @Provides
    @Singleton
    fun appleCallbacks(): AppleCallbacks = AppleCallbacks()

    /**
     * The client every other call goes through.
     *
     * The authenticator is what keeps a session alive past the fifteen-minute
     * access token. It refreshes on the server's 401 rather than on a clock,
     * and it clears the session when the refresh token is refused -- which is
     * not transient: it means revoked, expired, or detected as reused. A
     * renewal that merely could not be made keeps the session (#406).
     */
    @Provides
    @Singleton
    fun okHttp(
        @ApplicationContext context: Context,
        tokens: TokenStore,
        sessions: SessionRepository,
        events: SessionEvents,
        apiLog: ApiLog,
    ): OkHttpClient =
        OkHttpClient.Builder()
            .dispatcher(apiDispatcher())
            // First, so it times the whole call, a renewal included (#323).
            .addInterceptor(ApiLogInterceptor(apiLog))
            .addInterceptor(AuthInterceptor(tokens))
            .addInterceptor(DeviceRegionInterceptor())
            .addInterceptor(ContentLanguageInterceptor { context.getString(R.string.content_language) })
            .authenticator(
                SessionAuthenticator(
                    tokens = tokens,
                    refresh = { refreshToken -> sessions.refresh(refreshToken) },
                    onSessionLost = {
                        tokens.clear()
                        events.onSessionLost()
                    },
                )
            )
            .apply { if (BuildConfig.DEBUG) addInterceptor(logging()) }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

    @Provides
    @Singleton
    fun retrofit(client: OkHttpClient, json: Json): Retrofit = Retrofit.Builder()
        .baseUrl(BuildConfig.API_BASE_URL)
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()

    @Provides @Singleton fun titleApi(retrofit: Retrofit): TitleControllerApi = retrofit.create()
    @Provides @Singleton fun watchlistApi(retrofit: Retrofit): WatchlistControllerApi = retrofit.create()
    @Provides @Singleton fun historyApi(retrofit: Retrofit): WatchHistoryControllerApi = retrofit.create()
    @Provides @Singleton fun meApi(retrofit: Retrofit): MeControllerApi = retrofit.create()
    @Provides @Singleton
    fun mediaServerApi(retrofit: Retrofit): MediaServerControllerApi = retrofit.create()
    @Provides @Singleton
    fun streamingApi(retrofit: Retrofit): StreamingControllerApi = retrofit.create()
    @Provides @Singleton fun traktApi(retrofit: Retrofit): TraktControllerApi = retrofit.create()
    @Provides @Singleton
    fun plexAccountApi(retrofit: Retrofit): PlexAccountControllerApi = retrofit.create()
    @Provides @Singleton fun importApi(retrofit: Retrofit): ImportControllerApi = retrofit.create()
    @Provides @Singleton fun exportApi(retrofit: Retrofit): ExportControllerApi = retrofit.create()
    @Provides @Singleton
    fun notificationApi(retrofit: Retrofit): NotificationControllerApi = retrofit.create()
    @Provides @Singleton fun socialApi(retrofit: Retrofit): SocialControllerApi = retrofit.create()
    @Provides @Singleton fun quizApi(retrofit: Retrofit): QuizControllerApi = retrofit.create()
    @Provides @Singleton fun tasteApi(retrofit: Retrofit): TasteControllerApi = retrofit.create()

    @Provides
    @Singleton
    fun tasteRepository(api: TasteControllerApi, analytics: Analytics): TasteRepository =
        TasteRepository(api, ioDispatcher(), usage = analytics)

    @Provides @Singleton fun castApi(retrofit: Retrofit): CastControllerApi = retrofit.create()

    @Provides
    @Singleton
    fun castRepository(api: CastControllerApi): CastRepository = CastRepository(api, ioDispatcher())

    @Provides @Singleton fun favouritesApi(retrofit: Retrofit): FavouritesControllerApi = retrofit.create()

    @Provides
    @Singleton
    fun favouritesRepository(api: FavouritesControllerApi): FavouritesRepository =
        FavouritesRepository(api, ioDispatcher())

    @Provides @Singleton fun listsApi(retrofit: Retrofit): ListsControllerApi = retrofit.create()

    @Provides
    @Singleton
    fun listsRepository(api: ListsControllerApi): ListsRepository = ListsRepository(api, ioDispatcher())

    @Provides
    @Singleton
    fun socialRepository(
        api: SocialControllerApi,
        quizzes: QuizControllerApi,
        analytics: Analytics,
    ): SocialRepository =
        SocialRepository(
            api,
            quizzes,
            ioDispatcher(),
            onUsage = analytics::log,
            onFollowing = { analytics.setProperty(UsageEvent.UserProperty.FRIENDS, UsageEvent.Bucket.count(it)) },
            now = android.os.SystemClock::elapsedRealtime,
        )

    @Provides
    @Singleton
    fun repository(
        titles: TitleControllerApi,
        watchlist: WatchlistControllerApi,
        history: WatchHistoryControllerApi,
        me: MeControllerApi,
        servers: MediaServerControllerApi,
        streaming: StreamingControllerApi,
        trakt: TraktControllerApi,
        plex: PlexAccountControllerApi,
        imports: ImportControllerApi,
        notifications: NotificationControllerApi,
        analytics: Analytics,
    ): WatchGuruRepository = WatchGuruRepository(
        titles, watchlist, history, me, servers, streaming, trakt, plex, imports, notifications,
        ioDispatcher(),
        usage = analytics,
    )

    private fun ioDispatcher(): CoroutineDispatcher = Dispatchers.IO
}

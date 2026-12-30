package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.TasteControllerApi
import dev.huelin.watchguru.api.models.TasteDeckResponse
import dev.huelin.watchguru.api.models.TasteProfileResponse
import dev.huelin.watchguru.di.NetworkModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response
import java.lang.reflect.Proxy

/** What the taste setup leaves out of an answer newer than itself (#438). */
class TasteRepositoryTest {

    private val json = NetworkModule.json()

    private val profile = json.decodeFromString<TasteProfileResponse>(
        """
        {"genres":["WESTERN","DRAMA"],"kinds":"BOTH","notInterested":0,"seen":0,"skipped":0,"want":0,
         "topGenres":[{"genre":"WESTERN","share":0.6},{"genre":"DRAMA","share":0.4}]}
        """.trimIndent(),
    )

    private val deck = json.decodeFromString<TasteDeckResponse>(
        """
        {"cards":[
          {"providerId":1,"title":"A podcast","titleType":"PODCAST","reason":"POPULAR","genres":[],"genreIds":[]},
          {"providerId":2,"title":"A film","titleType":"MOVIE","reason":"A_NEW_REASON","genres":[],"genreIds":[]}]}
        """.trimIndent(),
    )

    private val repository = TasteRepository(
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TasteControllerApi::class.java)) { _, method, _ ->
            when (method.name) {
                "getTasteProfile" -> Response.success(profile)
                "getTasteDeck" -> Response.success(deck)
                else -> error("unused")
            }
        } as TasteControllerApi,
        Dispatchers.Unconfined,
    )

    @Test
    fun `a new genre is left out, so that saving does not send it back`() = runTest {
        val shown = repository.profile().valueOrNull()

        assertEquals(listOf("DRAMA"), shown?.genres?.map { it.value })
        assertEquals(listOf("DRAMA"), shown?.topGenres?.map { it.genre.value })
    }

    @Test
    fun `a card of a new kind is left out, one with a new reason stays`() = runTest {
        assertEquals(listOf(2L), repository.deck().valueOrNull()?.map { it.providerId })
    }
}

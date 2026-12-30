package dev.huelin.watchguru.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reading what the backend's `FcmChannel` sends (#422). */
class EpisodeNewsTest {

    private val data = mapOf(
        "title" to "Severance",
        "body" to "S2 E3 is out",
        "deepLink" to "watchguru://titles/7/episodes/9",
        "series" to "title-7",
        "about" to "episode-9",
        "imageUrl" to "https://image.tmdb.org/t/p/w780/still.jpg",
    )

    @Test
    fun `reads a new episode`() {
        assertEquals(
            EpisodeNews(
                title = "Severance",
                body = "S2 E3 is out",
                deepLink = "watchguru://titles/7/episodes/9",
                about = "episode-9",
                imageUrl = "https://image.tmdb.org/t/p/w780/still.jpg",
            ),
            EpisodeNews.from(data),
        )
    }

    @Test
    fun `does without a picture`() {
        assertNull(EpisodeNews.from(data - "imageUrl")?.imageUrl)
        assertNull(EpisodeNews.from(data + ("imageUrl" to "http://example.com/a.jpg"))?.imageUrl)
    }

    @Test
    fun `shows nothing it cannot open or name`() {
        assertNull(EpisodeNews.from(data - "deepLink"))
        assertNull(EpisodeNews.from(data + ("deepLink" to "https://example.com")))
        assertNull(EpisodeNews.from(data - "title"))
    }
}

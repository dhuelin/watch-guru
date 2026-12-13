package dev.huelin.watchguru.ui.social

import dev.huelin.watchguru.api.models.RecommendationResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

class RecommendationLibraryTest {

    private fun item(inLibrary: Boolean?, providerId: Long?) = RecommendationResponse(
        createdAt = OffsetDateTime.parse("2026-12-09T20:00:00Z"),
        handle = "alice",
        id = 1,
        name = "Alice",
        seen = false,
        title = "Paddington 2",
        titleId = 7,
        titleType = RecommendationResponse.TitleType.MOVIE,
        inLibrary = inLibrary,
        providerId = providerId,
    )

    @Test
    fun `add is offered only when the server says it is not in the library`() {
        assertTrue(canAdd(item(inLibrary = false, providerId = 346648)))
        assertFalse(canAdd(item(inLibrary = true, providerId = 346648)))
        // An older server sends neither field: offer nothing rather than guess.
        assertFalse(canAdd(item(inLibrary = null, providerId = null)))
        assertFalse(canAdd(item(inLibrary = false, providerId = null)))
    }

    @Test
    fun `what was added here wins over what the list said`() {
        assertEquals(WantState.ALREADY_IN_LIBRARY, libraryState(item(true, 1), null))
        assertNull(libraryState(item(false, 1), null))
        assertEquals(WantState.ADDED, libraryState(item(false, 1), WantState.ADDED))
        assertEquals(WantState.ADDING, libraryState(item(false, 1), WantState.ADDING))
    }
}

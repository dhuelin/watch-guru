package dev.huelin.watchguru.ui.share

import org.junit.Assert.assertEquals
import org.junit.Test

/** The links under share cards name sources that website/src/get.js counts (#429). */
class ShareCardLinkTest {

    @Test
    fun `each card says which card it was`() {
        assertEquals(
            listOf(
                "https://watchguru.moonwiselabs.com/get?src=card_stats",
                "https://watchguru.moonwiselabs.com/get?src=card_favourites",
                "https://watchguru.moonwiselabs.com/get?src=card_log",
                "https://watchguru.moonwiselabs.com/get?src=card_wrap",
            ),
            ShareCardKind.entries.map { it.appLink },
        )
    }
}

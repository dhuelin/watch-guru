package dev.huelin.watchguru.data

import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The language the backend is asked to answer the catalogue in. */
class ContentLanguageInterceptorTest {

    private val request = Request.Builder().url("https://api.example/api/v1/titles/1").build()

    @Test
    fun `asks for the app's language`() {
        assertEquals("de", ContentLanguageInterceptor.withLanguage(request, "de").header("Accept-Language"))
    }

    @Test
    fun `replaces a header already there rather than sending two`() {
        val withEnglish = request.newBuilder().header("Accept-Language", "en").build()
        val asked = ContentLanguageInterceptor.withLanguage(withEnglish, "de")
        assertEquals(listOf("de"), asked.headers("Accept-Language"))
    }

    @Test
    fun `sends nothing rather than an empty header`() {
        assertNull(ContentLanguageInterceptor.withLanguage(request, " ").header("Accept-Language"))
    }
}

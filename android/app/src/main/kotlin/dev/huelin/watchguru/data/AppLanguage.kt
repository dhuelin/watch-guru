package dev.huelin.watchguru.data

import java.util.Locale

/**
 * The language the app's screens are in, named for a reader.
 *
 * Named in that language itself ("Deutsch", not "German"), the way the
 * system's own language lists do, so somebody who switched to a language they
 * read better can find their way back. The code is the app's own
 * `content_language` resource, which is the language the screens resolved to
 * rather than the device's first preference.
 */
object AppLanguage {

    /** "Deutsch" for "de", "English" for "en", the code itself if unknown. */
    fun name(code: String): String {
        val own = Locale.forLanguageTag(code)
        val name = own.getDisplayLanguage(own)
        if (name.isBlank() || name == code) return code
        return name.replaceFirstChar { it.titlecase(own) }
    }
}

package dev.huelin.watchguru.data

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/**
 * Something to say to the user, decided away from the screen that says it.
 *
 * Logic that picks a sentence -- which state a connection is in, why sign-in
 * failed -- belongs in plain classes that run on a JVM, so it cannot call
 * `stringResource`. Returning a `String` from there is how English text kept
 * reaching German screens: the literal compiled, the screen showed it, and
 * nothing said it was never translated. Returning a resource id instead keeps
 * the decision testable and leaves the wording to the catalogue, resolved by
 * [dev.huelin.watchguru.ui.words] at the last moment.
 */
sealed interface Sentence {

    /** A catalogue string, with its format arguments. */
    data class Text(@StringRes val id: Int, val args: List<Any> = emptyList()) : Sentence

    /** A catalogue plural, chosen by [count] and formatted with it. */
    data class Plural(@PluralsRes val id: Int, val count: Int) : Sentence

    /**
     * Words that are already what to show: the server's own error message,
     * or a sentence the caller resolved itself.
     */
    data class Verbatim(val text: String) : Sentence
}

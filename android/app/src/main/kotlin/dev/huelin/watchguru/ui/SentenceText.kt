package dev.huelin.watchguru.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.huelin.watchguru.data.Sentence

/** The words for this [Sentence], in the app's current language. */
@Composable
fun Sentence.words(): String = when (this) {
    is Sentence.Text -> stringResource(id, *args.toTypedArray())
    is Sentence.Plural -> pluralStringResource(id, count, count)
    is Sentence.Verbatim -> text
}

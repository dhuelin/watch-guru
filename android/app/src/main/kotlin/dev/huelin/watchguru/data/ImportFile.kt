package dev.huelin.watchguru.data

/** A picked file: text for every export but one, bytes for a ZIP (Letterboxd's). */
sealed interface ImportFile {
    data class Text(val text: String) : ImportFile
    class Zip(val bytes: ByteArray) : ImportFile
}

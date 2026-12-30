package dev.huelin.watchguru.data

import dev.huelin.watchguru.data.offline.FileStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The last few searches on this device, offered while the search box is
 * empty (#461), as on iOS. Kept on the device only, and cleared on sign-out:
 * what somebody searched for is theirs.
 */
@Singleton
class RecentSearches @Inject constructor(
    private val store: FileStore,
    private val json: Json,
) {

    private val _searches = MutableStateFlow(read())

    /** Newest first. */
    val searches: StateFlow<List<String>> = _searches.asStateFlow()

    /** Puts [query] first, without a second one that differs only in case. */
    fun add(query: String) {
        val text = query.trim()
        if (text.length < MIN_LENGTH) return
        val updated = (listOf(text) + _searches.value.filterNot { it.equals(text, ignoreCase = true) }).take(LIMIT)
        if (updated == _searches.value) return
        store.write(FILE_NAME, json.encodeToString(SERIALIZER, updated))
        _searches.value = updated
    }

    fun clear() {
        store.delete(FILE_NAME)
        _searches.value = emptyList()
    }

    /** A file that cannot be read is no recent searches, not an error. */
    private fun read(): List<String> {
        val content = store.read(FILE_NAME) ?: return emptyList()
        return runCatching { json.decodeFromString(SERIALIZER, content) }.getOrDefault(emptyList())
    }

    private companion object {
        const val FILE_NAME = "recent-searches.json"
        const val LIMIT = 8

        /** What the server searches for. */
        const val MIN_LENGTH = 2
        val SERIALIZER = ListSerializer(String.serializer())
    }
}

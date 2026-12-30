package dev.huelin.watchguru.data

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** How a screen of titles is laid out: a shelf of posters, or rows. */
enum class CollectionLayout { GRID, LIST }

/** The order of the Library's titles, as on iOS (#461). */
enum class LibrarySort { RECENTLY_ADDED, TITLE, RATING, RELEASE_DATE }

/**
 * The grid or list chosen on Library and Search, kept on this device.
 *
 * Per device, like the appearance: it is about the screen in front of you, and
 * a tablet may well want posters where a phone wants rows. Null means nothing
 * was chosen yet, so the screen uses its own default.
 */
@Singleton
class LayoutStore(private val prefs: SharedPreferences) {

    @Inject
    constructor(@ApplicationContext context: Context) :
        this(context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE))

    private val _library = MutableStateFlow(read(KEY_LIBRARY))
    val library: StateFlow<CollectionLayout?> = _library.asStateFlow()

    private val _search = MutableStateFlow(read(KEY_SEARCH))
    val search: StateFlow<CollectionLayout?> = _search.asStateFlow()

    fun setLibrary(layout: CollectionLayout) {
        prefs.edit().putString(KEY_LIBRARY, layout.name).apply()
        _library.value = layout
    }

    private val _librarySort = MutableStateFlow(
        LibrarySort.entries.firstOrNull { it.name == prefs.getString(KEY_LIBRARY_SORT, null) }
            ?: LibrarySort.RECENTLY_ADDED,
    )
    val librarySort: StateFlow<LibrarySort> = _librarySort.asStateFlow()

    fun setLibrarySort(sort: LibrarySort) {
        prefs.edit().putString(KEY_LIBRARY_SORT, sort.name).apply()
        _librarySort.value = sort
    }

    fun setSearch(layout: CollectionLayout) {
        prefs.edit().putString(KEY_SEARCH, layout.name).apply()
        _search.value = layout
    }

    private fun read(key: String): CollectionLayout? =
        prefs.getString(key, null)?.let { saved -> CollectionLayout.entries.firstOrNull { it.name == saved } }

    private companion object {
        // The same file as the appearance: one place for this device's settings.
        const val FILE_NAME = "watch_guru_settings"
        const val KEY_LIBRARY = "library_layout"
        const val KEY_LIBRARY_SORT = "library_sort"
        const val KEY_SEARCH = "search_layout"
    }
}

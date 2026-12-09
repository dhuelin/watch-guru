package dev.huelin.watchguru.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** The two halves of Home: what to watch now, and what is about to air. */
enum class HomeSection { UP_NEXT, COMING_UP }

/** How Coming up is laid out. */
enum class ComingUpLayout { LIST, WEEK, MONTH }

/**
 * Which half of Home was last open and how Coming up is laid out, kept on
 * this device. Per device, like the appearance: it is about the screen in
 * front of you.
 */
@Singleton
class HomePrefs @Inject constructor(@ApplicationContext context: Context) {

    private val prefs = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    private val _section = MutableStateFlow(read(KEY_SECTION, HomeSection.entries, HomeSection.UP_NEXT))
    val section: StateFlow<HomeSection> = _section.asStateFlow()

    private val _layout = MutableStateFlow(read(KEY_LAYOUT, ComingUpLayout.entries, ComingUpLayout.LIST))
    val layout: StateFlow<ComingUpLayout> = _layout.asStateFlow()

    fun setSection(section: HomeSection) {
        prefs.edit().putString(KEY_SECTION, section.name).apply()
        _section.value = section
    }

    fun setLayout(layout: ComingUpLayout) {
        prefs.edit().putString(KEY_LAYOUT, layout.name).apply()
        _layout.value = layout
    }

    private fun <T : Enum<T>> read(key: String, values: List<T>, default: T): T =
        prefs.getString(key, null)?.let { saved -> values.firstOrNull { it.name == saved } } ?: default

    private companion object {
        const val FILE_NAME = "home"
        const val KEY_SECTION = "section"
        const val KEY_LAYOUT = "coming_up_layout"
    }
}

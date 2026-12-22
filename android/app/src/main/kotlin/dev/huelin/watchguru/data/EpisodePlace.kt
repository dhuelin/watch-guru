package dev.huelin.watchguru.data

import android.content.res.Resources
import dev.huelin.watchguru.R

/**
 * Where an episode sits in its series, the same on every screen and widget
 * (#347, docs/DESIGN.md "Copy"): "S2 E5" to read, localised (S2 F5, T2 E5,
 * S2 É5), and "season 2, episode 5" to hear.
 *
 * Most answers carry only the server's code ("S02E05"), so a place is read
 * from that as well as made from numbers. A code in any other shape is shown
 * as it came.
 */
data class EpisodePlace(val season: Int, val episode: Int) {

    fun short(resources: Resources): String = resources.getString(R.string.episode_place, season, episode)

    fun spoken(resources: Resources): String = resources.getString(R.string.episode_place_spoken, season, episode)

    /** "S2 E1–E8" in one season, "S2 E9–S3 E2" across two. */
    fun rangeTo(last: EpisodePlace, resources: Resources): String =
        short(resources) + "–" + if (last.season == season) {
            resources.getString(R.string.episode_place_episode, last.episode)
        } else {
            last.short(resources)
        }

    companion object {
        private val CODE = Regex("""S(\d+)E(\d+)""", RegexOption.IGNORE_CASE)

        /** The place in the server's code: "S" season "E" episode, digits only. */
        fun parse(code: String): EpisodePlace? {
            val match = CODE.matchEntire(code) ?: return null
            val season = match.groupValues[1].toIntOrNull() ?: return null
            val episode = match.groupValues[2].toIntOrNull() ?: return null
            return EpisodePlace(season, episode)
        }

        fun short(code: String, resources: Resources): String = parse(code)?.short(resources) ?: code

        fun spoken(code: String, resources: Resources): String = parse(code)?.spoken(resources) ?: code
    }
}

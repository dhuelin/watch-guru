package dev.huelin.watchguru.ui.detail

import dev.huelin.watchguru.api.models.EpisodeResponse
import dev.huelin.watchguru.api.models.LibraryEntry
import dev.huelin.watchguru.api.models.SeasonsResponse
import dev.huelin.watchguru.api.models.TitleProgress
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.data.offline.PendingMutation
import kotlin.math.roundToInt

/**
 * A change made on the title screen, as far as that screen can show it.
 *
 * The screen shows a change with the tap that makes it (#414) and keeps
 * showing it while it waits for a connection (#413). What the server makes of
 * it is read afterwards and replaces this.
 */
sealed interface TitleChange {
    data class Episode(val episodeId: Long, val watched: Boolean) : TitleChange

    /** Every aired episode of the main run up to and including this one. */
    data class UpTo(val episodeId: Long) : TitleChange

    data class Season(val seasonNumber: Int) : TitleChange
    data class Status(val status: LibraryEntry.Status) : TitleChange

    /** @param rating null takes the rating back */
    data class Rating(val rating: Int?) : TitleChange
    data object Added : TitleChange
    data object Removed : TitleChange

    /** Whether episodes are ticked with it. */
    val ticks: Boolean get() = this is UpTo || this is Season || (this is Episode && watched)
}

/**
 * What the title screen knows about one title.
 *
 * @param progress null for a film, and when it could not be read
 * @param seasons null for a film, and when they could not be read
 * @param added put into the library by a change the server has not answered
 *   yet. Not an entry: the server assigns the id that a status or a rating is
 *   written to, so until then there is nothing here to change.
 */
data class TitlePage(
    val title: TitleResponse,
    val progress: TitleProgress? = null,
    val seasons: SeasonsResponse? = null,
    val added: Boolean = false,
) {

    fun with(changes: List<TitleChange>): TitlePage = changes.fold(this, TitlePage::with)

    /** The page as it is once [change] has been made. */
    fun with(change: TitleChange): TitlePage = when (change) {
        is TitleChange.Episode ->
            if (change.watched) mark { it.id == change.episodeId } else unmark(change.episodeId)

        is TitleChange.UpTo -> {
            val last = episodes().firstOrNull { it.id == change.episodeId }
            when {
                last == null -> this
                // The server leaves specials alone in both directions.
                last.seasonNumber <= 0 -> this
                else -> mark { it.seasonNumber > 0 && !it.isAfter(last) }
            }
        }

        is TitleChange.Season -> mark { it.seasonNumber == change.seasonNumber }

        is TitleChange.Status -> {
            val changed = entry { it.copy(status = change.status) }
            // Watched, for a series, ticks its episodes too (#168).
            if (change.status == LibraryEntry.Status.COMPLETED && title.library != null) {
                changed.mark { it.seasonNumber > 0 }
            } else {
                changed
            }
        }

        is TitleChange.Rating -> entry { it.copy(rating = change.rating?.toBigDecimal()) }
        TitleChange.Added -> if (title.library == null) copy(added = true) else this
        TitleChange.Removed -> copy(title = title.copy(library = null), added = false)
    }

    /**
     * The changes among [waiting] that are about this title, in the order
     * they were made. The queue holds those of every title.
     */
    fun changesIn(waiting: List<PendingMutation>): List<TitleChange> = waiting.flatMap { mutation ->
        when (mutation) {
            is PendingMutation.MarkEpisodeWatched ->
                listOf(TitleChange.Episode(mutation.episodeId, watched = true)).takeIf { mutation.titleId == title.id }
            // Names no title: about this one if the episode is in its list.
            is PendingMutation.UnmarkEpisode ->
                listOf(TitleChange.Episode(mutation.episodeId, watched = false)).takeIf { holds(mutation.episodeId) }
            is PendingMutation.MarkWatchedUpTo -> listOf(TitleChange.UpTo(mutation.episodeId))
                .takeIf { mutation.titleId?.let { it == title.id } ?: holds(mutation.episodeId) }
            is PendingMutation.MarkSeasonWatched ->
                listOf(TitleChange.Season(mutation.seasonNumber)).takeIf { mutation.titleId == title.id }
            is PendingMutation.AddToLibrary -> listOf(TitleChange.Added).takeIf {
                mutation.providerId == title.providerId && mutation.titleType == title.titleType.value
            }
            is PendingMutation.UpdateLibraryItem ->
                changes(mutation).takeIf { mutation.itemId == title.library?.itemId }
            is PendingMutation.RemoveFromLibrary ->
                listOf(TitleChange.Removed).takeIf { mutation.itemId == title.library?.itemId }
            is PendingMutation.LogFilmWatched, is PendingMutation.ReviewEpisode -> null
        }.orEmpty()
    }

    private fun changes(mutation: PendingMutation.UpdateLibraryItem): List<TitleChange> = listOfNotNull(
        mutation.status
            ?.let { name -> LibraryEntry.Status.entries.firstOrNull { it.name == name } }
            ?.let(TitleChange::Status),
        when {
            mutation.clearRating == true -> TitleChange.Rating(null)
            else -> mutation.rating?.let { TitleChange.Rating(it.roundToInt()) }
        },
    )

    private fun holds(episodeId: Long): Boolean = episodes().any { it.id == episodeId }

    private fun episodes(): List<EpisodeResponse> = seasons?.seasons.orEmpty().flatMap { it.episodes }

    private fun entry(change: (LibraryEntry) -> LibraryEntry): TitlePage =
        title.library?.let { copy(title = title.copy(library = change(it))) } ?: this

    /** Ticks the aired episodes that match and are not ticked yet. */
    private fun mark(matches: (EpisodeResponse) -> Boolean): TitlePage {
        val marked = episodes().filter { it.aired && !it.watched && matches(it) }
        if (marked.isEmpty()) return this
        val ids = marked.mapTo(HashSet()) { it.id }
        val after = episodesChanged(ids) { it.copy(watched = true, watchCount = maxOf(it.watchCount, 1)) }
        val latest = marked.filter { it.seasonNumber > 0 }.maxWithOrNull(BroadcastOrder) ?: return after
        return after.withNext(after.nextAfter(latest))
    }

    private fun unmark(episodeId: Long): TitlePage {
        val episode = episodes().firstOrNull { it.id == episodeId && it.watched } ?: return this
        val after = episodesChanged(setOf(episodeId)) { it.copy(watched = false, watchCount = 0) }
        if (episode.seasonNumber <= 0) return after
        val next = progress?.nextEpisodeId?.let { id -> episodes().firstOrNull { it.id == id } }
        // The episode after the one watched last comes next. Which one was
        // watched last, only the server knows. Unticking the last one ticked
        // is what people do, and then it is most likely the last one still
        // ticked before it: E8 ticked by mistake after E1 to E3 and taken
        // back leaves E4 next, not E8.
        val wasLast = after.mainRun().none { it.watched && it.isAfter(episode) && (next == null || next.isAfter(it)) } &&
            (next == null || next.isAfter(episode))
        if (!wasLast) return after
        val run = after.mainRun()
        val latest = run.lastOrNull { it.watched && !it.isAfter(episode) }
        return after.withNext(run.firstOrNull { !it.watched && (latest == null || it.isAfter(latest)) })
    }

    /** Applies [change] to the episodes named and moves the counts with them. */
    private fun episodesChanged(ids: Set<Long>, change: (EpisodeResponse) -> EpisodeResponse): TitlePage {
        val shown = seasons ?: return this
        val changed = shown.copy(
            seasons = shown.seasons.map { season ->
                if (season.episodes.none { it.id in ids }) return@map season
                val episodes = season.episodes.map { if (it.id in ids) change(it) else it }
                // By the difference rather than counted anew, so a count the
                // server made by its own rule is not replaced by this one's.
                val moved = episodes.count { it.watched } - season.episodes.count { it.watched }
                season.copy(
                    episodes = episodes,
                    watchedEpisodes = (season.watchedEpisodes + moved).coerceIn(0, season.airedEpisodes),
                )
            },
        )
        val moved = changed.mainRunWatched() - shown.mainRunWatched()
        return copy(
            seasons = changed,
            progress = progress?.let {
                val watched = (it.watchedEpisodes + moved).coerceIn(0, it.airedEpisodes)
                it.copy(
                    watchedEpisodes = watched,
                    percentComplete = if (it.airedEpisodes == 0) 0 else (watched * 100.0 / it.airedEpisodes).roundToInt(),
                )
            },
        )
    }

    private fun mainRun(): List<EpisodeResponse> =
        episodes().filter { it.aired && it.seasonNumber > 0 }.sortedWith(BroadcastOrder)

    /**
     * What to watch after [latest] has been watched: the server's rule
     * (NextEpisode). The first one left after it; none when it was the last
     * to air; the first gap anywhere when only watched ones follow.
     */
    private fun nextAfter(latest: EpisodeResponse): EpisodeResponse? {
        val run = mainRun()
        val following = run.filter { it.isAfter(latest) }
        return following.firstOrNull { !it.watched }
            ?: if (following.isEmpty()) null else run.firstOrNull { !it.watched }
    }

    private fun withNext(next: EpisodeResponse?): TitlePage = copy(
        progress = progress?.copy(
            nextEpisodeId = next?.id,
            nextEpisodeCode = next?.code,
            nextEpisodeName = next?.name,
        ),
    )
}

private val BroadcastOrder = compareBy<EpisodeResponse>({ it.seasonNumber }, { it.episodeNumber })

private fun EpisodeResponse.isAfter(other: EpisodeResponse): Boolean = BroadcastOrder.compare(this, other) > 0

private fun SeasonsResponse.mainRunWatched(): Int =
    seasons.filter { it.seasonNumber > 0 }.sumOf { season -> season.episodes.count { it.watched } }

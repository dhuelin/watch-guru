package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.models.StreamingServiceResponse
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
 * Which streaming services the user says they pay for.
 *
 * Used to order "Where to watch": a subscription they already hold costs them
 * nothing, so it belongs above a free service they have never heard of. See
 * [WatchOffers.group], whose ordering comment promised this before it existed.
 *
 * ### Why this lives on the device
 *
 * It is not on the backend, and that is a deliberate limit rather than an
 * oversight. The region *is* server-side because the server needs it — every
 * availability query is per country. This is only ever read to arrange a list
 * the client already has, so the client can own it, and owning it there means
 * no new endpoint, no migration, and no regenerated API client.
 *
 * What that costs: the selection does not follow the user to a second device.
 * #18 asks for it to *persist*, which this does. Moving it server-side later is
 * a migration of a handful of ids, and the seam for it is this class.
 *
 * ### Why it clears on sign-out
 *
 * "I pay for Netflix and MUBI" is a fact about a person, not about a phone. On
 * a shared device it would otherwise greet the next user with the last one's
 * subscriptions — the same reason the cached library and the widget feed go.
 */
@Singleton
class MyServices @Inject constructor(
    private val store: FileStore,
    private val json: Json,
) {

    private val _selected = MutableStateFlow(read())

    /**
     * The ids, observable so an open title screen re-orders as soon as the
     * picker is closed rather than on its next load.
     */
    val selected: StateFlow<Set<Long>> = _selected.asStateFlow()

    fun save(ids: Set<Long>) {
        // Sorted, so the file does not churn when a set iterates differently
        // between runs; a diff of this file should mean a real change.
        store.write(FileName, json.encodeToString(Serializer, ids.sorted()))
        _selected.value = ids
    }

    fun clear() {
        store.delete(FileName)
        _selected.value = emptySet()
    }

    private fun read(): Set<Long> {
        val content = store.read(FileName) ?: return emptySet()
        // A file we cannot parse is treated as no selection rather than as an
        // error: the worst case is an ordering the user has to set again, and
        // refusing to show "Where to watch" over it would be far worse.
        return runCatching { json.decodeFromString(Serializer, content).toSet() }
            .getOrDefault(emptySet())
    }

    private companion object {
        const val FileName = "my-services.json"

        /**
         * Named explicitly rather than reified, matching
         * [SnapshotCache][dev.huelin.watchguru.data.offline.SnapshotCache]:
         * the reified `encodeToString` lives in a different package from the
         * one this file already imports, and one import either way is not
         * worth a build failure.
         */
        val Serializer = ListSerializer(Long.serializer())
    }
}

/**
 * Rows the server lists that are not something you subscribe to: the media
 * servers and Trakt are connections, on the service list only so a watch event
 * can say where it came from. Plex is there twice, once for its webhook and
 * once for signing in, which is how it showed up twice in the picker.
 */
internal val ConnectionSlugs = setOf("plex", "plex-account", "jellyfin", "emby", "trakt")

/**
 * The services worth offering in "My services": the server's list without the
 * connections, in the server's order, which is most popular in the user's
 * country first (#537).
 */
fun pickableServices(services: List<StreamingServiceResponse>): List<StreamingServiceResponse> =
    services.filterNot { it.slug.lowercase() in ConnectionSlugs }

/**
 * How many of the most popular services head the picker. About one screen:
 * enough for the services most people have, few enough that "All services"
 * still starts above the fold.
 */
const val POPULAR_SERVICE_COUNT = 10

/**
 * The head of the picker, or nothing when the whole list is short enough to
 * scan, where a second copy of the same rows would only be noise.
 */
fun popularServices(pickable: List<StreamingServiceResponse>): List<StreamingServiceResponse> =
    if (pickable.size > POPULAR_SERVICE_COUNT * 2) pickable.take(POPULAR_SERVICE_COUNT) else emptyList()

private val ServiceNameOrder: Comparator<String> = run {
    val collator = java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY }
    Comparator { a, b -> collator.compare(a, b) }
}

/** Every service A to Z, which is how somebody looks for one by name. */
fun alphabeticalServices(services: List<StreamingServiceResponse>): List<StreamingServiceResponse> =
    services.sortedWith(compareBy(ServiceNameOrder) { it.name })

/**
 * The services whose name contains what was typed, ignoring case and accents,
 * so "disney" finds "Disney Plus" and "series" finds "Canal+ Séries". "+" and
 * "plus" are one, because TMDB writes both: "disney+" finds "Disney Plus" and
 * "amc plus" finds "AMC+".
 */
fun matchingServices(services: List<StreamingServiceResponse>, query: String): List<StreamingServiceResponse> {
    val needle = searchKey(query)
    if (needle.isEmpty()) return services
    return services.filter { searchKey(it.name).contains(needle) }
}

/**
 * The services to show: the country's list, and any service the user chose
 * that the list no longer has (a channel, another country's service, a choice
 * made before #537). Without them a ticked service would keep ordering "Where
 * to watch" with no way to see or untick it.
 */
fun servicesWithChosen(
    pickable: List<StreamingServiceResponse>,
    chosen: Set<Long>,
    every: List<StreamingServiceResponse>,
): List<StreamingServiceResponse> {
    val shown = pickable.map { it.id }.toSet()
    return pickable + every.filter { it.id in chosen && it.id !in shown }
}

private val CombiningMarks = Regex("\\p{Mn}+")
private val Spaces = Regex("\\s+")

/**
 * A name or a query as search compares it: lower case, no accents, "+" read
 * as "plus", and spaces left out, so "Disney+" and "disney plus" are the same
 * text.
 */
private fun searchKey(text: String): String =
    CombiningMarks.replace(java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD), "")
        .lowercase(java.util.Locale.ROOT)
        .replace("+", "plus")
        .replace(Spaces, "")

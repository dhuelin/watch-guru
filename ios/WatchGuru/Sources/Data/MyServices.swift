import Foundation
import Observation
import WatchGuruAPI

/// Which streaming services the user says they pay for.
///
/// Used to order "Where to watch": a subscription they already hold costs them
/// nothing, so it belongs above a free service they have never heard of. See
/// `WatchOffers.group`, whose ordering comment promised this before it existed.
///
/// ### Why this lives on the device
///
/// It is not on the backend, and that is a deliberate limit rather than an
/// oversight. The region *is* server-side because the server needs it — every
/// availability query is per country. This is only ever read to arrange a list
/// the client already has, so the client can own it, and owning it there means
/// no new endpoint, no migration, and no regenerated API client.
///
/// What that costs: the selection does not follow the user to a second device.
/// #18 asks for it to *persist*, which this does. Moving it server-side later
/// is a migration of a handful of ids, and the seam for it is this type.
///
/// ### Why it clears on sign-out
///
/// "I pay for Netflix and MUBI" is a fact about a person, not about a phone. On
/// a shared device it would otherwise greet the next user with the last one's
/// subscriptions — the same reason the cached library and the widget feed go.
@Observable
@MainActor
final class MyServices {

    private static let fileName = "my-services.json"

    /// Rows the server lists that are not something you subscribe to: the
    /// media servers and Trakt are connections, and are on the service list
    /// only so a watch event can say where it came from. Plex is there twice,
    /// once for its webhook and once for signing in, which is how it showed
    /// up twice in the picker.
    nonisolated static let connectionSlugs: Set<String> = [
        "plex", "plex-account", "jellyfin", "emby", "trakt", // not copy
    ]

    /// The services worth offering in "My services": the server's list
    /// without the connections, in the server's order, which is most popular
    /// in the user's country first (#537).
    nonisolated static func pickable(_ services: [StreamingServiceResponse]) -> [StreamingServiceResponse] {
        services.filter { !connectionSlugs.contains($0.slug.lowercased()) }
    }

    /// How many of the most popular services head the picker. About one
    /// screen: enough for the services most people have, few enough that
    /// "All services" still starts above the fold on a large phone.
    nonisolated static let popularCount = 10

    /// The head of the picker, or nothing when the whole list is short enough
    /// to scan, where a second copy of the same rows would only be noise.
    nonisolated static func popular(_ pickable: [StreamingServiceResponse]) -> [StreamingServiceResponse] {
        pickable.count > popularCount * 2 ? Array(pickable.prefix(popularCount)) : []
    }

    /// Every service A to Z, which is how somebody looks for one by name.
    nonisolated static func alphabetical(_ services: [StreamingServiceResponse]) -> [StreamingServiceResponse] {
        services.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    /// The services whose name contains what was typed, ignoring case and
    /// accents, so "disney" finds "Disney Plus" and "series" finds "Canal+
    /// Séries". "+" and "plus" are one, because TMDB writes both: "disney+"
    /// finds "Disney Plus" and "amc plus" finds "AMC+".
    nonisolated static func matching(
        _ services: [StreamingServiceResponse], _ query: String
    ) -> [StreamingServiceResponse] {
        let needle = searchKey(query)
        guard !needle.isEmpty else { return services }
        return services.filter { searchKey($0.name).contains(needle) }
    }

    /// A name or a query as search compares it: lower case, no accents, "+"
    /// read as "plus", and spaces left out, so "Disney+" and "disney plus"
    /// are the same text.
    nonisolated static func searchKey(_ text: String) -> String {
        text.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
            .replacingOccurrences(of: "+", with: "plus")
            .filter { !$0.isWhitespace }
    }

    /// The services to show: the country's list, and any service the user
    /// chose that the list no longer has (a channel, another country's
    /// service, a choice made before #537). Without them a ticked service
    /// would keep ordering "Where to watch" with no way to see or untick it.
    nonisolated static func withChosen(
        _ pickable: [StreamingServiceResponse],
        chosen: Set<Int64>,
        every: [StreamingServiceResponse]
    ) -> [StreamingServiceResponse] {
        let shown = Set(pickable.map(\.id))
        return pickable + every.filter { chosen.contains($0.id) && !shown.contains($0.id) }
    }

    private let store: OfflineStore

    /// The ids, observed so an open title screen re-orders as soon as the
    /// picker is dismissed rather than on its next load.
    private(set) var selected: Set<Int64>

    init(store: OfflineStore) {
        self.store = store
        self.selected = Self.read(from: store)
    }

    func save(_ ids: Set<Int64>) {
        selected = ids
        // Sorted, so the file does not churn when a set iterates differently
        // between runs; a diff of this file should mean a real change.
        guard let data = try? JSONEncoder().encode(ids.sorted()) else { return }
        store.write(Self.fileName, data)
    }

    func clear() {
        selected = []
        store.delete(Self.fileName)
    }

    private static func read(from store: OfflineStore) -> Set<Int64> {
        guard let data = store.read(fileName) else { return [] }
        // A file we cannot decode is treated as no selection rather than as an
        // error: the worst case is an ordering the user has to set again, and
        // refusing to show "Where to watch" over it would be far worse.
        guard let ids = try? JSONDecoder().decode([Int64].self, from: data) else { return [] }
        return Set(ids)
    }
}

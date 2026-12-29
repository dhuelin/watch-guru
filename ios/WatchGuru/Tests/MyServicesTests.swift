import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// The services the user says they pay for, and the three things that must hold
/// about where they are kept: it survives a restart, a damaged file does not
/// take a screen down with it, and signing out leaves nothing behind.
@MainActor
struct MyServicesTests {

    @Test("a selection survives a new instance")
    func selectionPersists() {
        // Two instances over one store is what a restart looks like from here:
        // the second reads what the first wrote, through the same file.
        let store = InMemoryOfflineStore()
        MyServices(store: store).save([3, 1])

        #expect(MyServices(store: store).selected == [1, 3])
    }

    @Test("nothing chosen reads as an empty set, not an error")
    func emptyByDefault() {
        #expect(MyServices(store: InMemoryOfflineStore()).selected.isEmpty)
    }

    @Test("a file that cannot be decoded reads as no selection")
    func corruptIsEmpty() {
        // The worst case is an ordering the user sets again. Throwing here
        // would take down "Where to watch", which is far worse than a list in
        // the wrong order.
        let store = InMemoryOfflineStore()
        store.write("my-services.json", Data("not json".utf8))

        #expect(MyServices(store: store).selected.isEmpty)
    }

    @Test("clearing removes the file, not just the value in memory")
    func clearRemovesTheFile() {
        let store = InMemoryOfflineStore()
        let subject = MyServices(store: store)
        subject.save([5])

        subject.clear()

        #expect(subject.selected.isEmpty)
        // And a fresh instance agrees, which is the part that matters on a
        // shared device: the next user must not inherit this.
        #expect(MyServices(store: store).selected.isEmpty)
    }

    @Test("saving an empty set is a selection, not a clear")
    func emptySelectionIsStored() {
        // Un-ticking the last service writes [], and reading it back must stay
        // empty rather than falling through to "no file, so no opinion".
        let store = InMemoryOfflineStore()
        MyServices(store: store).save([1])
        MyServices(store: store).save([])

        #expect(MyServices(store: store).selected.isEmpty)
        #expect(store.read("my-services.json") == Data("[]".utf8))
    }

    @Test("connections are not offered as services, so Plex is not listed twice")
    func pickableDropsConnections() {
        func service(_ id: Int64, _ slug: String, _ name: String) -> StreamingServiceResponse {
            StreamingServiceResponse(id: id, name: name, slug: slug, supportsSync: false)
        }
        let all = [
            service(1, "netflix", "Netflix"),
            service(2, "plex", "Plex"),
            service(3, "plex-account", "Plex"),
            service(4, "jellyfin", "Jellyfin"),
            service(5, "emby", "Emby"),
            service(6, "trakt", "Trakt"),
            service(7, "apple-tv-plus", "Apple TV Plus"),
        ]

        // In the server's order, which is most popular first (#537).
        #expect(MyServices.pickable(all).map(\.name) == ["Netflix", "Apple TV Plus"])
    }

    private func named(_ names: [String]) -> [StreamingServiceResponse] {
        names.enumerated().map { index, name in
            StreamingServiceResponse(
                id: Int64(index + 1), name: name, slug: name.lowercased(), supportsSync: false)
        }
    }

    @Test("the most popular services head a long list, and a short list has no head")
    func popularOnlyForLongLists() {
        let long = named((1...30).map { "Service \($0)" })
        let short = named((1...20).map { "Service \($0)" })

        #expect(MyServices.popular(long).map(\.name) == (1...10).map { "Service \($0)" })
        #expect(MyServices.popular(short).isEmpty)
    }

    @Test("all services go A to Z the way a person reads them, numbers in order")
    func alphabeticalIsByName() {
        let services = named(["Netflix", "arte", "Disney Plus", "Channel 10", "Channel 4"])

        #expect(MyServices.alphabetical(services).map(\.name)
            == ["arte", "Channel 4", "Channel 10", "Disney Plus", "Netflix"])
    }

    @Test("search ignores case and accents, and an empty search keeps everything")
    func searchMatchesLoosely() {
        let services = named(["Disney Plus", "Canal+ Séries", "ARD Mediathek", "Netflix"])

        #expect(MyServices.matching(services, "disney").map(\.name) == ["Disney Plus"])
        #expect(MyServices.matching(services, "series").map(\.name) == ["Canal+ Séries"])
        #expect(MyServices.matching(services, "  ard ").map(\.name) == ["ARD Mediathek"])
        #expect(MyServices.matching(services, " ").count == 4)
    }

    @Test("plus and + are the same to search, as TMDB writes both")
    func searchReadsPlusAsPlus() {
        let services = named(["Disney Plus", "AMC+", "Netflix"])

        #expect(MyServices.matching(services, "disney+").map(\.name) == ["Disney Plus"])
        #expect(MyServices.matching(services, "amc plus").map(\.name) == ["AMC+"])
    }

    @Test("a chosen service the country's list lacks is still shown, once")
    func chosenServicesStayVisible() {
        let listed = named(["Netflix", "Disney Plus"])
        let channel = StreamingServiceResponse(id: 40, name: "Shudder Amazon Channel", slug: "shudder-amazon-channel", supportsSync: false)
        let every = listed + [channel]

        let shown = MyServices.withChosen(listed, chosen: [1, 40], every: every)

        #expect(shown.map(\.id) == [1, 2, 40])
        #expect(MyServices.withChosen(listed, chosen: [1], every: every).map(\.id) == [1, 2])
    }
}

import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// Marks on the title screen, on Up Next and in the Library around the
/// moment they are made (#413, #414): on screen with the tap, kept while they
/// wait for a connection, and taken back with a word when the server refuses.
@MainActor
@Suite(.timeLimit(.minutes(1)))
struct MarksAtOnceTests {

    private let server = StubServer()
    private let queue = MutationQueue(store: InMemoryOfflineStore())
    private let client: WatchGuruClient
    private let offline: OfflineClient
    private let undo = UndoCenter()
    private let feed: WidgetFeedStore

    init() {
        let folder = FileManager.default.temporaryDirectory.appending(path: "marks-tests-\(UUID().uuidString)")
        feed = WidgetFeedStore(directory: folder)
        client = WatchGuruClient(
            baseURL: server.baseURL,
            tokens: InMemoryTokenStore(tokens: Tokens(
                accessToken: "access", refreshToken: "refresh", expiresIn: 900)),
            requests: StubRequests())
        offline = OfflineClient(
            client: client,
            cache: SnapshotCache(store: InMemoryOfflineStore()),
            queue: queue,
            feed: feed,
            comingUpFeed: ComingUpFeedStore(directory: folder),
            artwork: WidgetArtwork(directory: folder.appending(path: "art")))
    }

    /// The title screen, loaded.
    private func screen(_ series: SeriesOnServer) async -> TitleDetailModel {
        server.answers { series.answer($0) }
        let model = TitleDetailModel(client: client, offline: offline, titleId: SeriesOnServer.titleId)
        model.undo = undo
        await model.load()
        return model
    }

    private func row(_ id: Int64, on model: TitleDetailModel) throws -> EpisodeResponse {
        try #require(model.episode(id: id))
    }

    // MARK: The title screen

    @Test("a tick shows before the server has answered")
    func tickAtOnce() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        let gate = Gate()
        server.answers { request in
            if request.method != "GET" { await gate.pass() }
            return series.answer(request)
        }

        let episode = try row(102, on: model)
        let tick = Task { await model.toggleEpisode(episode) }
        await gate.reached()
        #expect(model.seasons.ticked == [101, 102])
        #expect(model.progress?.watchedEpisodes == 2)
        #expect(model.progress?.nextEpisodeId == 103)
        #expect(series.watched == [101])

        gate.open()
        await tick.value
        await model.settled()
        #expect(series.watched == [101, 102])
        #expect(model.seasons.ticked == [101, 102])
        #expect(undo.current?.isError == false)
    }

    @Test("ticks made in a row all count, and are read back once")
    func ticksInARow() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        let gate = Gate()
        server.answers { request in
            if request.method != "GET" { await gate.pass() }
            return series.answer(request)
        }
        let before = server.requests.count

        let first = try row(102, on: model)
        let one = Task { await model.toggleEpisode(first) }
        await gate.reached()
        let second = try row(103, on: model)
        let two = Task { await model.toggleEpisode(second) }
        while await offline.waitingForTurn() == 0 { try await Task.sleep(for: .milliseconds(5)) }
        #expect(model.seasons.ticked == [101, 102, 103])

        gate.open()
        await one.value
        await two.value
        await model.settled()
        #expect(model.seasons.ticked == [101, 102, 103])
        let lines = server.requests.dropFirst(before).map(\.line)
        #expect(lines.prefix(2) == [StubServer.Path.mark, StubServer.Path.mark])
        #expect(lines.filter { $0 == SeriesOnServer.Path.seasons }.count == 1)
    }

    @Test("a list asked for before a tick does not take the tick away")
    func olderListLandsLater() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        let gate = Gate()
        let held = Once()
        server.answers { request in
            let answer = series.answer(request)
            if request.line == SeriesOnServer.Path.seasons, held.first() { await gate.pass() }
            return answer
        }
        let reload = Task { await model.load() }
        await gate.reached()

        let episode = try row(102, on: model)
        await model.toggleEpisode(episode)
        gate.open()
        await reload.value
        await model.settled()
        #expect(model.seasons.ticked == [101, 102])
    }

    @Test("changes made offline show, and a reload that fails leaves them")
    func offlineStays() async throws {
        let model = await screen(SeriesOnServer())
        server.answers { _ in .unreachable }

        let episode = try row(102, on: model)
        await model.toggleEpisode(episode)
        await model.setStatus(itemId: SeriesOnServer.itemId, status: .onHold)
        #expect(queue.pending().count == 2)
        await model.load()

        #expect(model.seasons.ticked == [101, 102])
        #expect(model.state.value?.library?.status == .onHold)
        #expect(model.progress?.watchedEpisodes == 2)
        #expect(undo.current?.isError == false)
    }

    @Test("a screen opened while a mark waits shows the mark")
    func waitingMarkOnOpening() async {
        queue.enqueue {
            .markEpisodeWatched(
                id: $0, episodeId: 102, titleId: SeriesOnServer.titleId, watchedAt: .now, clientRef: "r")
        }
        let series = SeriesOnServer()
        let model = await screen(series)
        #expect(series.watched == [101])
        #expect(model.seasons.ticked == [101, 102])
        #expect(model.progress?.nextEpisodeId == 103)
    }

    @Test("a refused tick goes back and says so, and Retry makes it again")
    func refusedTick() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        server.answers { $0.line == StubServer.Path.mark ? .status(422) : series.answer($0) }

        let episode = try row(102, on: model)
        await model.toggleEpisode(episode)
        await model.settled()
        #expect(model.seasons.ticked == [101])
        #expect(model.progress?.nextEpisodeId == 102)
        #expect(model.catchUpOffer == nil)
        let offer = try #require(undo.current)
        #expect(offer.isError)
        #expect(offer.message == UndoMessages.refused("S01E02"))

        server.answers { series.answer($0) }
        let retry = try #require(offer.retry)
        await retry()
        await model.settled()
        #expect(model.seasons.ticked == [101, 102])
    }

    @Test("a refused tick leaves the ones made after it, and stays on screen")
    func refusedAmongOthers() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        server.answers { SeriesOnServer.marked($0) == 102 ? .status(422) : series.answer($0) }

        let first = try row(102, on: model)
        let second = try row(103, on: model)
        await model.toggleEpisode(first)
        await model.toggleEpisode(second)
        await model.settled()
        #expect(model.seasons.ticked == [101, 103])
        // The undo of the second does not take the word about the first away.
        #expect(undo.current?.message == UndoMessages.refused("S01E02"))
        #expect(undo.current?.retry != nil)
    }

    @Test("Retry works after the screen has been left")
    func retryAfterLeaving() async throws {
        let series = SeriesOnServer()
        var model: TitleDetailModel? = await screen(series)
        server.answers { $0.line == StubServer.Path.mark ? .status(422) : series.answer($0) }
        let episode = try row(102, on: #require(model))
        await model?.toggleEpisode(episode)
        await model?.settled()
        model = nil

        server.answers { series.answer($0) }
        let retry = try #require(undo.current?.retry)
        await retry()
        #expect(series.watched == [101, 102])
    }

    @Test("Retry does not go over what was chosen instead")
    func retryAfterAnotherChoice() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        server.answers { $0.line == SeriesOnServer.Path.update ? .status(422) : series.answer($0) }
        await model.setStatus(itemId: SeriesOnServer.itemId, status: .dropped)
        let retry = try #require(undo.current?.retry)

        server.answers { series.answer($0) }
        await model.setStatus(itemId: SeriesOnServer.itemId, status: .onHold)
        await retry()
        await model.settled()
        #expect(model.state.value?.library?.status == .onHold)
    }

    @Test("several refusals are told as one, and Retry makes them all again")
    func severalRefusals() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        server.answers { $0.line == StubServer.Path.mark ? .status(422) : series.answer($0) }
        let first = try row(102, on: model)
        let second = try row(103, on: model)
        await model.toggleEpisode(first)
        await model.toggleEpisode(second)
        await model.settled()
        let offer = try #require(undo.current)
        #expect(offer.message == UndoMessages.refused(nil))

        server.answers { series.answer($0) }
        undo.hide(offer.id)
        let retry = try #require(offer.retry)
        await retry()
        await model.settled()
        #expect(model.seasons.ticked == [101, 102, 103])
    }

    @Test("a refusal that arrives after the screen was left names the title")
    func refusedAfterLeaving() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        let name = try #require(model.state.value?.primaryTitle)
        server.answers { $0.method != "GET" ? .status(422) : series.answer($0) }
        model.inFront = false

        await model.toggleEpisode(try row(102, on: model))
        await model.settled()
        let first = try #require(undo.current)
        #expect(first.message == UndoMessages.refused("S01E02", of: name))
        #expect(first.message.contains(name))

        undo.hide(first.id)
        await model.removeFromLibrary(itemId: SeriesOnServer.itemId)
        #expect(undo.current?.message == UndoMessages.refused(nil, of: name))
    }

    @Test("two refusals about one title become one that names it, about two titles one that names neither")
    func refusalsMerged() {
        undo.refused("S01E01", of: "Severance") {}
        undo.refused("S01E02", of: "Severance") {}
        #expect(undo.current?.message == UndoMessages.refused(nil, of: "Severance"))
        undo.refused("S01E02", of: "Dark") {}
        #expect(undo.current?.message == UndoMessages.refused(nil))
    }

    @Test("notes wait for their turn behind a refusal")
    func notesAfterRefusal() throws {
        undo.refused("S01E02") {}
        let refusal = try #require(undo.current)
        undo.notify("Recommended to 3 people")
        undo.notify("Recommended to 1 person")
        #expect(undo.current == refusal)
        undo.hide(refusal.id)
        let first = try #require(undo.current)
        #expect(first.message == "Recommended to 3 people")
        undo.hide(first.id)
        #expect(undo.current?.message == "Recommended to 1 person")
    }

    @Test("an undo that failed leaves the refusal and its Retry on screen")
    func failedUndoAfterRefusal() async throws {
        undo.offer("Marked S1 E1 watched") { false }
        let mark = try #require(undo.current)
        undo.refused("S01E02") {}
        let refusal = try #require(undo.current)
        let told = Gate()
        undo.onUndone = { told.open() }

        undo.perform(mark.id)
        await told.pass()
        await Task.yield()
        #expect(undo.current == refusal)
        undo.hide(refusal.id)
        let note = try #require(undo.current)
        #expect(note.isError)
        #expect(note.retry == nil)
    }

    @Test("Retry of the big button marks nothing when the server took it after all")
    func retryOfWhatArrived() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        // Filed, and answered with an error.
        server.answers { request in
            let answer = series.answer(request)
            return request.line == StubServer.Path.mark ? .status(500) : answer
        }
        await model.markNextEpisodeWatched()
        await model.settled()
        let offer = try #require(undo.current)
        #expect(offer.message == UndoMessages.refused("S01E02"))
        #expect(model.progress?.nextEpisodeId == 103)

        server.answers { series.answer($0) }
        let retry = try #require(offer.retry)
        await retry()
        await model.settled()
        #expect(series.watched == [101, 102])
    }

    @Test("what could not be read is read when the connection is back")
    func madeUpFor() async throws {
        // A film: a series would ask for notifications next.
        let series = SeriesOnServer(watched: [], status: nil, type: .movie)
        let model = await screen(series)
        server.answers { $0.line == SeriesOnServer.Path.title ? .status(503) : series.answer($0) }
        let title = try #require(model.state.value)
        await model.addToLibrary(title)
        await model.settled()
        #expect(model.adding == .sending)

        server.answers { series.answer($0) }
        await model.makeUpForReads()
        #expect(model.adding == .no)
        #expect(model.state.value?.library?.status == .watchlist)

        // And nothing more once it has been read.
        let before = server.requests.count
        await model.makeUpForReads()
        #expect(server.requests.count == before)
    }

    @Test("a title opened while the queue adds it gets its entry")
    func addedWhileOpening() async throws {
        let series = SeriesOnServer(watched: [], status: nil, type: .movie)
        queue.enqueue {
            .addToLibrary(
                id: $0, providerId: SeriesOnServer.providerId,
                titleType: TitleResponse.TitleType.movie.rawValue, status: nil, forceStatus: nil)
        }
        let gate = Gate()
        let held = Once()
        server.answers { request in
            // The answer is made before the add arrives and lands after it.
            let answer = series.answer(request)
            if request.line == SeriesOnServer.Path.title, held.first() { await gate.pass() }
            return answer
        }
        let model = TitleDetailModel(client: client, offline: offline, titleId: SeriesOnServer.titleId)
        let opening = Task { await model.load() }
        await gate.reached()
        await offline.sync()
        #expect(queue.pending().isEmpty)
        gate.open()
        await opening.value
        await model.settled()
        #expect(model.adding == .no)
        #expect(model.state.value?.library?.status == .watchlist)
    }

    @Test("the screens behind are told once about a run of ticks")
    func toldOnce() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        var told = 0
        model.onChanged = { told += 1 }
        let gate = Gate()
        server.answers { request in
            if request.method != "GET" { await gate.pass() }
            return series.answer(request)
        }
        let first = try row(102, on: model)
        let second = try row(103, on: model)
        let one = Task { await model.toggleEpisode(first) }
        await gate.reached()
        let two = Task { await model.toggleEpisode(second) }
        while await offline.waitingForTurn() == 0 { try await Task.sleep(for: .milliseconds(5)) }
        gate.open()
        await one.value
        await two.value
        #expect(told == 1)
    }

    @Test("a refused removal puts the entry back")
    func refusedRemoval() async {
        let series = SeriesOnServer()
        let model = await screen(series)
        server.answers { $0.line == SeriesOnServer.Path.remove ? .status(422) : series.answer($0) }

        await model.removeFromLibrary(itemId: SeriesOnServer.itemId)
        #expect(model.state.value?.library?.status == .watching)
        #expect(undo.current?.isError == true)
    }

    @Test("the first mark says that it put the series in the library, once")
    func firstMarkAdds() async throws {
        let series = SeriesOnServer(watched: [], status: nil)
        let model = await screen(series)
        let name = "Severance"

        await model.toggleEpisode(try row(101, on: model))
        await model.settled()
        #expect(model.state.value?.library?.status == .watching)
        #expect(undo.current?.message == UndoMessages.adding(UndoMessages.marked("S01E01", of: name)))

        // The next banner comes before that one could be read.
        await model.toggleEpisode(try row(102, on: model))
        await model.settled()
        #expect(undo.current?.message == UndoMessages.adding(UndoMessages.marked("S01E02", of: name)))

        undo.hide(try #require(undo.current).id)
        await model.toggleEpisode(try row(103, on: model))
        await model.settled()
        #expect(undo.current?.message == UndoMessages.marked("S01E03", of: name))
    }

    @Test("so do the big button, a season and all up to here")
    func firstMarksAdd() async throws {
        let name = "Severance"
        let button = await screen(SeriesOnServer(watched: [], status: nil))
        await button.markNextEpisodeWatched()
        #expect(undo.current?.message == UndoMessages.adding(UndoMessages.marked("S01E01", of: name)))

        let whole = await screen(SeriesOnServer(watched: [], status: nil))
        let season = try #require(whole.seasons?.seasons.first { $0.seasonNumber == 1 })
        await whole.markSeason(season)
        #expect(undo.current?.message == UndoMessages.adding(UndoMessages.marked(count: 3, of: name)))

        let upTo = await screen(SeriesOnServer(watched: [], status: nil))
        await upTo.markUpTo(try row(102, on: upTo))
        #expect(undo.current?.message == UndoMessages.adding(UndoMessages.marked(count: 2, of: name)))
    }

    @Test("a first mark that waits for a connection says nothing of the library")
    func firstMarkOffline() async throws {
        let model = await screen(SeriesOnServer(watched: [], status: nil))
        server.answers { _ in .unreachable }
        await model.toggleEpisode(try row(101, on: model))
        #expect(undo.current?.message == UndoMessages.marked("S01E01", of: "Severance"))
    }

    @Test("VoiceOver hears one full stop before the undo")
    func spokenUndo() {
        #expect(UndoMessages.undoable("Marked. Added.") == UndoMessages.undoable("Marked. Added"))
    }

    @Test("a title added offline says that it waits")
    func addedOffline() async throws {
        // A film: a series would ask for notifications next.
        let model = await screen(SeriesOnServer(watched: [], status: nil, type: .movie))
        server.answers { _ in .unreachable }
        let title = try #require(model.state.value)
        await model.addToLibrary(title)
        #expect(model.adding == .waiting)
        #expect(model.state.value?.library == nil)
    }

    @Test("the big button moves on with the tap, and a second tap does not log another")
    func bigButton() async {
        let series = SeriesOnServer()
        let model = await screen(series)
        let gate = Gate()
        server.answers { request in
            if request.line == StubServer.Path.mark { await gate.pass() }
            return series.answer(request)
        }
        let mark = Task { await model.markNextEpisodeWatched() }
        await gate.reached()
        #expect(model.isMarking)
        #expect(model.progress?.nextEpisodeCode == "S01E03")
        await model.markNextEpisodeWatched()

        gate.open()
        await mark.value
        await model.settled()
        #expect(server.changes == [StubServer.Path.mark])
        #expect(!model.isMarking)
        #expect(model.loggedEpisode?.episodeId == 102)
        #expect(model.loggedEpisode?.next?.code == "S01E03")
    }

    @Test func theSheetSaysWhenAnEpisodeWasTheLastOfItsSeason() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        server.answers { series.answer($0) }

        await model.markNextEpisodeWatched()
        await model.settled()
        #expect(model.loggedEpisode?.milestone == nil)

        await model.markNextEpisodeWatched()
        await model.settled()
        #expect(model.loggedEpisode?.milestone == Milestone(kind: .season(1)))

        await model.markNextEpisodeWatched()
        await model.settled()
        #expect(model.loggedEpisode?.milestone == nil)
    }

    // MARK: What the log sheet holds when it closes (#439)

    private nonisolated static let review = "PUT /api/v1/me/watch-events/episodes/102/review"

    /// Marks the next episode, types a note and closes the sheet, as the
    /// screen does. `answer` is what the server says to the note.
    private func closeWithANote(on model: TitleDetailModel, _ series: SeriesOnServer, answer: StubServer.Answer) async throws {
        await model.markNextEpisodeWatched()
        await model.settled()
        server.answers { $0.line == Self.review ? answer : series.answer($0) }
        model.loggedEpisode?.review.rating = 8
        model.loggedEpisode?.review.note = " Loved it "
        let closing = try #require(model.loggedEpisode)
        model.loggedEpisode = nil
        model.saveReview(closing)
        while !model.reviewsSent { try await Task.sleep(for: .milliseconds(5)) }
    }

    @Test("a note on a sheet closed without a connection is sent later")
    func noteKept() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        try await closeWithANote(on: model, series, answer: .unreachable)
        #expect(queue.pending() == [
            .reviewEpisode(id: 1, episodeId: 102, rating: 8, mood: nil, note: "Loved it"),
        ])
        #expect(undo.current?.isError != true)

        server.answers { $0.line == Self.review ? StubServer.usual($0) : series.answer($0) }
        let before = server.requests.count
        await offline.sync()
        #expect(queue.pending().isEmpty)
        let sent = try #require(server.requests.dropFirst(before).first { $0.line == Self.review })
        let fields = try #require(try JSONSerialization.jsonObject(with: sent.body) as? [String: Any])
        #expect((fields["rating"] as? NSNumber)?.intValue == 8)
        #expect(fields["note"] as? String == "Loved it")
    }

    @Test("a note is kept although the sheet's own request never ends")
    func noteBehindAStalledRating() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        await model.markNextEpisodeWatched()
        await model.settled()
        let gate = Gate()
        let stalls = Once()
        server.answers { request in
            guard request.line == Self.review else { return series.answer(request) }
            if stalls.first() { await gate.pass() }
            return .unreachable
        }
        model.loggedEpisode?.review.rating = 8
        model.saveReview(try #require(model.loggedEpisode))
        await gate.reached()

        model.loggedEpisode?.review.note = "Loved it"
        let closing = try #require(model.loggedEpisode)
        model.loggedEpisode = nil
        model.saveReview(closing)
        while !model.reviewsSent { try await Task.sleep(for: .milliseconds(5)) }
        gate.open()

        #expect(queue.pending() == [
            .reviewEpisode(id: 1, episodeId: 102, rating: 8, mood: nil, note: "Loved it"),
        ])
    }

    @Test("a refused note says so, and Retry sends it again")
    func noteRefused() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        try await closeWithANote(on: model, series, answer: .status(422))
        #expect(queue.pending().isEmpty)
        let offer = try #require(undo.current)
        #expect(offer.isError)

        let before = server.changes.count
        undo.retryFromBanner(offer)
        while server.changes.count == before { try await Task.sleep(for: .milliseconds(5)) }
        #expect(server.changes.last == Self.review)
    }

    @Test("a note on a viewing that is gone is nothing to report")
    func noteWithoutAViewing() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        try await closeWithANote(on: model, series, answer: .status(404))
        #expect(queue.pending().isEmpty)
        #expect(undo.current?.isError != true)
    }

    // MARK: Many at once, and back (#415)

    /// Uses the Undo on screen, and waits until everything is quiet again.
    private func takeBack(on model: TitleDetailModel, until done: () -> Bool) async throws {
        undo.undoFromBanner(try #require(undo.current).id)
        while !done() { try await Task.sleep(for: .milliseconds(5)) }
        await model.settled()
    }

    @Test("Watched on a series can be undone, episodes and status")
    func undoWatched() async throws {
        let series = SeriesOnServer(watched: [101, 103])
        let model = await screen(series)
        #expect(model.episodesLeft == 3)

        await model.setStatus(itemId: SeriesOnServer.itemId, status: .completed)
        await model.settled()
        #expect(series.watched == [101, 102, 103, 201, 202])
        #expect(undo.current?.undoable == true)
        let before = server.changes.count

        try await takeBack(on: model) { server.changes.count == before + 4 }
        #expect(Array(server.changes.dropFirst(before)) == [
            StubServer.Path.unmark(202), StubServer.Path.unmark(201), StubServer.Path.unmark(102),
            SeriesOnServer.Path.update,
        ])
        #expect(series.watched == [101, 103])
        #expect(model.seasons.ticked == [101, 103])
        #expect(model.state.value?.library?.status == .watching)
    }

    @Test("the undo leaves a status chosen since")
    func undoAfterAnotherChoice() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        await model.setStatus(itemId: SeriesOnServer.itemId, status: .completed)
        await model.setStatus(itemId: SeriesOnServer.itemId, status: .onHold)
        await model.settled()
        let before = server.changes.count

        try await takeBack(on: model) { series.watched == [101] }
        #expect(server.changes.count == before + 4)
        #expect(model.state.value?.library?.status == .onHold)
    }

    @Test("undoing Watched on a series that was Watched does not tick it all again")
    func undoOnWatched() async throws {
        let series = SeriesOnServer(watched: [101, 102, 103, 201], status: .completed)
        let model = await screen(series)
        await model.setStatus(itemId: SeriesOnServer.itemId, status: .completed)
        await model.settled()

        try await takeBack(on: model) { series.watched == [101, 102, 103, 201] }
        #expect(series.watched == [101, 102, 103, 201])
        #expect(server.changes.last == StubServer.Path.unmark(202))
    }

    /// Watched by mistake and taken back, with the server busy on the first
    /// of it. What is tapped meanwhile comes after all of it.
    private func whileTakenBack(
        _ series: SeriesOnServer, _ tap: @escaping @MainActor (TitleDetailModel) async -> Void
    ) async throws -> TitleDetailModel {
        let model = await screen(series)
        await model.setStatus(itemId: SeriesOnServer.itemId, status: .completed)
        await model.settled()
        let before = server.changes.count
        let gate = Gate()
        server.answers { request in
            if request.method != "GET" { await gate.pass() }
            return series.answer(request)
        }
        undo.undoFromBanner(try #require(undo.current).id)
        await gate.reached()
        let tapped = Task { await tap(model) }
        while await offline.waitingForTurn() == 0 { try await Task.sleep(for: .milliseconds(5)) }
        gate.open()
        await tapped.value
        await model.settled()
        #expect(Array(server.changes.dropFirst(before).prefix(5)) == [
            StubServer.Path.unmark(202), StubServer.Path.unmark(201), StubServer.Path.unmark(103),
            StubServer.Path.unmark(102), SeriesOnServer.Path.update,
        ])
        return model
    }

    @Test("an episode ticked while the undo is on its way stays ticked")
    func tickDuringUndo() async throws {
        let series = SeriesOnServer()
        let model = try await whileTakenBack(series) { model in
            guard let episode = model.episode(id: 102) else { return }
            await model.toggleEpisode(episode)
        }
        #expect(series.watched == [101, 102])
        #expect(model.seasons.ticked == [101, 102])
    }

    @Test("a status chosen while the undo is on its way holds")
    func statusDuringUndo() async throws {
        let series = SeriesOnServer()
        let model = try await whileTakenBack(series) { model in
            await model.setStatus(itemId: SeriesOnServer.itemId, status: .onHold)
        }
        #expect(series.watched == [101])
        #expect(series.status == .onHold)
        #expect(model.state.value?.library?.status == .onHold)
    }

    @Test("an undo puts On hold back after an episode, a season and all up to here")
    func undoPutsOnHoldBack() async throws {
        let series = SeriesOnServer(status: .onHold)
        let model = await screen(series)

        await model.toggleEpisode(try row(102, on: model))
        await model.settled()
        #expect(series.status == .watching)
        try await takeBack(on: model) { series.status == .onHold }
        #expect(series.watched == [101])
        #expect(model.state.value?.library?.status == .onHold)

        let season = try #require(model.seasons?.seasons.first { $0.seasonNumber == 1 })
        await model.markSeason(season)
        await model.settled()
        #expect(series.status == .watching)
        try await takeBack(on: model) { series.status == .onHold }
        #expect(series.watched == [101])

        await model.markUpTo(try row(201, on: model))
        await model.settled()
        #expect(series.watched == [101, 102, 103, 201])
        try await takeBack(on: model) { series.status == .onHold }
        #expect(series.watched == [101])
        #expect(model.state.value?.library?.status == .onHold)
    }

    @Test("an undo does not put On hold back for a series taken up again before")
    func undoAfterTakingUp() async throws {
        let series = SeriesOnServer(status: .onHold)
        let model = await screen(series)
        // Quickly, before anything was read again.
        let (one, two) = (try row(102, on: model), try row(103, on: model))
        async let first: Void = model.toggleEpisode(one)
        async let second: Void = model.toggleEpisode(two)
        _ = await (first, second)
        await model.settled()

        try await takeBack(on: model) { series.watched.count == 2 }
        #expect(series.status == .watching)
        #expect(model.state.value?.library?.status == .watching)
    }

    @Test("an undo does not go over a status chosen on another screen")
    func undoAfterAnotherScreen() async throws {
        let series = SeriesOnServer()
        let model = await screen(series)
        await model.toggleEpisode(try row(102, on: model))
        await model.settled()
        _ = await offline.updateLibraryItem(
            itemId: SeriesOnServer.itemId, UpdateWatchlistItem(status: .dropped))

        try await takeBack(on: model) { series.watched == [101] }
        #expect(series.status == .dropped)
    }

    @Test("an undo of the next episode closes its sheet")
    func undoClosesSheet() async throws {
        let series = SeriesOnServer(status: .onHold)
        let model = await screen(series)
        await model.markNextEpisodeWatched()
        await model.settled()
        #expect(model.loggedEpisode?.episodeId == 102)

        // The sheet closes last, once the answer is back.
        try await takeBack(on: model) { model.loggedEpisode == nil }
        #expect(series.status == .onHold)
        #expect(series.watched == [101])
    }

    @Test("how many episodes are left is not guessed before they are read")
    func episodesLeftUnknown() async {
        let series = SeriesOnServer()
        let model = await screen(series)
        #expect(model.episodesLeft == 4)

        server.answers { request in
            [SeriesOnServer.Path.seasons, SeriesOnServer.Path.progress].contains(request.line)
                ? .status(500) : series.answer(request)
        }
        let unread = TitleDetailModel(client: client, offline: offline, titleId: SeriesOnServer.titleId)
        await unread.load()
        #expect(unread.state.value != nil)
        #expect(unread.episodesLeft == nil)
    }

    @Test("a status that ticks nothing offers no undo")
    func noUndoForNothing() async {
        let model = await screen(SeriesOnServer())
        await model.setStatus(itemId: SeriesOnServer.itemId, status: .dropped)
        #expect(undo.current == nil)
    }

    @Test("a season marked unwatched goes at once and stays gone")
    func seasonUnwatched() async throws {
        let series = SeriesOnServer(watched: [101, 102, 103])
        let model = await screen(series)
        let gate = Gate()
        server.answers { request in
            if request.method != "GET" { await gate.pass() }
            return series.answer(request)
        }
        let season = try #require(model.seasons?.seasons.first { $0.seasonNumber == 1 })
        let unmark = Task { await model.unmarkSeason(season) }
        await gate.reached()
        #expect(model.seasons.ticked == [])
        #expect(model.progress?.nextEpisodeId == 101)

        gate.open()
        await unmark.value
        await model.settled()
        #expect(series.watched == [])
        #expect(model.seasons.ticked == [])
        // Asked before instead: the viewings are gone for good.
        #expect(undo.current == nil)
    }

    @Test("a season unwatched only in part says so, and Retry does the rest")
    func seasonUnwatchedInPart() async throws {
        let series = SeriesOnServer(watched: [101, 102, 103])
        let model = await screen(series)
        server.answers { $0.line == StubServer.Path.unmark(102) ? .status(422) : series.answer($0) }
        let season = try #require(model.seasons?.seasons.first { $0.seasonNumber == 1 })
        await model.unmarkSeason(season)
        await model.settled()
        #expect(model.seasons.ticked == [101, 102])

        server.answers { series.answer($0) }
        let refused = try #require(undo.current)
        #expect(refused.isError)
        undo.hide(refused.id)
        await refused.retry?()
        await model.settled()
        #expect(series.watched == [])
        #expect(model.seasons.ticked == [])
    }

    // MARK: Up Next

    private nonisolated static func card(_ episode: Int64) -> UpNextResponse {
        UpNextResponse(
            airedEpisodes: 10, nextEpisodeCode: "S01E0\(episode)", nextEpisodeId: episode,
            primaryTitle: "Severance", titleId: 9, watchedEpisodes: Int(episode) - 1)
    }

    @Test("the widget is told what follows, and goes on with it")
    func widgetGoesOn() async throws {
        server.answers {
            guard $0.line == StubServer.Path.upNext else { return StubServer.usual($0) }
            var card = Self.card(2)
            card.following = [UpNextFollowing(code: "S01E03", episodeId: 3, name: "In Perpetuity")]
            return .json([card])
        }
        _ = try await offline.upNext()

        _ = await offline.markEpisodeWatched(episodeId: 2, titleId: 9, source: .details)

        let row = feed.read()?.entries.first
        #expect(row?.episodeId == 3)
        #expect(row?.episodeCode == "S01E03")
        #expect(row?.episodeName == "In Perpetuity")
        #expect(row?.watchedEpisodes == 2)
    }

    @Test("a card stays marked until the next episode is there")
    func cardStaysMarked() async {
        server.answers { $0.line == StubServer.Path.upNext ? .json([Self.card(2)]) : StubServer.usual($0) }
        let home = HomeModel(client: client, offline: offline)
        await home.load()

        let gate = Gate()
        server.answers { request in
            guard request.line == StubServer.Path.upNext else { return StubServer.usual(request) }
            await gate.pass()
            return .json([Self.card(3)])
        }
        let mark = Task { await home.markWatched(Self.card(2)) }
        // Marked on the server, and the new list on its way.
        await gate.reached()
        #expect(home.marking == [2])
        #expect(home.state.value?.first?.nextEpisodeId == 2)

        // A second load takes over from the first: still marked.
        let another = Task { await home.load() }
        await gate.reached(2)
        #expect(home.marking == [2])

        gate.open()
        await mark.value
        await another.value
        #expect(home.marking.isEmpty)
        #expect(home.state.value?.first?.nextEpisodeId == 3)
    }

    // MARK: The end of a series (#430)

    /// Up Next with one card, marked; `aired` is how many episodes there are.
    private func markedCard(aired: Int) async -> HomeModel {
        var card = Self.card(2)
        card.airedEpisodes = aired
        let shown = card
        server.answers { $0.line == StubServer.Path.upNext ? .json([shown]) : StubServer.usual($0) }
        let home = HomeModel(client: client, offline: offline)
        home.undo = undo
        await home.load()
        await home.markWatched(shown)
        return home
    }

    @Test("a series watched to its end is a happy moment once the Undo has gone")
    func finishedAndKept() async throws {
        let home = await markedCard(aired: 2)
        #expect(home.seriesFinished == 0)
        // The card leaves, and the message says why (#482).
        #expect(undo.current?.message == UndoMessages.caughtUp(
            Self.card(2).nextEpisodeCode, of: Self.card(2).primaryTitle))
        undo.hide(try #require(undo.current).id)
        #expect(home.seriesFinished == 1)
    }

    @Test("not when it was undone, nor in the middle of a series")
    func notFinished() async throws {
        let undone = await markedCard(aired: 2)
        undo.undoFromBanner(try #require(undo.current).id)
        #expect(undone.seriesFinished == 0)

        let middle = await markedCard(aired: 10)
        #expect(undo.current?.message == UndoMessages.marked(
            Self.card(2).nextEpisodeCode, of: Self.card(2).primaryTitle))
        undo.hide(try #require(undo.current).id)
        #expect(middle.seriesFinished == 0)
    }

    // MARK: A film rated high (#430)

    @Test("a film rated high is a happy moment, once")
    func filmRatedHigh() async throws {
        let model = await screen(SeriesOnServer(type: .movie))
        await model.setRating(itemId: SeriesOnServer.itemId, rating: 8)
        let moment = try #require(model.filmRatedHigh)
        model.filmRatedHighSeen(moment)
        #expect(model.filmRatedHigh == nil)
    }

    @Test("not when it was corrected before the answer, nor while it waits for a connection")
    func filmRatedHighNoMore() async throws {
        let film = SeriesOnServer(type: .movie)
        let model = await screen(film)
        let gate = Gate()
        server.answers { request in
            if request.method != "GET" { await gate.pass() }
            return film.answer(request)
        }
        let high = Task { await model.setRating(itemId: SeriesOnServer.itemId, rating: 8) }
        await gate.reached()
        let low = Task { await model.setRating(itemId: SeriesOnServer.itemId, rating: 4) }
        while await offline.waitingForTurn() == 0 { try await Task.sleep(for: .milliseconds(5)) }
        gate.open()
        await high.value
        await low.value
        #expect(model.filmRatedHigh == nil)

        server.answers { _ in .unreachable }
        await model.setRating(itemId: SeriesOnServer.itemId, rating: 10)
        #expect(model.filmRatedHigh == nil)
    }

    @Test("a refused mark on Up Next says so")
    func refusedCard() async {
        server.answers {
            switch $0.line {
            case StubServer.Path.upNext: .json([Self.card(2)])
            case StubServer.Path.mark: .status(422)
            default: StubServer.usual($0)
            }
        }
        let home = HomeModel(client: client, offline: offline)
        home.undo = undo
        await home.load()
        await home.markWatched(Self.card(2))
        #expect(home.marking.isEmpty)
        #expect(undo.current?.message == UndoMessages.refused("S01E02", of: "Severance"))
        #expect(home.state.value?.first?.nextEpisodeId == 2)
    }

    @Test("a mark the server took leaves Up Next, also when the reload fails")
    func markedButNotReloaded() async {
        server.answers { $0.line == StubServer.Path.upNext ? .json([Self.card(2)]) : StubServer.usual($0) }
        let home = HomeModel(client: client, offline: offline)
        await home.load()
        server.answers { $0.line == StubServer.Path.upNext ? .status(503) : StubServer.usual($0) }
        await home.markWatched(Self.card(2))
        #expect(home.marking.isEmpty)
        #expect(home.state.value?.contains { $0.nextEpisodeId == 2 } != true)
    }

    // MARK: Off Up Next (#458)

    private nonisolated static func listed(_ episode: Int64, title: Int64) -> UpNextResponse {
        UpNextResponse(
            airedEpisodes: 10, libraryItemId: title * 10, nextEpisodeCode: "S01E02", nextEpisodeId: episode,
            primaryTitle: "Series \(title)", titleId: title, watchedEpisodes: 1)
    }

    private nonisolated static func patch(_ title: Int64) -> String { "PATCH /api/v1/me/watchlist/\(title * 10)" }

    @Test("a series put on hold goes with the tap, stays away, and Undo brings it back")
    func putOnHold() async throws {
        let gate = Gate()
        let both = [Self.listed(2, title: 8), Self.listed(3, title: 9)]
        server.answers { request in
            if request.method == "PATCH" {
                await gate.pass()
                return .json(Self.item(80, .onHold))
            }
            return request.line == StubServer.Path.upNext ? .json(both) : StubServer.usual(request)
        }
        let home = HomeModel(client: client, offline: offline)
        home.undo = undo
        await home.load()

        let change = Task { await home.setAside(both[0], as: .onHold) }
        await gate.reached()
        #expect(home.state.value?.map(\.titleId) == [9])
        // A list made before the change lands meanwhile.
        await home.load()
        #expect(home.state.value?.map(\.titleId) == [9])

        server.answers {
            $0.line == StubServer.Path.upNext ? .json([both[1]]) : .json(Self.item(80, .watching))
        }
        gate.open()
        await change.value
        #expect(home.state.value?.map(\.titleId) == [9])
        #expect(feed.read()?.entries.map(\.titleId) == [9])
        let offer = try #require(undo.current)
        #expect(offer.message == UndoMessages.setAside("Series 8", as: .onHold))

        undo.undoFromBanner(offer.id)
        while server.changes.count < 2 { try await Task.sleep(for: .milliseconds(5)) }
        #expect(server.changes == [Self.patch(8), Self.patch(8)])
        server.answers { $0.line == StubServer.Path.upNext ? .json(both) : StubServer.usual($0) }
        await home.load()
        #expect(home.state.value?.map(\.titleId) == [8, 9])
    }

    @Test("without a connection a dropped series stays away until it is sent, and an Undo brings it back")
    func droppedOffline() async {
        server.answers { $0.line == StubServer.Path.upNext ? .json([Self.listed(2, title: 8)]) : StubServer.usual($0) }
        let home = HomeModel(client: client, offline: offline)
        await home.load()
        server.answers { _ in .unreachable }

        await home.setAside(Self.listed(2, title: 8), as: .dropped)
        #expect(home.nothingOnTheGo)
        await home.load()
        #expect(home.nothingOnTheGo)

        _ = await offline.updateLibraryItem(itemId: 80, UpdateWatchlistItem(status: .watching))
        await home.load()
        #expect(home.state.value?.map(\.titleId) == [8])
    }

    @Test("a refused change puts the series back and says so")
    func refusedSetAside() async {
        server.answers {
            switch $0.line {
            case StubServer.Path.upNext: .json([Self.listed(2, title: 8)])
            case Self.patch(8): .status(422)
            default: StubServer.usual($0)
            }
        }
        let home = HomeModel(client: client, offline: offline)
        home.undo = undo
        await home.load()
        await home.setAside(Self.listed(2, title: 8), as: .dropped)
        #expect(home.state.value?.map(\.titleId) == [8])
        #expect(undo.current?.isError == true)

        // Also when the list cannot be read again either.
        server.answers { $0.method == "PATCH" ? .status(422) : .status(503) }
        await home.setAside(Self.listed(2, title: 8), as: .dropped)
        #expect(home.state.value?.map(\.titleId) == [8])
    }

    @Test("nor does the Retry of a refused change go over a status chosen since")
    func statusChosenAfterRefusal() async throws {
        server.answers {
            switch $0.line {
            case StubServer.Path.upNext: .json([Self.listed(2, title: 8)])
            case Self.patch(8): .status(422)
            default: StubServer.usual($0)
            }
        }
        let home = HomeModel(client: client, offline: offline)
        home.undo = undo
        await home.load()
        await home.setAside(Self.listed(2, title: 8), as: .dropped)
        let retry = try #require(undo.current?.retry)
        await retry()
        #expect(server.changes.count == 2)

        let again = try #require(undo.current?.retry)
        _ = await offline.updateLibraryItem(itemId: 80, UpdateWatchlistItem(status: .onHold))
        await again()
        #expect(server.changes.count == 3)
    }

    @Test("nor over one chosen while the refused change was on its way")
    func statusChosenMeanwhile() async throws {
        let gate = Gate()
        server.answers { request in
            if request.line == StubServer.Path.upNext { return .json([Self.listed(2, title: 8)]) }
            if request.method == "PATCH" { await gate.pass() }
            return .status(422)
        }
        let home = HomeModel(client: client, offline: offline)
        home.undo = undo
        await home.load()
        let drop = Task { await home.setAside(Self.listed(2, title: 8), as: .dropped) }
        await gate.reached()
        let hold = Task { await offline.updateLibraryItem(itemId: 80, UpdateWatchlistItem(status: .onHold)) }
        while await offline.waitingForTurn() == 0 { try await Task.sleep(for: .milliseconds(5)) }
        gate.open()
        await drop.value
        _ = await hold.value

        let refused = try #require(undo.current)
        undo.hide(refused.id)
        await refused.retry?()
        #expect(server.changes.count == 2)
    }

    @Test("an Undo does not go over a status chosen since")
    func statusChosenSince() async throws {
        server.answers {
            $0.line == StubServer.Path.upNext ? .json([Self.listed(2, title: 8)]) : .json(Self.item(80, .onHold))
        }
        let home = HomeModel(client: client, offline: offline)
        home.undo = undo
        await home.load()
        await home.setAside(Self.listed(2, title: 8), as: .onHold)
        let offer = try #require(undo.current)

        _ = await offline.updateLibraryItem(itemId: 80, UpdateWatchlistItem(status: .watchlist))
        undo.perform(offer.id)
        // Said to have failed, rather than undone.
        while undo.current?.isError != true { try await Task.sleep(for: .milliseconds(5)) }
        #expect(server.changes == [Self.patch(8), Self.patch(8)])
    }

    // MARK: The Library

    private nonisolated static func item(_ id: Int64, _ status: WatchlistItemResponse.Status) -> WatchlistItemResponse {
        WatchlistItemResponse(
            addedAt: Date(timeIntervalSince1970: 1_800_000_000), favorite: false, id: id, priority: 0,
            status: status, title: SeriesOnServer.title(nil), userRating: 5)
    }

    @Test("the Library shows the removals, statuses and ratings that wait")
    func libraryWithWaiting() async throws {
        server.answers {
            $0.path == "/api/v1/me/watchlist"
                ? .json([Self.item(1, .watching), Self.item(2, .watching), Self.item(3, .watching)]) : .unreachable
        }
        queue.enqueue { .removeFromLibrary(id: $0, itemId: 1) }
        queue.enqueue { .updateLibraryItem(id: $0, itemId: 2, status: "ON_HOLD", rating: 9, clearRating: nil) }

        let all = try await offline.library()
        #expect(all.map(\.id) == [2, 3])
        #expect(all.first?.status == .onHold)
        #expect(all.first?.userRating == 9)
        // Under a filter, one that has left it is left out.
        let watching = try await offline.library(status: .watching)
        #expect(watching.map(\.id) == [3])

        // From the last copy as well, without a connection.
        server.answers { _ in .unreachable }
        let cached = try await offline.library()
        #expect(cached.map(\.id) == [2, 3])
    }
}

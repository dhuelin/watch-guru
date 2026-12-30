import Foundation
import Testing
import UIKit
@testable import WatchGuru

/// Pictures that load once, at the size they are drawn at (#441).
@MainActor
struct ImageLoaderTests {

    private let server = StubServer()
    private let directory = URL.temporaryDirectory.appending(path: "images-\(UUID().uuidString)")

    private var poster: URL { server.baseURL.appending(path: "poster.jpg") }

    private func loader() -> ImageLoader {
        ImageLoader(directory: directory, session: StubServer.session)
    }

    private func picture(_ width: CGFloat, _ height: CGFloat) -> Data {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: CGSize(width: width, height: height), format: format)
            .jpegData(withCompressionQuality: 0.8) { context in
                UIColor.black.setFill()
                context.fill(CGRect(x: 0, y: 0, width: width, height: height))
            }
    }

    private func size(_ width: CGFloat, _ height: CGFloat) -> PixelSize {
        PixelSize(CGSize(width: width, height: height), scale: 1)
    }

    @Test("a picture is decoded large enough to fill its space, and no larger")
    func decodesToTheSizeDrawn() throws {
        let data = picture(500, 750)

        let thumbnail = try #require(ImageLoader.decode(data, filling: size(64, 96)))
        #expect(thumbnail.size == CGSize(width: 64, height: 96))
        // A poster in the place of a still: as wide as it, the rest cropped.
        let hero = try #require(ImageLoader.decode(data, filling: size(320, 192)))
        #expect(hero.size == CGSize(width: 320, height: 480))
        // Never blown up: that is the screen's job.
        let large = try #require(ImageLoader.decode(data, filling: size(3200, 4800)))
        #expect(large.size == CGSize(width: 500, height: 750))
        #expect(ImageLoader.decode(Data("not a picture".utf8), filling: size(64, 96)) == nil)
    }

    @Test("a layout a point wider is the same picture; no space is none")
    func sizesInSteps() {
        #expect(PixelSize(CGSize(width: 100, height: 150), scale: 3)
            == PixelSize(CGSize(width: 101, height: 151), scale: 3))
        #expect(PixelSize(.zero, scale: 3).isEmpty)
        #expect(PixelSize(CGSize(width: CGFloat.infinity, height: 10), scale: 3).isEmpty)
    }

    @Test("a picture is downloaded once: from memory at the same size, from disk at another, also offline")
    func downloadedOnce() async throws {
        let data = picture(500, 750)
        server.answers { _ in StubServer.Answer(status: 200, body: data) }
        let loader = loader()

        #expect(loader.inMemory(poster, filling: size(64, 96)) == nil)
        let first = try await loader.image(at: poster, filling: size(64, 96))
        #expect(loader.inMemory(poster, filling: size(64, 96)) === first)

        server.answers { _ in .unreachable }
        _ = try await loader.image(at: poster, filling: size(64, 96))
        let larger = try await loader.image(at: poster, filling: size(320, 480))
        #expect(larger.size == CGSize(width: 320, height: 480))
        #expect(server.requests.count == 1)
    }

    @Test("what is not a picture fails, is not kept, and is asked for again")
    func failures() async throws {
        let loader = loader()
        for answer in [StubServer.Answer.unreachable, .status(404), .unreadable] {
            server.answers { _ in answer }
            await #expect(throws: (any Error).self) {
                try await loader.image(at: poster, filling: size(64, 96))
            }
        }

        let data = picture(500, 750)
        server.answers { _ in StubServer.Answer(status: 200, body: data) }
        _ = try await loader.image(at: poster, filling: size(64, 96))
        #expect(server.requests.count == 4)
    }

    @Test("after clearing, nothing is left of a picture")
    func cleared() async throws {
        let data = picture(500, 750)
        server.answers { _ in StubServer.Answer(status: 200, body: data) }
        let loader = loader()
        _ = try await loader.image(at: poster, filling: size(64, 96))

        loader.clear()

        #expect(loader.inMemory(poster, filling: size(64, 96)) == nil)
        server.answers { _ in .unreachable }
        await #expect(throws: (any Error).self) {
            try await loader.image(at: poster, filling: size(64, 96))
        }
    }

    @Test("a picture on its way while everything is cleared is not kept", .timeLimit(.minutes(1)))
    func clearedMeanwhile() async throws {
        let data = picture(500, 750)
        let gate = Gate()
        server.answers { _ in
            await gate.pass()
            return StubServer.Answer(status: 200, body: data)
        }
        let loader = loader()
        async let arriving = loader.image(at: poster, filling: size(64, 96))
        await gate.reached()

        loader.clear()
        gate.open()

        _ = try await arriving
        #expect(loader.inMemory(poster, filling: size(64, 96)) == nil)
        #expect(ImageStore(directory: directory).data(for: poster) == nil)
    }
}

/// The pictures on disk (#441).
struct ImageStoreTests {

    private let directory = URL.temporaryDirectory.appending(path: "store-\(UUID().uuidString)")

    private func url(_ number: Int) -> URL {
        URL(string: "https://example.invalid/w500/\(number).jpg")!
    }

    @Test("what is stored is there for another store on the same folder, until it is cleared")
    func keepsUntilCleared() {
        let store = ImageStore(directory: directory)
        store.store(Data("one".utf8), for: url(1), since: store.generation)
        #expect(ImageStore(directory: directory).data(for: url(1)) == Data("one".utf8))
        #expect(store.data(for: url(2)) == nil)

        let before = store.generation
        store.clear()
        #expect(store.data(for: url(1)) == nil)
        store.store(Data("late".utf8), for: url(1), since: before)
        #expect(store.data(for: url(1)) == nil)
        store.store(Data("new".utf8), for: url(1), since: store.generation)
        #expect(store.data(for: url(1)) == Data("new".utf8))
    }

    @Test("nothing older than TMDB allows")
    func sixMonths() {
        let store = ImageStore(directory: directory)
        store.store(Data("one".utf8), for: url(1), since: store.generation)
        #expect(store.data(for: url(1), now: .now + ImageStore.longest - 60) != nil)
        #expect(store.data(for: url(1), now: .now + ImageStore.longest + 60) == nil)
    }

    @Test("over the limit, the oldest go at the next start")
    func trims() throws {
        let store = ImageStore(directory: directory)
        for number in 1...10 {
            store.store(Data(repeating: 1, count: 100), for: url(number), since: store.generation)
        }
        let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
        #expect(files.count == 10)
        for file in files {
            try FileManager.default.setAttributes([.modificationDate: Date.now - 60], ofItemAtPath: file.path())
        }
        // The newest of them now.
        store.store(Data(repeating: 1, count: 100), for: url(1), since: store.generation)

        // 1,000 bytes in a store of 500: down to 400, then the new one.
        let small = ImageStore(directory: directory, limit: 500)
        small.store(Data(repeating: 1, count: 100), for: url(11), since: small.generation)

        #expect(try FileManager.default.contentsOfDirectory(atPath: directory.path()).count == 5)
        #expect(small.data(for: url(1)) != nil)
        #expect(small.data(for: url(11)) != nil)
    }
}

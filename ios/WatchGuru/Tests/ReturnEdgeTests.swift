import Testing
@testable import WatchGuru

/// When a connection counts as having come back (#412).
struct ReturnEdgeTests {

    @Test("the first report says how things are, and is not a return")
    func theFirstReportIsABaseline() {
        // The app syncs when it comes to the foreground anyway.
        var edge = ReturnEdge()

        #expect(edge.now(true) == false)
    }

    @Test("only the step from no connection to a connection is a return")
    func onlyTheStepUp() {
        var edge = ReturnEdge()
        _ = edge.now(true)

        // What the system reports while a network is simply up.
        #expect(edge.now(true) == false)
        #expect(edge.now(false) == false)
        #expect(edge.now(false) == false)
        #expect(edge.now(true) == true)
        #expect(edge.now(true) == false)
    }

    @Test("an app opened without a connection hears of the first one")
    func openedInATunnel() {
        var edge = ReturnEdge()

        #expect(edge.now(false) == false)
        #expect(edge.now(true) == true)
    }
}

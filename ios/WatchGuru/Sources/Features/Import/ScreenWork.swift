/// Work that ends with the screen it is for.
///
/// Held in a screen's `@State`, so it goes when the screen does, and with it
/// what it was doing. Not `.task` or `.onDisappear`: a look at another tab
/// ends those too, and an import would be lost for it.
@MainActor
final class ScreenWork {

    private var task: Task<Void, Never>?

    /// Starts `work`, in place of what was under way.
    func run(_ work: @escaping @MainActor () async -> Void) {
        task?.cancel()
        task = Task { await work() }
    }

    deinit {
        task?.cancel()
    }
}

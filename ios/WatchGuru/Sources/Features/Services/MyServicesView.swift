import SwiftUI
import WatchGuruAPI

/// Which services the user pays for.
///
/// The services of the user's country (#537): the most popular there first,
/// then all of them A to Z, and a search field, as Settings does for long
/// lists. A country can still carry sixty services, and the one you pay for
/// should be a few letters away rather than a long scroll.
///
/// Saved on every tap rather than behind a Save button. There is nothing to
/// validate and nothing to undo — the only effect is the order of a list on
/// another screen — and a Save button would invite the user to wonder what
/// happens if they do not press it.
///
/// Deliberately not a filter. Hiding titles the user cannot stream today would
/// hide the thing they were looking for the week before it arrives on their
/// service, and the explainer says so rather than leaving them to find out.
struct MyServicesView: View {

    @Environment(Session.self) private var session
    @State private var state: ViewState<[StreamingServiceResponse]> = .loading
    @State private var query = ""

    var body: some View {
        Group {
            switch state {
            case .loading, .refreshing:
                ProgressView()
            case .failed(let failure):
                FailureView(failure: failure) { Task { await load() } }
            case .empty:
                ContentUnavailableView(
                    "No services yet",
                    systemImage: "play.tv",
                    description: Text("No streaming services are known for your region yet.")
                )
            case .content(let services):
                list(services)
            }
        }
        .navigationTitle("My services")
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .screenView(.myServices)
    }

    private func list(_ services: [StreamingServiceResponse]) -> some View {
        // Chosen services the country lacks come after its list, so never
        // reach the head.
        let popular = MyServices.popular(services)
        let all = MyServices.alphabetical(services)
        let hits = MyServices.matching(all, query)
        return List {
            if query.isEmpty {
                if !popular.isEmpty {
                    Section("Popular") {
                        ForEach(popular, id: \.id, content: row)
                    }
                }
                Section {
                    ForEach(all, id: \.id, content: row)
                } header: {
                    Text("All services")
                } footer: {
                    Text("Tell us what you subscribe to and those services are listed first when you look at a title. Nothing is hidden either way.")
                }
            } else {
                ForEach(hits, id: \.id, content: row)
            }
        }
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search services")
        .overlay {
            if !query.isEmpty && hits.isEmpty {
                ContentUnavailableView.search(text: query)
            }
        }
    }

    private func row(_ service: StreamingServiceResponse) -> some View {
        Toggle(isOn: Binding(
            get: { session.myServices.selected.contains(service.id) },
            set: { _ in toggle(service.id) }
        )) {
            // The name alone. The only artwork type here is sized for a 2:3
            // poster, and a service logo is roughly square — it would come
            // out stretched. Several of the seeded services carry no logo.
            Text(service.name)
        }
    }

    private func toggle(_ id: Int64) {
        var selected = session.myServices.selected
        if selected.contains(id) {
            selected.remove(id)
        } else {
            selected.insert(id)
        }
        session.myServices.save(selected)
        UsageAnalytics.log(.settingsChanged(.streamingServices))
    }

    private func load() async {
        if case .content = state { return }
        do {
            var pickable = MyServices.pickable(try await session.client.streamingServices())
            let chosen = session.myServices.selected
            if !chosen.isSubset(of: Set(pickable.map(\.id))) {
                // Only when a chosen service is missing, and never fatal: the
                // list itself loaded, and is worth showing on its own.
                if let every = try? await session.client.everyStreamingService() {
                    pickable = MyServices.withChosen(pickable, chosen: chosen, every: every)
                }
            }
            state = pickable.isEmpty ? .empty : .content(pickable)
        } catch {
            state = .failed(error)
        }
    }
}

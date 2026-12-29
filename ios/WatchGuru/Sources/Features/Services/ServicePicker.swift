import SwiftUI
import WatchGuruAPI

/// Choosing one streaming service from a long list (#537), as a pushed list
/// with a search field, the way Settings picks a language or a time zone. A
/// menu of sixty services is a scroll nobody finishes, and a row of them as
/// chips is worse.
///
/// The first row, when `offersNone`, is the "none" choice ("Any service"), and
/// it is hidden while searching: it is not a service anybody types the name
/// of. The History editor has no such row, because an edit sends only what
/// changed and "no service" reads as "leave it as it is".
struct ServicePicker: View {

    let title: LocalizedStringKey
    let noneLabel: LocalizedStringKey
    let services: [StreamingServiceResponse]
    var offersNone = true
    @Binding var selection: Int64?

    @Environment(\.dismiss) private var dismiss
    @State private var query = ""

    var body: some View {
        let hits = MyServices.matching(services, query)
        List {
            if offersNone && query.isEmpty {
                choice(id: nil) { Text(noneLabel) }
            }
            ForEach(hits, id: \.id) { service in
                choice(id: service.id) { Text(verbatim: service.name) }
            }
        }
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search services")
        .overlay {
            if !query.isEmpty && hits.isEmpty {
                ContentUnavailableView.search(text: query)
            }
        }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
    }

    /// One row: tapping it chooses and goes back, as a Settings picker does.
    /// A service's name is shown as it is; only the "none" row is copy.
    private func choice(id: Int64?, @ViewBuilder label: () -> some View) -> some View {
        Button {
            selection = id
            dismiss()
        } label: {
            HStack {
                label()
                Spacer()
                if selection == id {
                    Image(systemName: "checkmark")
                        .foregroundStyle(.tint)
                        .accessibilityHidden(true)
                }
            }
            .contentShape(Rectangle())
        }
        .foregroundStyle(.primary)
        .accessibilityAddTraits(selection == id ? .isSelected : [])
    }
}

/// The label of a row that opens a `ServicePicker`: what it is for, and what
/// is chosen now.
struct ServicePickerLink: View {

    let title: LocalizedStringKey
    let noneLabel: LocalizedStringKey
    let services: [StreamingServiceResponse]
    var offersNone = true
    @Binding var selection: Int64?

    var body: some View {
        NavigationLink {
            ServicePicker(
                title: title, noneLabel: noneLabel, services: services,
                offersNone: offersNone, selection: $selection)
        } label: {
            LabeledContent {
                if let name = services.first(where: { $0.id == selection })?.name {
                    Text(verbatim: name)
                } else {
                    Text(noneLabel)
                }
            } label: {
                Text(title)
            }
        }
    }
}

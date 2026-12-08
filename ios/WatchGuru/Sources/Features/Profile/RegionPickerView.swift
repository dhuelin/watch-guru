import SwiftUI

/// Picks the country whose streaming offers the user sees.
///
/// A sheet with the search field already open, the way JustWatch, Apple's own
/// region pickers and most sign-up forms do it: a pull-down menu of two
/// hundred names cannot be searched and scrolls past its own top, and a
/// pushed screen made the choice feel like a trip into settings. Flags make
/// the list scannable before a letter is typed, and the country in use (plus
/// the phone's own, when it differs) sits on top so the common case is one
/// tap.
///
/// Every country rather than a shortlist of the popular ones: a shortlist is a
/// judgement about whose custom matters, and the person it excludes is left
/// with an app that is quietly wrong for them.
struct RegionPickerView: View {

    let currentRegion: String
    let pick: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var query = ""

    // Built once. The list is the same for the life of the sheet, and
    // rebuilding it per keystroke would sort two hundred strings for nothing.
    private let regions = Regions.all()

    private var matches: [Regions.Region] {
        Regions.search(regions, query: query)
    }

    private var suggested: [Regions.Region] {
        Regions.suggested(
            in: regions,
            current: currentRegion,
            device: Locale.current.region?.identifier
        )
    }

    var body: some View {
        NavigationStack {
            List {
                // Only while not searching: once a letter is typed, the
                // matches are the whole answer and a second copy of a row
                // above them would read as a duplicate.
                if query.isEmpty, !suggested.isEmpty {
                    Section("Suggested") {
                        ForEach(suggested) { row($0) }
                    }
                }
                Section {
                    ForEach(matches) { row($0) }
                } header: {
                    if query.isEmpty {
                        Text("All countries")
                    }
                }
            }
            .overlay {
                if matches.isEmpty {
                    ContentUnavailableView.search(text: query)
                }
            }
            .searchable(
                text: $query,
                placement: .navigationBarDrawer(displayMode: .always),
                prompt: "Search countries"
            )
            .navigationTitle("Choose your region")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
        // Full height: the search field is always open, and at half height
        // the keyboard would leave room for two rows.
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
    }

    private func row(_ region: Regions.Region) -> some View {
        let selected = region.code.caseInsensitiveCompare(currentRegion) == .orderedSame
        return Button {
            // Picking a row is the change; there is no save button to press
            // for a decision already made.
            pick(region.code)
            dismiss()
        } label: {
            HStack(spacing: 12) {
                Text(Regions.flag(region.code))
                    .font(.title2)
                    .accessibilityHidden(true)
                Text(region.name)
                    .foregroundStyle(.primary)
                Spacer()
                if selected {
                    Image(systemName: "checkmark")
                        .fontWeight(.semibold)
                        .foregroundStyle(.tint)
                        .accessibilityHidden(true)
                }
            }
            .contentShape(Rectangle())
        }
        .accessibilityAddTraits(selected ? [.isSelected] : [])
    }
}

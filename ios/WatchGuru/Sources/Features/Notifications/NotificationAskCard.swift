import SwiftUI

/// Offers notifications where they would help (#422): beside the days new
/// episodes air, after an import, and once a first episode is marked. It says
/// what they are for before iOS asks its own bare question, which it asks only
/// once.
///
/// Shown while ``Notifications/isOffered``; the screen uses
/// `offersNotifications(when:)` to find out.
struct NotificationAskCard: View {

    @Environment(Session.self) private var session

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Label {
                Text("Know when new episodes are out")
                    .font(.headline)
            } icon: {
                Image(systemName: "bell")
                    .foregroundStyle(Color.accentColor)
            }
            .accessibilityAddTraits(.isHeader)
            Text("Watch Guru can notify you when a new episode of a series you're watching airs.")
                .font(.subheadline)
                .foregroundStyle(Color.textSecondary)
            // One above the other where they do not fit: long in German and
            // French, and at large text sizes.
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) { buttons }
                VStack(alignment: .leading, spacing: 8) { buttons }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16)
        .background(Color.cardBackground, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
    }

    @ViewBuilder
    private var buttons: some View {
        Button("Turn on notifications") { Task { await session.notifications.allow() } }
            .prominentAction()
        Button("Not now") { withAnimation { session.notifications.close() } }
            .buttonStyle(.bordered)
    }
}

extension View {

    /// Finds out whether to offer notifications, once this screen has
    /// something to be notified about.
    func offersNotifications(when ready: Bool) -> some View {
        modifier(OffersNotifications(ready: ready))
    }
}

private struct OffersNotifications: ViewModifier {

    let ready: Bool
    @Environment(Session.self) private var session

    func body(content: Content) -> some View {
        content.task(id: ready) {
            if ready { await session.notifications.look() }
        }
    }
}

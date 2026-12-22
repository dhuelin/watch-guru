import SwiftUI
import WatchGuruAPI

/// Where the user can actually watch this, in their own country.
///
/// Three states, not two. Offers are listed; no offers *that the server
/// confirmed* says so in as many words, because "not on anything here" is
/// useful and true; and no offers that nobody could confirm shows nothing at
/// all, because an empty list from an unreachable provider is not evidence of
/// anything. `checkedAt` is what separates the last two — and it is a time
/// rather than a flag because a confirmed-empty answer has no offer rows to
/// carry one, and the section says how old its answer is.
///
/// The country is the one on the user's profile — the backend resolves it from
/// the token — which the caption says, because offers for the wrong country are
/// worse than no offers at all.
struct WhereToWatchView: View {

    let offers: [AvailabilityResponse]
    @Environment(\.openURL) private var openURL
    let checkedAt: Date?
    /// The profile's country code, or nil while it is not known.
    var region: String?
    /// The services the user says they pay for; those ways of watching first.
    var mine: Set<Int64> = []

    private var groups: [WatchOffers.Group] { WatchOffers.group(offers, mine: mine) }

    var body: some View {
        if offers.isEmpty {
            if let checkedAt {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Where to watch").font(.headline)
                    Text("Not on any streaming service in your region.")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    RegionCaption(region: region)
                    CheckedAtLabel(checkedAt: checkedAt)
                }
            }
        } else {
            VStack(alignment: .leading, spacing: 12) {
                Text("Where to watch").font(.headline)

                ForEach(groups) { group in
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(spacing: 8) {
                            Text(WatchOffers.label(for: group.offerType))
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                            // Says why this group moved. Reordering with no
                            // visible reason reads as arbitrary: this turns
                            // "why is Rent above Free" into "because I pay for
                            // that one".
                            if group.yours {
                                Text("You pay for this")
                                    .font(.caption2)
                                    .foregroundStyle(.tint)
                            }
                        }

                        // A plain list rather than a grid of chips: a filled,
                        // rounded chip reads as a button, and these are not.
                        ForEach(group.services, id: \.serviceId) { service in
                            ServiceRow(offer: service)
                        }
                    }
                }

                if let link = WatchOffers.link(offers) {
                    // A button that opens the link, so the tap can be counted.
                    // TMDB gives one JustWatch page per title, not one per
                    // service, so that is the provider reported.
                    Button("See all watch options") {
                        UsageAnalytics.log(.whereToWatchOpened(provider: "justwatch"))
                        openURL(link)
                    }
                    .buttonStyle(.borderless)
                    .font(.subheadline)
                    .accessibilityAddTraits(.isLink)
                }

                RegionCaption(region: region)
                CheckedAtLabel(checkedAt: checkedAt)
                // Required alongside TMDB's own attribution: the availability
                // data is JustWatch's, and TMDB's terms say so.
                Text("Streaming availability data provided by JustWatch.")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }
        }
    }
}

/// Which country these offers are for, by name.
///
/// "The country set in your profile" was true and made the reader go and look;
/// naming it lets someone abroad see at a glance that the offers are home's.
/// The generic sentence stays as the fallback while the profile is unread.
private struct RegionCaption: View {
    let region: String?

    var body: some View {
        Group {
            if let region {
                Text("Offers in \(Regions.displayName(region)).")
            } else {
                Text("Offers for the country set in your profile.")
            }
        }
        .font(.caption2)
        .foregroundStyle(.secondary)
    }
}

/// When this answer was last confirmed with the provider.
///
/// Availability is cached for a day, so without this a service that dropped
/// the title this morning still reads as a live answer.
private struct CheckedAtLabel: View {
    let checkedAt: Date?

    var body: some View {
        if let checkedAt {
            Text("Checked \(checkedAt.formatted(.relative(presentation: .named)))")
                .font(.caption2)
                .foregroundStyle(.secondary)
        }
    }
}

/// One service, named as well as pictured.
///
/// Not a button, and drawn so it does not look like one: no fill, no border.
/// The provider has no per-service deep link, so a row that looked tappable
/// would open the same web page whichever service was pressed. The single link
/// below the groups is the honest version of that.
private struct ServiceRow: View {
    let offer: AvailabilityResponse

    var body: some View {
        HStack(spacing: 8) {
            ServiceLogo(url: offer.logoUrl.flatMap(URL.init(string:)), name: offer.serviceName)
            // Allowed to wrap: at large text a one-line limit cut "Disney+"
            // to "Disney…" with the rest of the row empty.
            Text(offer.serviceName)
                .font(.subheadline)
                .fixedSize(horizontal: false, vertical: true)
        }
        // One element for the pair, so VoiceOver says "Netflix" rather than
        // stopping on a decorative image first.
        .accessibilityElement(children: .combine)
        .accessibilityLabel(offer.serviceName)
    }
}

/// The service's logo, or its initial where there isn't one.
private struct ServiceLogo: View {
    let url: URL?
    let name: String

    var body: some View {
        RoundedRectangle(cornerRadius: 6)
            .fill(.background)
            .frame(width: 28, height: 28)
            .overlay {
                if let url {
                    AsyncImage(url: url) { image in
                        image.resizable().scaledToFit()
                    } placeholder: {
                        Color.clear
                    }
                    .padding(2)
                } else {
                    Text(Self.initial(of: name))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 6))
            // The name sits right beside it; describing the logo too would
            // make VoiceOver read the service twice.
            .accessibilityHidden(true)
    }

    /// `nonisolated` for the same reason `PosterView.initials` is: pure, and
    /// otherwise main-actor isolated for no reason because the enclosing type
    /// is a `View`.
    nonisolated static func initial(of name: String) -> String {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let first = trimmed.first else { return "?" }
        return String(first).uppercased()
    }
}

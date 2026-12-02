@preconcurrency import GoogleMobileAds
import SwiftUI

/// One small banner, for the bottom of every tab.
///
/// The standard 320x50 size rather than an adaptive one: anchored adaptive
/// banners grow to as much as a fifth of the screen, and this is meant to be
/// the smallest thing Google sells. Takes no space at all until an ad has
/// actually arrived -- no grey placeholder, and nothing before consent has
/// settled, before the SDK has started, or when there is no fill. (A refusal
/// in a consent region still allows Google's limited, non-personalised ads.)
///
/// A hairline above it keeps it visibly apart from the app's content, and
/// clear space below keeps it off the tab bar, so it never reads as
/// part of the UI and is not tapped by mistake on the way to a tab.
struct AdBanner: View {

    @Environment(AdsConsent.self) private var ads
    @State private var loaded = false

    var body: some View {
        Group { banner }
            // A banner made after consent was withdrawn and given again
            // starts collapsed, not as an empty slot. Not on disappear: a tab
            // switch keeps the banner alive, and it would not come back.
            .onChange(of: ads.canShowAds) { _, now in
                if !now { loaded = false }
            }
    }

    @ViewBuilder
    private var banner: some View {
        if ads.canShowAds, let unitID = Self.unitID {
            VStack(spacing: 0) {
                Divider()
                BannerContainer(unitID: unitID, loaded: $loaded)
                    .frame(width: AdSizeBanner.size.width, height: AdSizeBanner.size.height)
                    .padding(.top, 4)
                    // AdMob's commonest placement strike is an ad too close
                    // to something tappable.
                    .padding(.bottom, 8)
            }
            .frame(maxWidth: .infinity)
            .background(.bar)
            // Collapsed, not removed, until there is an ad: the banner view
            // has to exist to load one.
            .frame(height: loaded ? nil : 0)
            .clipped()
            .accessibilityHidden(!loaded)
            .animation(.default, value: loaded)
        }
    }

    /// From Info.plist, which takes it from the build configuration: Debug
    /// always carries Google's test unit.
    private static let unitID: String? = {
        let id = Bundle.main.object(forInfoDictionaryKey: "WatchGuruAdMobBannerID") as? String
        return (id?.isEmpty ?? true) ? nil : id
    }()
}

private struct BannerContainer: UIViewRepresentable {

    let unitID: String
    @Binding var loaded: Bool

    func makeUIView(context: Context) -> BannerView {
        let banner = BannerView(adSize: AdSizeBanner)
        banner.adUnitID = unitID
        banner.delegate = context.coordinator
        banner.load(Request())
        return banner
    }

    func updateUIView(_ uiView: BannerView, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(loaded: $loaded) }

    @MainActor
    final class Coordinator: NSObject, BannerViewDelegate {
        let loaded: Binding<Bool>

        init(loaded: Binding<Bool>) { self.loaded = loaded }

        nonisolated func bannerViewDidReceiveAd(_ bannerView: BannerView) {
            Task { @MainActor in self.loaded.wrappedValue = true }
        }

        nonisolated func bannerView(_ bannerView: BannerView, didFailToReceiveAdWithError error: any Error) {
            print("No banner: \(error.localizedDescription)")
            Task { @MainActor in self.loaded.wrappedValue = false }
        }
    }
}

extension View {
    /// The banner along the bottom of a tab, above the tab bar.
    ///
    /// A safe-area inset rather than a view stacked under the content, so
    /// lists scroll their last rows clear of it and nothing hides behind it.
    func adBanner() -> some View {
        safeAreaInset(edge: .bottom, spacing: 0) { AdBanner() }
    }
}

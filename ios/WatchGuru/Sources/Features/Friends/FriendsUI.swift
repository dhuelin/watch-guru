import SwiftUI
import WatchGuruAPI

/// The reasons the server gives for refusing a social request, from the
/// backend's `SocialException`.
enum SocialCode {
    static let disabled = "social_disabled"
    static let profileRequired = "social_profile_required"
    static let guidelinesRequired = "guidelines_not_accepted"
    static let handleTaken = "handle_taken"
    static let handleInvalid = "handle_invalid"
    static let nameInvalid = "name_invalid"
    static let notAllowed = "content_not_allowed"
    static let userNotFound = "user_not_found"
    static let connectionsPrivate = "connections_private"
    static let tooManyReports = "too_many_reports"
    static let tooManyFollows = "too_many_follows"
    static let hidden = "profile_hidden"
    static let banned = "social_banned"
    static let tooManyRecommendations = "too_many_recommendations"
    static let noteInvalid = "note_invalid"
    static let titleNotFound = "title_not_found"
    static let profilePrivate = "profile_private"
    static let quizNotFound = "quiz_not_found"
    static let quizInvalid = "quiz_invalid"
    static let tooManyQuizzes = "too_many_quizzes"
}

extension APIFailure {

    /// The server's reason for a refusal, when it gave one.
    ///
    /// Only for an answer the server gave: a request that failed on the way
    /// carries a number below zero and the system's words for it, and
    /// "cancelled" is all lowercase too.
    var socialCode: String? {
        guard case .unexpected(let status?, let message?) = self, status >= 400,
              !message.isEmpty, message.allSatisfy({ $0.isLowercase || $0 == "_" })
        else { return nil }
        return message
    }

    /// What to tell the user about a failed social request: the reason when
    /// the server named one this app knows, the usual wording otherwise.
    var socialMessage: String {
        switch socialCode {
        case SocialCode.handleTaken: String(localized: "That handle is taken. Try another.")
        case SocialCode.handleInvalid:
            String(localized: "Use 3 to 30 letters, numbers or underscores, with at least one letter.")
        case SocialCode.nameInvalid: String(localized: "Enter a name of up to 50 characters.")
        case SocialCode.notAllowed: String(localized: "That isn't allowed here. Please choose something else.")
        case SocialCode.guidelinesRequired: String(localized: "Accept the community guidelines to continue.")
        case SocialCode.userNotFound: String(localized: "This profile isn't available.")
        case SocialCode.tooManyReports:
            String(localized: "You've sent a lot of reports today. Please try again tomorrow.")
        case SocialCode.tooManyFollows:
            String(localized: "You've followed a lot of people today. Please try again tomorrow.")
        case SocialCode.hidden:
            String(localized: "A moderator has hidden your profile, so you can't view or follow other people for now.")
        case SocialCode.banned: String(localized: "This account can't use Friends.")
        case SocialCode.connectionsPrivate: String(localized: "Only approved followers can see this list.")
        case SocialCode.disabled: String(localized: "Friends isn't available right now.")
        case SocialCode.tooManyRecommendations:
            String(localized: "You've sent a lot of recommendations today. Please try again tomorrow.")
        case SocialCode.noteInvalid: String(localized: "A note can be up to 200 characters.")
        case SocialCode.titleNotFound: String(localized: "This title can't be recommended.")
        case SocialCode.profilePrivate:
            String(localized: "Quizzes need a profile other people can see. Change who can follow you in your Friends profile.")
        case SocialCode.quizNotFound: String(localized: "This quiz isn't available any more.")
        case SocialCode.quizInvalid:
            String(localized: "Check the quiz: 3 to 15 questions, each with 2 to 4 different answers and the right one marked.")
        case SocialCode.tooManyQuizzes:
            String(localized: "You've written a lot of quizzes today. Please try again tomorrow.")
        case nil: message
        default: String(localized: "That didn't work. Please try again.")
        }
    }
}

/// A whole-screen failure on a social screen: the server's reason in words,
/// and Retry only where trying again could help. A refusal (not found,
/// private, hidden) says the same thing the second time.
struct SocialFailureView: View {
    let failure: APIFailure
    let retry: () -> Void

    var body: some View {
        if let code = failure.socialCode {
            FullScreenMessage(
                title: failure.socialMessage,
                symbol: code == SocialCode.userNotFound ? "person.crop.circle.badge.questionmark" : "lock"
            )
        } else {
            FailureView(failure: failure, retry: retry)
        }
    }
}

/// One entry of the feed: who watched what, and when.
///
/// The row opens the title. In the feed, the person's avatar leads the row and
/// is its own button to their profile, as in other apps' feeds; on a person's
/// own profile there is no avatar or name, since the whole list is theirs.
struct FeedRow: View {
    let item: FeedItemResponse
    let openTitle: () -> Void
    /// Nil on a person's own profile.
    var openPerson: (() -> Void)?
    /// On one's own cards: opens who liked it (#186). Only the owner may see.
    var openLikers: (() -> Void)?

    private var showPerson: Bool { openPerson != nil }

    var body: some View {
        HStack(spacing: 12) {
            if let openPerson {
                Button(action: openPerson) {
                    Avatar(name: item.name, handle: item.handle)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Circle())
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(Text("Open \(item.name)'s profile"))
            }
            Button(action: openTitle) {
                HStack(spacing: 12) {
                    if !showPerson { poster }
                    VStack(alignment: .leading, spacing: 2) {
                        headline.lineLimit(2)
                        Text(verbatim: detail).font(.footnote).foregroundStyle(Color.textSecondary).lineLimit(1)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    // So the person liked sees it on their own list too.
                    if item.likes > 0, openLikers == nil {
                        HStack(spacing: 3) {
                            Image(systemName: "heart.fill").foregroundStyle(.pink)
                            Text(verbatim: item.likes.formatted()).monospacedDigit()
                        }
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Color.textSecondary)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(Text("Likes: \(item.likes)"))
                    }
                    if showPerson { poster }
                }
                .contentShape(Rectangle())
                .accessibilityElement(children: .combine)
            }
            .buttonStyle(.plain)
            if let openLikers, item.likes > 0 {
                Button(action: openLikers) {
                    HStack(spacing: 3) {
                        Image(systemName: "heart.fill").foregroundStyle(.pink)
                        Text(verbatim: item.likes.formatted()).monospacedDigit()
                    }
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(Color.textSecondary)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(Text("Liked by \(item.likes)"))
                .accessibilityHint(Text("Shows who liked it"))
            }
        }
    }

    private var poster: some View {
        PosterView(url: item.posterUrl.flatMap(URL.init(string:)), title: item.title)
            .frame(width: 40)
            .clipShape(RoundedRectangle(cornerRadius: 6))
    }

    private var what: String {
        if item.episodeCount > 1 {
            String(localized: "\(item.episodeCount) episodes of \(item.title)")
        } else if item.episodeCount == 1, let code = item.episodeCode {
            "\(item.title), \(EpisodePlace.short(code))"
        } else {
            item.title
        }
    }

    private var headline: Text {
        showPerson ? Text("\(item.name) watched \(what)") : Text(verbatim: what)
    }

    private var detail: String {
        [
            item.episodeCount == 1 ? item.episodeName : nil,
            item.rewatch ? String(localized: "Rewatch") : nil,
            item.watchedAt.formatted(.relative(presentation: .named)),
        ]
        .compactMap { $0 }
        .joined(separator: " · ")
    }
}

/// A person's initial in a circle.
///
/// No profile pictures, on purpose: a photo is the one thing on a profile that
/// needs moderating by eye. The colour comes from the handle, so a person
/// keeps theirs.
struct Avatar: View {
    let name: String
    let handle: String
    var size: CGFloat = 40

    var body: some View {
        let colours: [Color] = [.blue, .purple, .teal, .orange, .pink, .indigo] // a11y: glyph, avatar fills
        let colour = colours[abs(Avatar.stableHash(handle)) % colours.count]
        Text(Avatar.initial(name))
            .font(size >= 64 ? .largeTitle : .headline)
            .foregroundStyle(colour)
            .frame(width: size, height: size)
            .background(colour.opacity(0.18), in: Circle())
            // Decorative: the name is always read out beside it.
            .accessibilityHidden(true)
    }

    /// The first character a reader would call the person by, or # for none.
    nonisolated static func initial(_ name: String) -> String {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let first = trimmed.first else { return "#" }
        return String(first).uppercased()
    }

    /// Not `hashValue`, which Swift seeds per launch: the colour must not
    /// change every time the app opens.
    nonisolated static func stableHash(_ text: String) -> Int {
        text.unicodeScalars.reduce(0) { ($0 &* 31 &+ Int($1.value)) & 0x7fffffff }
    }
}

/// One person in a list: avatar, name, @handle, and "Follows you" when true,
/// because that is what decides whether to follow back.
struct PersonRow: View {
    let user: SocialUserResponse

    var body: some View {
        HStack(spacing: 12) {
            Avatar(name: user.name, handle: user.handle)
            VStack(alignment: .leading, spacing: 2) {
                Text(user.name).font(.body).roomyLineLimit()
                HStack(spacing: 4) {
                    Text("@\(user.handle)")
                    if user.followsYou {
                        Text(verbatim: "·")
                        Text("Follows you")
                    }
                }
                .font(.subheadline)
                .foregroundStyle(Color.textSecondary)
                .roomyLineLimit()
            }
        }
        .accessibilityElement(children: .combine)
    }
}

/// Follow, Requested or Following.
///
/// Prominent only when it is an invitation to act; once the caller follows or
/// has asked, it turns plain, so a list of people one already follows does not
/// look like a list of things to do.
struct FollowButton: View {
    let state: FollowState
    let action: () -> Void

    var body: some View {
        switch state {
        case ._none:
            Button(action: action) { Text("Follow").frame(maxWidth: .infinity) }
                .prominentAction()
        case .requested:
            Button(action: action) { Text("Requested").frame(maxWidth: .infinity) }
                .buttonStyle(.bordered)
        case .following:
            // A key of its own: French has one word for the list of people
            // and another for this state.
            Button(action: action) { Text("Following (state)").frame(maxWidth: .infinity) }
                .buttonStyle(.bordered)
        // No button rather than one that says or does the wrong thing (#438).
        case .unknownDefaultOpenApi:
            EmptyView()
        }
    }
}

// Qualified: SwiftUI has a Visibility of its own.
extension WatchGuruAPI.Visibility {
    var label: LocalizedStringKey {
        switch self {
        case .onlyMe: "Only me"
        case .approved: "People you approve"
        case .everyone: "Everyone"
        case .unknownDefaultOpenApi: "Update Watch Guru to see this"
        }
    }

    var detail: LocalizedStringKey {
        switch self {
        case .onlyMe: "Nobody can find or follow you."
        case .approved: "Anyone can find you, and you decide who follows you."
        case .everyone: "Anyone can find and follow you."
        case .unknownDefaultOpenApi: "Update Watch Guru to see this"
        }
    }
}

extension ReportReason {
    var label: LocalizedStringKey {
        switch self {
        case .abuse: "Harassment or hate"
        case .inappropriate: "Inappropriate content"
        case .impersonation: "Pretending to be someone else"
        case .spam: "Spam or scam"
        case .other, .unknownDefaultOpenApi: "Something else"
        }
    }
}

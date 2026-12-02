package com.dhuelin.dev.watchguru.social;

import com.dhuelin.dev.watchguru.config.SocialProperties;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Profiles, follows, blocks and reports (#90, step 1).
 *
 * <p>Three rules hold everywhere, and every method is written around them:
 * <ul>
 *   <li><b>Opt-in.</b> Without a social profile a user does not exist here.
 *       Making one requires accepting the community guidelines, and nothing
 *       but reading one's own status works before that.</li>
 *   <li><b>One "not found".</b> A user who does not exist, who has chosen
 *       only me, who has been hidden by a moderator, or who has blocked the
 *       caller all answer the same 404, so no response tells them apart.</li>
 *   <li><b>A block is mutual and total.</b> Neither person can find, see or
 *       follow the other, and every follow between them ends.</li>
 * </ul>
 */
@Service
public class SocialService {

    /** Lower case letters, digits and underscores; at least one letter. */
    private static final Pattern HANDLE = Pattern.compile("^(?=.*[a-z])[a-z0-9_]{3,30}$");

    static final int NAME_MAX = 50;
    static final int SEARCH_MIN = 2;
    static final int SEARCH_LIMIT = 25;
    static final int PAGE_SIZE = 50;
    static final int LIST_LIMIT = 200;

    /** More than this in a day is somebody using the report button as a weapon. */
    static final int REPORTS_PER_DAY = 20;

    private final SocialStore store;
    private final ContentFilter filter;
    private final SocialProperties properties;
    private final Clock clock;
    private final Set<String> reserved = new HashSet<>();

    public SocialService(SocialStore store, ContentFilter filter, SocialProperties properties, Clock clock) {
        this.store = store;
        this.filter = filter;
        this.properties = properties;
        this.clock = clock;
        properties.reservedHandles().forEach(h -> reserved.add(h.toLowerCase(Locale.ROOT)));
    }

    // ---- what the apps show ------------------------------------------------

    /** The caller's own standing; the one route that works with the feature off or no profile. */
    public record Status(boolean enabled, int guidelinesVersion, String guidelinesUrl,
                         Optional<Own> profile) {
    }

    /** The caller's own profile, with what only its owner sees. */
    public record Own(SocialStore.Profile profile, SocialStore.Counts counts, int pendingRequests,
                      boolean guidelinesAccepted) {
    }

    /** Somebody else's profile as the caller may see it. */
    public record View(SocialStore.Profile profile, SocialStore.Counts counts, FollowState following,
                       boolean followsYou, boolean connectionsVisible, boolean self) {
    }

    /** One person in a list, with where the caller stands with them. */
    public record Entry(SocialStore.Profile profile, FollowState following, boolean followsYou, boolean self) {
    }

    // ---- own profile ------------------------------------------------------

    public Status status(AppUser user) {
        if (!properties.enabled()) {
            return new Status(false, properties.guidelinesVersion(), properties.guidelinesUrl(), Optional.empty());
        }
        return new Status(true, properties.guidelinesVersion(), properties.guidelinesUrl(), own(user.getId()));
    }

    /**
     * Creates the caller's profile, or changes it.
     *
     * @param acceptedGuidelines the guidelines version the user ticked. Must
     *                           be the current one when creating a profile or
     *                           when the stored acceptance is out of date
     */
    @Transactional
    public Own saveProfile(AppUser user, String handle, String name, Visibility visibility,
                           Integer acceptedGuidelines) {
        enabled();
        long id = user.getId();
        Optional<SocialStore.Profile> existing = store.profile(id);
        int current = properties.guidelinesVersion();
        boolean accepting = acceptedGuidelines != null && acceptedGuidelines == current;
        boolean upToDate = existing.map(p -> p.guidelinesVersion() >= current).orElse(false);
        if (!accepting && !upToDate) {
            throw new SocialException(HttpStatus.CONFLICT, SocialException.GUIDELINES_REQUIRED,
                    "Accept the community guidelines (version " + current + ") first.");
        }

        String cleanHandle = handle(handle);
        String cleanName = name(name);
        Instant now = clock.instant();
        try {
            store.saveProfile(id, cleanHandle, cleanName, visibility,
                    accepting ? current : existing.get().guidelinesVersion(), now);
        } catch (DuplicateKeyException e) {
            throw new SocialException(HttpStatus.CONFLICT, SocialException.HANDLE_TAKEN,
                    "That handle is taken.");
        }
        if (visibility == Visibility.EVERYONE) {
            // Opening up to everyone answers the waiting requests: they would
            // be accepted at once if they were made now.
            store.acceptAll(id, now);
        }
        return own(id).orElseThrow();
    }

    /** Leaves: the profile goes, and every follow with it. Blocks stay. */
    @Transactional
    public void deleteProfile(AppUser user) {
        enabled();
        store.deleteProfile(user.getId());
    }

    // ---- other people -----------------------------------------------------

    public List<Entry> search(AppUser user, String query) {
        long viewer = participant(user).userId();
        String prefix = query == null ? "" : query.trim();
        if (prefix.startsWith("@")) {
            prefix = prefix.substring(1);
        }
        if (prefix.length() < SEARCH_MIN) {
            return List.of();
        }
        if (prefix.length() > NAME_MAX) {
            prefix = prefix.substring(0, NAME_MAX);
        }
        return entries(viewer, store.search(viewer, prefix, SEARCH_LIMIT));
    }

    public View view(AppUser user, String handle) {
        long viewer = participant(user).userId();
        SocialStore.Profile target = visible(viewer, handle);
        boolean self = target.userId() == viewer;
        FollowState following = self ? FollowState.NONE : followState(viewer, target.userId());
        boolean followsYou = !self && "ACCEPTED".equals(store.followStatus(target.userId(), viewer).orElse(null));
        return new View(target, store.counts(target.userId(), viewer), following, followsYou,
                connectionsVisible(viewer, target, following), self);
    }

    public List<Entry> followers(AppUser user, String handle, int page) {
        long viewer = participant(user).userId();
        SocialStore.Profile target = connectionsOf(viewer, handle);
        return entries(viewer, store.followers(target.userId(), viewer, PAGE_SIZE, offset(page)));
    }

    public List<Entry> following(AppUser user, String handle, int page) {
        long viewer = participant(user).userId();
        SocialStore.Profile target = connectionsOf(viewer, handle);
        return entries(viewer, store.following(target.userId(), viewer, PAGE_SIZE, offset(page)));
    }

    // ---- follows ----------------------------------------------------------

    /** Follows, or asks to. Returns where the caller now stands. */
    @Transactional
    public FollowState follow(AppUser user, String handle) {
        long viewer = participant(user).userId();
        SocialStore.Profile target = visible(viewer, handle);
        if (target.userId() == viewer) {
            throw new SocialException(HttpStatus.BAD_REQUEST, SocialException.SELF, "You cannot follow yourself.");
        }
        store.follow(viewer, target.userId(), target.visibility() == Visibility.EVERYONE, clock.instant());
        return followState(viewer, target.userId());
    }

    /**
     * Stops following, or withdraws a request. Works on anybody the caller
     * has a follow with, even one who has since gone private: otherwise there
     * would be no way to undo it.
     */
    @Transactional
    public void unfollow(AppUser user, String handle) {
        long viewer = participant(user).userId();
        store.byHandle(normalisedHandle(handle)).ifPresent(target -> store.unfollow(viewer, target.userId()));
    }

    /** Removes somebody from the caller's own followers, without blocking them. */
    @Transactional
    public void removeFollower(AppUser user, String handle) {
        long viewer = participant(user).userId();
        store.byHandle(normalisedHandle(handle)).ifPresent(follower -> store.unfollow(follower.userId(), viewer));
    }

    public List<Entry> requests(AppUser user) {
        long viewer = participant(user).userId();
        return entries(viewer, store.requests(viewer, LIST_LIMIT));
    }

    @Transactional
    public void accept(AppUser user, String handle) {
        long viewer = participant(user).userId();
        SocialStore.Profile follower = store.byHandle(normalisedHandle(handle))
                .orElseThrow(SocialException::notFound);
        if (!store.accept(follower.userId(), viewer, clock.instant())) {
            throw SocialException.notFound();
        }
    }

    @Transactional
    public void decline(AppUser user, String handle) {
        long viewer = participant(user).userId();
        store.byHandle(normalisedHandle(handle)).ifPresent(follower -> {
            if ("PENDING".equals(store.followStatus(follower.userId(), viewer).orElse(null))) {
                store.unfollow(follower.userId(), viewer);
            }
        });
    }

    // ---- blocks and reports -----------------------------------------------

    @Transactional
    public void block(AppUser user, String handle) {
        long viewer = participant(user).userId();
        SocialStore.Profile target = known(viewer, handle);
        store.block(viewer, target.userId(), clock.instant());
    }

    /** Lifts a block. Allowed without a profile, so leaving never traps one in place. */
    @Transactional
    public void unblock(AppUser user, String handle) {
        enabled();
        store.byHandle(normalisedHandle(handle)).ifPresent(target -> store.unblock(user.getId(), target.userId()));
    }

    public List<Entry> blocked(AppUser user) {
        enabled();
        long viewer = user.getId();
        return store.blocked(viewer, LIST_LIMIT).stream()
                .map(p -> new Entry(p, FollowState.NONE, false, false))
                .toList();
    }

    /**
     * Reports a profile to the moderators. Reporting does not block; the app
     * offers both, and a person may want one without the other.
     */
    @Transactional
    public void report(AppUser user, String handle, ReportReason reason, String note) {
        long viewer = participant(user).userId();
        SocialStore.Profile target = known(viewer, handle);
        Instant now = clock.instant();
        if (store.reportsSince(viewer, now.minus(Duration.ofDays(1))) >= REPORTS_PER_DAY) {
            throw new SocialException(HttpStatus.TOO_MANY_REQUESTS, "too_many_reports",
                    "Too many reports today. Please try again tomorrow.");
        }
        String cleanNote = note == null || note.isBlank() ? null : note.strip();
        store.report(viewer, target, reason, cleanNote, now);
    }

    // ---- rules ------------------------------------------------------------

    private Optional<Own> own(long userId) {
        return store.profile(userId).map(p -> new Own(p, store.counts(userId, userId), store.requestCount(userId),
                p.guidelinesVersion() >= properties.guidelinesVersion()));
    }

    private void enabled() {
        if (!properties.enabled()) {
            throw new SocialException(HttpStatus.NOT_FOUND, SocialException.DISABLED,
                    "Social features are not available.");
        }
    }

    /** The caller's profile, which every action on other people needs. */
    private SocialStore.Profile participant(AppUser user) {
        enabled();
        SocialStore.Profile profile = store.profile(user.getId()).orElseThrow(() ->
                new SocialException(HttpStatus.CONFLICT, SocialException.PROFILE_REQUIRED,
                        "Create a social profile first."));
        if (profile.guidelinesVersion() < properties.guidelinesVersion()) {
            throw new SocialException(HttpStatus.CONFLICT, SocialException.GUIDELINES_REQUIRED,
                    "Accept the updated community guidelines first.");
        }
        return profile;
    }

    /** A profile the viewer may see, or the one 404. The viewer always sees their own. */
    private SocialStore.Profile visible(long viewer, String handle) {
        SocialStore.Profile target = store.byHandle(normalisedHandle(handle)).orElseThrow(SocialException::notFound);
        if (target.userId() == viewer) {
            return target;
        }
        if (!target.discoverable() || store.blocks(viewer, target.userId()) || store.blocks(target.userId(), viewer)) {
            throw SocialException.notFound();
        }
        return target;
    }

    /**
     * A profile the viewer may act on with block or report: one they can see,
     * or one they have a follow with either way. Anything wider would let a
     * guessed handle confirm that a private account exists.
     */
    private SocialStore.Profile known(long viewer, String handle) {
        SocialStore.Profile target = store.byHandle(normalisedHandle(handle)).orElseThrow(SocialException::notFound);
        if (target.userId() == viewer) {
            throw new SocialException(HttpStatus.BAD_REQUEST, SocialException.SELF, "That is your own profile.");
        }
        boolean related = store.followStatus(viewer, target.userId()).isPresent()
                || store.followStatus(target.userId(), viewer).isPresent();
        boolean visible = target.discoverable() && !store.blocks(target.userId(), viewer);
        if (!related && !visible && !store.blocks(viewer, target.userId())) {
            throw SocialException.notFound();
        }
        return target;
    }

    private SocialStore.Profile connectionsOf(long viewer, String handle) {
        SocialStore.Profile target = visible(viewer, handle);
        FollowState following = target.userId() == viewer ? FollowState.NONE : followState(viewer, target.userId());
        if (!connectionsVisible(viewer, target, following)) {
            // Visible, but its lists are for approved followers: a 403 here
            // says nothing the profile screen did not already say.
            throw new SocialException(HttpStatus.FORBIDDEN, "connections_private",
                    "Only approved followers can see this.");
        }
        return target;
    }

    private static boolean connectionsVisible(long viewer, SocialStore.Profile target, FollowState following) {
        return target.userId() == viewer
                || target.visibility() == Visibility.EVERYONE
                || following == FollowState.FOLLOWING;
    }

    private FollowState followState(long follower, long followee) {
        return switch (store.followStatus(follower, followee).orElse("")) {
            case "ACCEPTED" -> FollowState.FOLLOWING;
            case "PENDING" -> FollowState.REQUESTED;
            default -> FollowState.NONE;
        };
    }

    private List<Entry> entries(long viewer, List<SocialStore.Profile> profiles) {
        return profiles.stream()
                .map(p -> p.userId() == viewer
                        ? new Entry(p, FollowState.NONE, false, true)
                        : new Entry(p, followState(viewer, p.userId()),
                                "ACCEPTED".equals(store.followStatus(p.userId(), viewer).orElse(null)), false))
                .toList();
    }

    private static int offset(int page) {
        return Math.max(0, Math.min(page, 1_000)) * PAGE_SIZE;
    }

    /** A handle as typed, made comparable: trimmed, without a leading @, lower case. */
    static String normalisedHandle(String handle) {
        String value = handle == null ? "" : handle.trim();
        if (value.startsWith("@")) {
            value = value.substring(1);
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private String handle(String raw) {
        String value = normalisedHandle(raw);
        if (!HANDLE.matcher(value).matches()) {
            throw new SocialException(HttpStatus.BAD_REQUEST, SocialException.HANDLE_INVALID,
                    "A handle is 3 to 30 letters, digits or underscores, with at least one letter.");
        }
        if (reserved.contains(value) || reserved.contains(value.replace("_", "")) || !filter.allows(value)) {
            throw new SocialException(HttpStatus.BAD_REQUEST, SocialException.NOT_ALLOWED,
                    "That handle is not allowed.");
        }
        return value;
    }

    private String name(String raw) {
        // Control characters and line breaks out, runs of spaces collapsed:
        // a name is one line in a list, and must not be able to fake a second.
        // Format characters (bidi overrides, zero-width spaces) go entirely.
        String value = raw == null ? "" : raw.replaceAll("\\p{Cf}", "")
                .replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]", " ")
                .replaceAll("\\s+", " ").strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > NAME_MAX) {
            throw new SocialException(HttpStatus.BAD_REQUEST, "name_invalid",
                    "A name is 1 to " + NAME_MAX + " characters.");
        }
        if (!filter.allows(value)) {
            throw new SocialException(HttpStatus.BAD_REQUEST, SocialException.NOT_ALLOWED,
                    "That name is not allowed.");
        }
        return value;
    }
}

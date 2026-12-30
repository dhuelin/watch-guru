package com.dhuelin.dev.watchguru.social;

import com.dhuelin.dev.watchguru.common.ProblemCode;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.config.SocialProperties;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchEvent;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Profiles, follows, blocks and reports (#90, step 1), what people watch
 * (step 2) and recommendations (step 3).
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
 *
 * <p>Moderators' sanctions (docs/MODERATION.md) sit beside the profile, not in
 * it, so leaving and rejoining does not lift one. A hidden user keeps their
 * own profile, lists, requests and blocks, but cannot reach anybody else; a
 * banned user cannot have a profile.
 */
@Service
public class SocialService {

    private static final Logger log = LoggerFactory.getLogger(SocialService.class);

    /**
     * Something that reads as a web address: a scheme, "www.", or a lower
     * case name ending in a common shop or shortener domain. Lower case and
     * those endings only, so "loved it.Me too" is not taken for a link.
     */
    private static final Pattern LINK = Pattern.compile(
            "(?i:https?://|www\\.)|\\b[a-z0-9-]{2,}\\.(com|net|org|io|ly|app|xyz|shop|link|ru)(/|\\b)");

    /** Lower case letters, digits and underscores; at least one letter. */
    private static final Pattern HANDLE = Pattern.compile("^(?=.*[a-z])[a-z0-9_]{3,30}$");

    static final int NAME_MAX = 50;
    static final int SEARCH_MIN = 2;
    static final int SEARCH_LIMIT = 25;
    static final int PAGE_SIZE = 50;

    /** More than this in a day is somebody using the report button as a weapon. */
    static final int REPORTS_PER_DAY = 20;

    /** New follows and requests a day: far beyond a person, well short of a spammer. */
    static final int FOLLOWS_PER_DAY = 200;

    /**
     * Words that make a handle or name pass for the app or its staff wherever
     * they appear in it, spaces and underscores ignored: "watch_guru_help",
     * "Watch Guru Support". The reserved handles are matched whole.
     */
    private static final List<String> IMPERSONATING = List.of("watchguru", "moderator", "official");

    /** How far back the feed and a profile's recent watching reach. */
    static final Duration WATCHING_WINDOW = Duration.ofDays(30);

    /** Episodes of one series watched within this of each other show as one entry. */
    static final Duration BINGE_GAP = Duration.ofHours(12);

    /** Recommendations one person may send a day: plenty for friends, little use to a spammer. */
    static final int RECOMMENDATIONS_PER_DAY = 50;

    /** People one recommendation may go to at once. */
    static final int RECIPIENTS_MAX = 20;

    static final int NOTE_MAX = 200;

    /** Viewings read for one page of the feed, before episodes are grouped. */
    static int FEED_BATCH = 100;

    private final SocialStore store;
    private final WatchEventRepository events;
    private final TitleRepository titles;
    private final ContentFilter filter;
    private final SocialProperties properties;
    private final Clock clock;
    private final Set<String> reserved = new HashSet<>();

    public SocialService(SocialStore store, WatchEventRepository events, TitleRepository titles,
                         ContentFilter filter, SocialProperties properties, Clock clock) {
        this.store = store;
        this.events = events;
        this.titles = titles;
        this.filter = filter;
        this.properties = properties;
        this.clock = clock;
        properties.reservedHandles().forEach(h -> reserved.add(h.toLowerCase(Locale.ROOT)));
    }

    // ---- what the apps show ------------------------------------------------

    /** The caller's own standing; the one route that works with the feature off or no profile. */
    public record Status(boolean enabled, int guidelinesVersion, String guidelinesUrl,
                         Optional<Own> profile, boolean banned) {
    }

    /** The caller's own profile, with what only its owner sees. */
    public record Own(SocialStore.Profile profile, SocialStore.Counts counts, int pendingRequests,
                      boolean guidelinesAccepted, int unseenRecommendations, int unseenLikes) {
    }

    /**
     * Somebody else's profile as the caller may see it. {@code canFollow} is
     * false for a profile shown only because it follows or asked to follow
     * the caller: its owner chose only me, so it can be blocked or reported
     * from here, not followed.
     */
    public record View(SocialStore.Profile profile, SocialStore.Counts counts, FollowState following,
                       boolean followsYou, boolean connectionsVisible, boolean self, boolean canFollow,
                       boolean requestedYou) {

        /** Whether the caller may see what this person has been watching. */
        public boolean watchingVisible() {
            return profile.shareWatching() && (self || (following == FollowState.FOLLOWING && canFollow));
        }
    }

    /**
     * One entry in the feed: a film, or a run of episodes of one series that
     * {@code latest} is the newest of.
     */
    public record Viewing(SocialStore.Profile person, WatchEvent latest, int episodes, SocialStore.Likes likes) {
    }

    /** A page of viewings and where the next one starts, or null at the end. */
    public record Viewings(List<Viewing> items, String next) {
    }

    /** One person in a list, with where the caller stands with them. */
    public record Entry(SocialStore.Profile profile, FollowState following, boolean followsYou, boolean self) {
    }

    // ---- own profile ------------------------------------------------------

    public Status status(AppUser user) {
        if (!properties.enabled()) {
            return new Status(false, properties.guidelinesVersion(), properties.guidelinesUrl(), Optional.empty(),
                    false);
        }
        Optional<Own> own = own(user.getId());
        // Asked only without a profile: a banned user has none, and the apps
        // then say so instead of inviting them to make one.
        boolean banned = own.isEmpty() && store.banned(user.getId());
        return new Status(true, properties.guidelinesVersion(), properties.guidelinesUrl(), own, banned);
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
                           Integer acceptedGuidelines, Boolean shareWatching, Boolean webProfile) {
        enabled();
        long id = user.getId();
        if (store.banned(id)) {
            throw new SocialException(HttpStatus.FORBIDDEN, SocialException.BANNED,
                    "This account may not have a social profile.");
        }
        Optional<SocialStore.Profile> existing = store.profile(id);
        int current = properties.guidelinesVersion();
        boolean accepting = acceptedGuidelines != null && acceptedGuidelines == current;
        boolean upToDate = existing.map(p -> p.guidelinesVersion() >= current).orElse(false);
        if (!accepting && !upToDate) {
            throw new SocialException(HttpStatus.CONFLICT, SocialException.GUIDELINES_REQUIRED,
                    "Accept the community guidelines (version " + current + ") first.");
        }

        String cleanHandle = handle(handle);
        if (store.handleHeld(cleanHandle, id)) {
            // Answered like a taken handle: whose it was is nobody's business.
            throw new SocialException(HttpStatus.CONFLICT, SocialException.HANDLE_TAKEN,
                    "That handle is taken.");
        }
        String cleanName = name(name);
        Instant now = clock.instant();
        try {
            // Sharing what one watches is never switched on by omission: an
            // app that does not know the setting leaves it as it was.
            boolean sharing = shareWatching != null ? shareWatching
                    : existing.map(SocialStore.Profile::shareWatching).orElse(false);
            // The same for the web page (#258), which a profile seen only by
            // its owner never has: turning to Only me switches it off.
            boolean web = visibility != Visibility.ONLY_ME
                    && (webProfile != null ? webProfile : existing.map(SocialStore.Profile::webProfile).orElse(false));
            store.saveProfile(id, cleanHandle, cleanName, visibility,
                    accepting ? current : existing.get().guidelinesVersion(), sharing, web, now);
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

    /**
     * Leaves: the profile goes, and every follow with it. Blocks stay, and so
     * does any sanction, which a rejoined profile takes up again.
     */
    @Transactional
    public void deleteProfile(AppUser user) {
        enabled();
        store.deleteProfile(user.getId());
    }

    /** What a handle being typed would meet on saving. */
    public enum HandleCheck { AVAILABLE, YOURS, TAKEN, INVALID, NOT_ALLOWED }

    /**
     * Whether {@code raw} could be the caller's handle, for a hint while it is
     * typed. The same rules as saving, in the same order, so the hint never
     * promises what the save then refuses. Says nothing a save attempt would
     * not say already.
     */
    public HandleCheck checkHandle(AppUser user, String raw) {
        enabled();
        long id = user.getId();
        if (store.banned(id)) {
            throw new SocialException(HttpStatus.FORBIDDEN, SocialException.BANNED,
                    "This account may not have a social profile.");
        }
        String value;
        try {
            value = handle(raw);
        } catch (SocialException e) {
            return e.code() == SocialException.NOT_ALLOWED ? HandleCheck.NOT_ALLOWED : HandleCheck.INVALID;
        }
        Optional<SocialStore.Profile> holder = store.byHandle(value);
        if (holder.isPresent()) {
            return holder.get().userId() == id ? HandleCheck.YOURS : HandleCheck.TAKEN;
        }
        return store.handleHeld(value, id) ? HandleCheck.TAKEN : HandleCheck.AVAILABLE;
    }

    // ---- other people -----------------------------------------------------

    /**
     * A search inside a follower or following list: null for the whole list.
     * Unlike people search it has no minimum length, since the list is
     * already narrow; "@" is dropped and it is cut to a name's length.
     */
    static String connectionQuery(String query) {
        if (query == null) {
            return null;
        }
        String prefix = query.strip();
        if (prefix.startsWith("@")) {
            prefix = prefix.substring(1);
        }
        if (prefix.isEmpty()) {
            return null;
        }
        return prefix.length() > NAME_MAX ? prefix.substring(0, NAME_MAX) : prefix;
    }

    public List<Entry> search(AppUser user, String query) {
        long viewer = active(user).userId();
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

    /**
     * A profile, as the caller may see it: their own, one they can find, or
     * one that follows or asked to follow them. The last is there so a
     * follower who chose only me can still be blocked and reported; it shows
     * name and handle only.
     */
    public View view(AppUser user, String handle) {
        SocialStore.Profile caller = participant(user);
        long viewer = caller.userId();
        SocialStore.Profile target = store.byHandle(normalisedHandle(handle)).orElseThrow(SocialException::notFound);
        if (target.userId() == viewer) {
            // One's own profile stays open, hidden or not.
            return new View(target, store.counts(viewer, viewer), FollowState.NONE, false, true, true, false, false);
        }
        if (caller.hidden()) {
            throw hidden();
        }
        if (store.blocks(viewer, target.userId()) || store.blocks(target.userId(), viewer)) {
            throw SocialException.notFound();
        }
        Optional<String> towardsViewer = store.followStatus(target.userId(), viewer);
        boolean followsYou = "ACCEPTED".equals(towardsViewer.orElse(null));
        // Waiting for the caller's answer, so the profile can offer it.
        boolean requestedYou = "PENDING".equals(towardsViewer.orElse(null));
        FollowState following = followState(viewer, target.userId());
        if (target.discoverable()) {
            return new View(target, store.counts(target.userId(), viewer), following, followsYou,
                    connectionsVisible(viewer, target, following), false, true, requestedYou);
        }
        if (towardsViewer.isPresent() && !target.hidden()) {
            return new View(target, new SocialStore.Counts(0, 0), following, followsYou, false, false, false,
                    requestedYou);
        }
        throw SocialException.notFound();
    }

    public List<Entry> followers(AppUser user, String handle, String query, int page) {
        SocialStore.Profile caller = participant(user);
        long viewer = caller.userId();
        SocialStore.Profile target = connectionsOf(viewer, handle);
        if (caller.hidden() && target.userId() != viewer) {
            throw hidden();
        }
        return entries(viewer, store.followers(target.userId(), viewer, connectionQuery(query), PAGE_SIZE, offset(page)));
    }

    public List<Entry> following(AppUser user, String handle, String query, int page) {
        SocialStore.Profile caller = participant(user);
        long viewer = caller.userId();
        SocialStore.Profile target = connectionsOf(viewer, handle);
        if (caller.hidden() && target.userId() != viewer) {
            throw hidden();
        }
        return entries(viewer, store.following(target.userId(), viewer, connectionQuery(query), PAGE_SIZE, offset(page)));
    }

    // ---- watching ---------------------------------------------------------

    /** What the people the caller follows have watched lately, newest first. */
    @Transactional(readOnly = true)
    public Viewings feed(AppUser user, String cursor) {
        long viewer = active(user).userId();
        return viewings(viewer, null, cursor);
    }

    /**
     * What one person has watched lately, as the caller may see it: an
     * accepted follower sees it when the person shares; the person always
     * sees their own, exactly as their followers do.
     */
    @Transactional(readOnly = true)
    public Viewings watching(AppUser user, String handle, String cursor) {
        SocialStore.Profile caller = participant(user);
        long viewer = caller.userId();
        SocialStore.Profile target = visible(viewer, handle);
        if (target.userId() != viewer && caller.hidden()) {
            throw hidden();
        }
        return viewings(viewer, target.userId(), cursor);
    }

    private Viewings viewings(long viewer, Long only, String cursor) {
        // A page whose every run continues one the page before showed comes
        // back empty but with more to come; a client is never handed that.
        Viewings page = page(viewer, only, cursor);
        for (int tries = 0; page.items().isEmpty() && page.next() != null && tries < 4; tries++) {
            page = page(viewer, only, page.next());
        }
        return page;
    }

    private Viewings page(long viewer, Long only, String cursor) {
        Instant now = clock.instant();
        SocialStore.Position from = position(cursor);
        List<Long> ids = store.sharedViewings(viewer, only, now.minus(WATCHING_WINDOW), now, from, FEED_BATCH);
        if (ids.isEmpty()) {
            return new Viewings(List.of(), null);
        }
        Map<Long, WatchEvent> byId = new HashMap<>();
        events.findWithTitlesByIdIn(ids).forEach(e -> byId.put(e.getId(), e));
        List<WatchEvent> ordered = ids.stream().map(byId::get).filter(java.util.Objects::nonNull).toList();
        Map<Long, SocialStore.Profile> people = store.profiles(
                ordered.stream().map(e -> e.getUser().getId()).collect(java.util.stream.Collectors.toSet()));

        // Runs of one person's episodes of one series, each continuing while
        // the next older episode is no more than BINGE_GAP before the oldest
        // so far. Grouped by person and series, not by neighbours, so
        // somebody else's film in between does not split a binge in two.
        List<Run> runs = new ArrayList<>();
        Map<String, Run> open = new HashMap<>();
        for (WatchEvent event : ordered) {
            String key = event.getUser().getId() + ":" + event.getTitle().getId();
            Run run = event.getEpisode() == null ? null : open.get(key);
            if (run != null && Duration.between(event.getWatchedAt(), run.oldest.getWatchedAt()).compareTo(BINGE_GAP) <= 0) {
                run.oldest = event;
                run.episodes++;
                run.ids.add(event.getId());
                continue;
            }
            Run started = new Run(event);
            runs.add(started);
            if (event.getEpisode() != null) {
                open.put(key, started);
            }
        }

        List<Viewing> items = new ArrayList<>();
        for (Run run : runs) {
            WatchEvent newest = run.newest;
            // The first run of a series on a later page may be the tail of one
            // the page before already showed; it is not shown twice.
            if (from != null && newest.getEpisode() != null
                    && store.episodeAbove(newest.getUser().getId(), newest.getTitle().getId(),
                    newest.getWatchedAt(), BINGE_GAP, from)) {
                continue;
            }
            SocialStore.Profile person = people.get(newest.getUser().getId());
            if (person != null) {
                items.add(new Viewing(person, newest, run.episodes, SocialStore.Likes.NONE));
            }
        }
        // Likes count over the whole card, so a binge that grows by an
        // episode keeps the likes it had.
        Map<Long, List<Long>> cardIds = new HashMap<>();
        runs.forEach(run -> cardIds.put(run.newest.getId(), run.ids));
        Map<Long, java.util.Set<Long>> likers = store.likers(
                items.stream().flatMap(v -> cardIds.get(v.latest().getId()).stream()).toList());
        items.replaceAll(v -> new Viewing(v.person(), v.latest(), v.episodes(),
                SocialStore.Likes.of(viewer, cardIds.get(v.latest().getId()), likers)));
        WatchEvent last = ordered.isEmpty() ? null : ordered.getLast();
        String next = ids.size() < FEED_BATCH || last == null ? null
                : micros(last.getWatchedAt()) + "." + last.getId();
        return new Viewings(items, next);
    }

    /**
     * Likes, or takes back a like on, a viewing the caller's feed shows: one
     * from someone they follow, in the feed's window. Liking anything else
     * is the one 404, so a like cannot probe what somebody watched.
     */
    @Transactional
    public SocialStore.Likes like(AppUser user, long eventId, boolean on) {
        long viewer = active(user).userId();
        Instant now = clock.instant();
        Instant since = now.minus(WATCHING_WINDOW);
        boolean likeable = store.likeable(viewer, eventId, since, now);
        if (on && !likeable) {
            throw SocialException.notFound();
        }
        List<Long> card = card(eventId, since);
        if (on) {
            store.like(viewer, eventId, now);
        } else {
            // From the whole card: the like may be on an episode the binge
            // has grown past. Always possible, even once the viewing has left
            // the feed; the count is told only while the caller may see it.
            store.unlike(viewer, card);
            if (!likeable) {
                return SocialStore.Likes.NONE;
            }
        }
        return SocialStore.Likes.of(viewer, card, store.likers(card));
    }

    /**
     * The viewings the feed puts on one card with this one as its newest:
     * the episodes before it of the same series, back while each is within
     * the binge gap of the one after, as {@link #page} groups them.
     */
    private List<Long> card(long eventId, Instant since) {
        List<Long> ids = new ArrayList<>();
        Instant oldest = null;
        for (SocialStore.Moment moment : store.before(eventId, since)) {
            if (oldest != null && Duration.between(moment.watchedAt(), oldest).compareTo(BINGE_GAP) > 0) {
                break;
            }
            ids.add(moment.id());
            oldest = moment.watchedAt();
        }
        return ids.isEmpty() ? List.of(eventId) : ids;
    }

    /** A public web profile (#258): the profile and its newest shared viewings. */
    public record PublicView(SocialStore.Profile profile, java.time.ZoneId zone, List<Viewing> recent) {
    }

    /** At most this many entries on a web page, and this many events read to make them. */
    static final int PUBLIC_RECENT = 12;
    private static final int PUBLIC_EVENTS = 60;

    /**
     * A profile as its public web page shows it, for anyone, signed in or
     * not. Only one whose owner turned the page on, that others may see at
     * all (not Only me, not hidden by a moderator, not banned); everything
     * else is "not found", the same answer as a handle nobody has, so the
     * page never tells a private profile from a missing one.
     */
    @Transactional(readOnly = true)
    public PublicView publicProfile(String handle) {
        enabled();
        SocialStore.Profile profile = store.byHandle(normalisedHandle(handle))
                .filter(p -> p.webProfile() && p.discoverable() && !store.banned(p.userId()))
                .orElseThrow(SocialException::notFound);
        Instant now = clock.instant();
        List<Long> ids = store.publicViewings(profile.userId(), now.minus(WATCHING_WINDOW), now, PUBLIC_EVENTS);
        if (ids.isEmpty()) {
            return new PublicView(profile, null, List.of());
        }
        Map<Long, WatchEvent> byId = new HashMap<>();
        events.findWithTitlesByIdIn(ids).forEach(e -> byId.put(e.getId(), e));
        // Runs of one series' episodes, as the feed groups a binge.
        List<Run> runs = new ArrayList<>();
        Map<Long, Run> open = new HashMap<>();
        for (Long id : ids) {
            WatchEvent event = byId.get(id);
            if (event == null) {
                continue;
            }
            Run run = event.getEpisode() == null ? null : open.get(event.getTitle().getId());
            if (run != null && Duration.between(event.getWatchedAt(), run.oldest.getWatchedAt()).compareTo(BINGE_GAP) <= 0) {
                run.oldest = event;
                run.episodes++;
                continue;
            }
            Run started = new Run(event);
            runs.add(started);
            if (event.getEpisode() != null) {
                open.put(event.getTitle().getId(), started);
            }
        }
        List<Viewing> recent = runs.stream().limit(PUBLIC_RECENT)
                .map(run -> new Viewing(profile, run.newest, run.episodes, SocialStore.Likes.NONE))
                .toList();
        // The owner's day, not the visitor's: read once, from the first event.
        java.time.ZoneId zone = byId.values().iterator().next().getUser().zone();
        return new PublicView(profile, zone, recent);
    }

    /** A run being built: its newest event, its oldest so far, and how many episodes. */
    private static final class Run {
        final WatchEvent newest;
        WatchEvent oldest;
        int episodes;
        final List<Long> ids = new ArrayList<>();

        Run(WatchEvent event) {
            this.newest = event;
            this.oldest = event;
            this.episodes = event.getEpisode() == null ? 0 : 1;
            this.ids.add(event.getId());
        }
    }

    /** Microseconds, the precision Postgres keeps, so a cursor neither skips nor repeats. */
    private static long micros(Instant instant) {
        return Math.addExact(Math.multiplyExact(instant.getEpochSecond(), 1_000_000L), instant.getNano() / 1_000L);
    }

    /** A cursor from {@link Viewings#next()}, or null for the first page; nonsense reads as the first page. */
    private static SocialStore.Position position(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        String[] parts = cursor.split("\\.", 2);
        try {
            long micros = Long.parseLong(parts[0]);
            return new SocialStore.Position(
                    Instant.ofEpochSecond(Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L) * 1_000L),
                    Long.parseLong(parts[1]));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A person the caller follows who watched a title, with their profile. */
    public record Watcher(SocialStore.Profile person, Instant lastWatchedAt, int episodes) {
    }

    /** People to name on a title screen, and how many there are in all. */
    public record Watchers(int total, List<Watcher> people) {
    }

    /** How many people to name on a title screen; the row shows a few faces. */
    static final int TITLE_WATCHERS = 20;

    /**
     * People the caller follows who watched a title, newest first. Empty,
     * rather than an error, for somebody not in Friends or hidden by a
     * moderator: the title screen asks for every title and is complete
     * without it.
     */
    @Transactional(readOnly = true)
    public Watchers titleWatchers(AppUser user, long titleId) {
        Watchers none = new Watchers(0, List.of());
        if (!properties.enabled()) {
            return none;
        }
        var own = store.profile(user.getId());
        if (own.isEmpty() || own.get().hidden() || own.get().guidelinesVersion() < properties.guidelinesVersion()) {
            return none;
        }
        List<SocialStore.TitleWatcher> found =
                store.titleWatchers(user.getId(), titleId, clock.instant(), TITLE_WATCHERS);
        Map<Long, SocialStore.Profile> people = store.profiles(
                found.stream().map(SocialStore.TitleWatcher::userId).collect(java.util.stream.Collectors.toSet()));
        List<Watcher> named = found.stream()
                .filter(w -> people.containsKey(w.userId()))
                .map(w -> new Watcher(people.get(w.userId()), w.lastWatchedAt(), w.episodes()))
                .toList();
        int total = found.isEmpty() ? 0 : found.get(0).total() - (found.size() - named.size());
        return new Watchers(Math.max(total, named.size()), named);
    }

    // ---- follows ----------------------------------------------------------

    /** Follows, or asks to. Returns where the caller now stands. */
    @Transactional
    public FollowState follow(AppUser user, String handle) {
        long viewer = active(user).userId();
        SocialStore.Profile target = visible(viewer, handle);
        if (target.userId() == viewer) {
            throw new SocialException(HttpStatus.BAD_REQUEST, SocialException.SELF, "You cannot follow yourself.");
        }
        store.lockFollowCap(viewer);
        boolean fresh = store.followStatus(viewer, target.userId()).isEmpty();
        if (fresh && store.followsSince(viewer, clock.instant().minus(Duration.ofDays(1))) >= FOLLOWS_PER_DAY) {
            throw new SocialException(HttpStatus.TOO_MANY_REQUESTS, SocialException.TOO_MANY_FOLLOWS,
                    "Too many new follows today. Please try again tomorrow.");
        }
        if (fresh) {
            // Logged apart from the follow itself, so unfollowing does not
            // hand the cap back.
            store.logFollow(viewer, clock.instant());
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

    public List<Entry> requests(AppUser user, int page) {
        long viewer = participant(user).userId();
        return entries(viewer, store.requests(viewer, PAGE_SIZE, offset(page)));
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
        String clean = normalisedHandle(handle);
        // The handle names whoever holds it now if they are blocked; only
        // otherwise somebody blocked who has left under it. Never both: the
        // handle may have passed to somebody else since.
        Optional<SocialStore.Profile> holder = store.byHandle(clean)
                .filter(target -> store.blocks(user.getId(), target.userId()));
        if (holder.isPresent()) {
            store.unblock(user.getId(), holder.get().userId());
        } else {
            store.unblockLeft(user.getId(), clean);
        }
    }

    public List<Entry> blocked(AppUser user, int page) {
        enabled();
        long viewer = user.getId();
        return store.blocked(viewer, PAGE_SIZE, offset(page)).stream()
                .map(p -> new Entry(p, FollowState.NONE, false, false))
                .toList();
    }

    /**
     * Reports a profile to the moderators. Reporting does not block; the app
     * offers both, and a person may want one without the other.
     */
    @Transactional
    public void report(AppUser user, String handle, ReportReason reason, String note) {
        long viewer = active(user).userId();
        SocialStore.Profile target = known(viewer, handle);
        Instant now = clock.instant();
        if (store.reportsSince(viewer, now.minus(Duration.ofDays(1))) >= REPORTS_PER_DAY) {
            throw new SocialException(HttpStatus.TOO_MANY_REQUESTS, SocialException.TOO_MANY_REPORTS,
                    "Too many reports today. Please try again tomorrow.");
        }
        String cleanNote = note == null || note.isBlank() ? null : note.strip();
        if (store.report(viewer, target, reason, cleanNote, now)) {
            // The guidelines promise a look within 24 hours; this line is what
            // the log alert in docs/MODERATION.md fires on. Handles only: the
            // note stays in the database.
            log.warn("social report filed: @{} reported for {}", target.handle(), reason);
        }
    }

    // ---- recommendations --------------------------------------------------

    /** A recommendation, the title it is for, and whether the caller already has that title in their library. */
    public record Received(SocialStore.Recommendation recommendation, Title title, boolean inLibrary) {
    }

    /**
     * Recommends a title to some of the caller's followers, with an optional
     * note. Only followers: a recommendation reaches people who chose to hear
     * from the sender, never a stranger. A handle that is not one (gone,
     * blocked, stopped following since the list was read) is skipped, and
     * the answer is the same either way, so it tells the sender nothing
     * their own follower list does not; only when nobody is left is it 404.
     * Sending the same title to the same person again does nothing, even
     * after they dismissed it.
     */
    @Transactional
    public void recommend(AppUser user, List<String> handles, long titleId, String note) {
        long sender = active(user).userId();
        Title title = titles.findById(titleId).filter(t -> !t.isAdult()).orElseThrow(() ->
                new SocialException(HttpStatus.NOT_FOUND, SocialException.TITLE_NOT_FOUND, "No such title."));
        String cleanNote = note(note);
        Set<String> wanted = new java.util.LinkedHashSet<>();
        for (String handle : handles == null ? List.<String>of() : handles) {
            wanted.add(normalisedHandle(handle));
        }
        if (wanted.isEmpty() || wanted.size() > RECIPIENTS_MAX) {
            throw new SocialException(HttpStatus.BAD_REQUEST, SocialException.RECIPIENTS_INVALID,
                    "Choose 1 to " + RECIPIENTS_MAX + " people.");
        }
        Instant now = clock.instant();
        store.lockSender(sender);
        if (store.recommendationsSince(sender, now.minus(Duration.ofDays(1))) + wanted.size()
                > RECOMMENDATIONS_PER_DAY) {
            throw new SocialException(HttpStatus.TOO_MANY_REQUESTS, SocialException.TOO_MANY_RECOMMENDATIONS,
                    "Too many recommendations today. Please try again tomorrow.");
        }
        List<Long> recipients = new ArrayList<>();
        for (String handle : wanted) {
            store.byHandle(handle)
                    .filter(r -> r.userId() != sender
                            && "ACCEPTED".equals(store.followStatus(r.userId(), sender).orElse(null))
                            && !store.blocks(sender, r.userId()) && !store.blocks(r.userId(), sender))
                    .ifPresent(r -> recipients.add(r.userId()));
        }
        if (recipients.isEmpty()) {
            // The one 404: whether someone does not exist, has blocked the
            // sender or simply does not follow them is nobody's business.
            throw SocialException.notFound();
        }
        recipients.forEach(id -> store.recommend(sender, id, title.getId(), cleanNote, now));
    }

    /** The caller's recommendations, newest first, 50 a page. A hidden user still reads their own. */
    @Transactional(readOnly = true)
    public List<Received> recommendations(AppUser user, int page) {
        long viewer = participant(user).userId();
        List<SocialStore.Recommendation> received = store.received(viewer, PAGE_SIZE, offset(page));
        Map<Long, Title> byId = new HashMap<>();
        titles.findAllById(received.stream().map(SocialStore.Recommendation::titleId).toList())
                .forEach(t -> byId.put(t.getId(), t));
        Set<Long> owned = store.inLibrary(viewer, byId.keySet());
        return received.stream()
                .filter(r -> byId.containsKey(r.titleId()))
                .map(r -> new Received(r, byId.get(r.titleId()), owned.contains(r.titleId())))
                .toList();
    }

    // ---- likes on the caller's viewings (#186) ------------------------------

    /** One like on one of the caller's viewings, with who and which viewing. */
    public record LikeActivity(Entry person, WatchEvent viewing, Instant likedAt) {
    }

    /** Likes to a page of the caller's list. */
    static final int LIKES_PAGE = 20;

    /**
     * Likes on the caller's viewings, newest first: never from somebody a
     * moderator hid, who left Friends, or across a block either way. Only the
     * owner of a viewing learns who liked it; everyone else sees a count.
     */
    @Transactional(readOnly = true)
    public List<LikeActivity> likes(AppUser user, int page) {
        long owner = participant(user).userId();
        List<SocialStore.ReceivedLike> likes = store.likesReceived(owner, LIKES_PAGE,
                Math.max(0, Math.min(page, 1_000)) * LIKES_PAGE);
        if (likes.isEmpty()) {
            return List.of();
        }
        Map<Long, WatchEvent> byId = new HashMap<>();
        events.findWithTitlesByIdIn(likes.stream().map(SocialStore.ReceivedLike::eventId).toList())
                .forEach(e -> byId.put(e.getId(), e));
        Map<Long, Entry> people = new HashMap<>();
        entries(owner, likes.stream().map(SocialStore.ReceivedLike::person).distinct().toList())
                .forEach(e -> people.put(e.profile().userId(), e));
        return likes.stream()
                .filter(l -> byId.containsKey(l.eventId()))
                .map(l -> new LikeActivity(people.get(l.person().userId()), byId.get(l.eventId()), l.likedAt()))
                .toList();
    }

    /**
     * Clears the badge for likes made up to {@code through}, the newest the
     * app showed, so one made since keeps it; now when absent or later.
     */
    @Transactional
    public void likesSeen(AppUser user, Instant through) {
        Instant now = clock.instant();
        // Apps send millisecond times (iOS's generated client cuts them),
        // while likes are stored to the microsecond: without rounding up, the
        // newest like shown would stay "new" and keep the badge at 1.
        Instant mark = through == null ? now : through.truncatedTo(ChronoUnit.MILLIS).plusMillis(1);
        store.markLikesSeen(participant(user).userId(), mark.isAfter(now) ? now : mark);
    }

    /**
     * Who likes one of the caller's own feed cards: the whole binge, as the
     * count on it. Anybody else's viewing is the one 404.
     */
    @Transactional(readOnly = true)
    public List<Entry> likers(AppUser user, long viewingId) {
        long owner = participant(user).userId();
        if (store.viewingOwner(viewingId).filter(id -> id == owner).isEmpty()) {
            throw SocialException.notFound();
        }
        return entries(owner, store.likersOf(owner, card(viewingId, clock.instant().minus(WATCHING_WINDOW))));
    }

    /** Clears the badge for what the caller was shown: up to {@code throughId}, or everything when null. */
    @Transactional
    public void recommendationsSeen(AppUser user, Long throughId) {
        store.markRecommendationsSeen(participant(user).userId(), throughId, clock.instant());
    }

    /** Removes one from the caller's list; idempotent. */
    @Transactional
    public void dismiss(AppUser user, long id) {
        store.dismiss(participant(user).userId(), id, clock.instant());
    }

    /**
     * Reports a recommendation's sender, keeping what it said, and takes it
     * out of the caller's list. Reporting does not block, as with a profile.
     */
    @Transactional
    public void reportRecommendation(AppUser user, long id, ReportReason reason, String note) {
        long viewer = active(user).userId();
        SocialStore.Recommendation recommendation = store.received(viewer, id)
                .orElseThrow(() -> new SocialException(HttpStatus.NOT_FOUND, SocialException.RECOMMENDATION_NOT_FOUND,
                        "No such recommendation."));
        Instant now = clock.instant();
        if (store.reportsSince(viewer, now.minus(Duration.ofDays(1))) >= REPORTS_PER_DAY) {
            throw new SocialException(HttpStatus.TOO_MANY_REQUESTS, SocialException.TOO_MANY_REPORTS,
                    "Too many reports today. Please try again tomorrow.");
        }
        String cleanNote = note == null || note.isBlank() ? null : note.strip();
        String titleName = titles.findById(recommendation.titleId()).map(Title::getPrimaryTitle).orElse("?");
        String content = ("title " + recommendation.titleId() + " (" + titleName + ")"
                + (recommendation.note() == null ? "" : ": " + recommendation.note()));
        if (content.codePointCount(0, content.length()) > 500) {
            content = content.substring(0, content.offsetByCodePoints(0, 500));
        }
        SocialStore.Profile sender = recommendation.sender();
        if (store.report(viewer, sender, reason, cleanNote, "RECOMMENDATION", content, now)) {
            log.warn("social report filed: recommendation from @{} reported for {}", sender.handle(), reason);
        }
        store.dismiss(viewer, id, now);
    }

    /** A note as sent: one line, filtered, at most NOTE_MAX characters; blank is none. */
    private String note(String raw) {
        String value = oneLine(raw);
        if (value.isEmpty()) {
            return null;
        }
        if (value.codePointCount(0, value.length()) > NOTE_MAX) {
            throw new SocialException(HttpStatus.BAD_REQUEST, SocialException.NOTE_INVALID,
                    "A note is at most " + NOTE_MAX + " characters.");
        }
        // No links: a note is about the title, and a link is how spam and
        // scams travel (the guidelines say so).
        if (!acceptable(value)) {
            throw new SocialException(HttpStatus.BAD_REQUEST, SocialException.NOT_ALLOWED,
                    "That note is not allowed.");
        }
        return value;
    }

    /**
     * Format characters to remove: bidi overrides, zero-width spaces and the
     * like, which can fake a direction or hide a word from the filter. Except
     * a zero-width joiner between two emoji (after a skin tone too), which is
     * what makes one emoji of several (a family, a flag, "woman
     * technologist"); taking it out broke them into their parts. Between
     * letters it still goes, and so do tag characters (subdivision flags):
     * they can carry hidden text.
     */
    private static final java.util.regex.Pattern FORMAT = java.util.regex.Pattern.compile(
            "(\\p{IsExtended_Pictographic}(?:\\x{FE0F}|\\p{IsEmoji_Modifier})?\\x{200D})(?=\\p{IsExtended_Pictographic})"
                    + "|\\p{Cf}");

    /** {@code raw} without its format characters, joined emoji kept whole (see {@link #FORMAT}). */
    static String withoutFormat(String raw) {
        // A lookbehind over emoji, which are two chars each, misses some;
        // matching the emoji and its joiner and putting them back does not.
        return FORMAT.matcher(raw).replaceAll(m -> m.group(1) != null
                ? java.util.regex.Matcher.quoteReplacement(m.group(1)) : "");
    }

    /**
     * Text as others will see it on one line: format characters (bidi
     * overrides, zero-width spaces) out, control characters and line breaks
     * to spaces, runs of spaces collapsed.
     */
    static String oneLine(String raw) {
        return raw == null ? "" : withoutFormat(raw)
                .replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]", " ")
                .replaceAll("\\s+", " ").strip();
    }

    /** Whether text people wrote may be shown to others: past the word filter, and no links. */
    boolean acceptable(String text) {
        return filter.allows(text) && !LINK.matcher(text).find();
    }

    // ---- rules ------------------------------------------------------------

    private Optional<Own> own(long userId) {
        return store.profile(userId).map(p -> new Own(p, store.counts(userId, userId), store.requestCount(userId),
                p.guidelinesVersion() >= properties.guidelinesVersion(), store.unseenRecommendations(userId),
                store.unseenLikes(userId)));
    }

    void enabled() {
        if (!properties.enabled()) {
            throw new SocialException(HttpStatus.NOT_FOUND, SocialException.DISABLED,
                    "Social features are not available.");
        }
    }

    /** The caller's profile, which every action on other people needs. */
    SocialStore.Profile participant(AppUser user) {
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

    /**
     * The caller's profile, for actions that reach other people, which a
     * hidden user may not take.
     */
    SocialStore.Profile active(AppUser user) {
        SocialStore.Profile profile = participant(user);
        if (profile.hidden()) {
            throw hidden();
        }
        return profile;
    }

    static SocialException hidden() {
        return new SocialException(HttpStatus.FORBIDDEN, SocialException.HIDDEN,
                "A moderator has hidden this profile.");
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
            throw new SocialException(HttpStatus.FORBIDDEN, ProblemCode.CONNECTIONS_PRIVATE,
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
        return state(store.followStatus(follower, followee).orElse(null));
    }

    private static FollowState state(String status) {
        return switch (status == null ? "" : status) {
            case "ACCEPTED" -> FollowState.FOLLOWING;
            case "PENDING" -> FollowState.REQUESTED;
            default -> FollowState.NONE;
        };
    }

    private List<Entry> entries(long viewer, List<SocialStore.Profile> profiles) {
        Map<Long, String> outgoing = new HashMap<>();
        Map<Long, String> incoming = new HashMap<>();
        for (SocialStore.Edge edge : store.edges(viewer, profiles.stream().map(SocialStore.Profile::userId).toList())) {
            if (edge.followerId() == viewer) {
                outgoing.put(edge.followeeId(), edge.status());
            } else {
                incoming.put(edge.followerId(), edge.status());
            }
        }
        return profiles.stream()
                .map(p -> p.userId() == viewer
                        ? new Entry(p, FollowState.NONE, false, true)
                        : new Entry(p, state(outgoing.get(p.userId())),
                                "ACCEPTED".equals(incoming.get(p.userId())), false))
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
        if (reserved.contains(value) || reserved.contains(value.replace("_", "")) || impersonates(value)
                || !filter.allows(value)) {
            throw new SocialException(HttpStatus.BAD_REQUEST, SocialException.NOT_ALLOWED,
                    "That handle is not allowed.");
        }
        return value;
    }

    private String name(String raw) {
        // Control characters and line breaks out, runs of spaces collapsed:
        // a name is one line in a list, and must not be able to fake a second.
        // Format characters (bidi overrides, zero-width spaces) go entirely.
        // NFC, so "é" typed as e + accent is the same name, and the same word
        // to search, as "é" typed as one character.
        String value = raw == null ? "" : withoutFormat(java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFC))
                .replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]", " ")
                .replaceAll("\\s+", " ").strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > NAME_MAX) {
            // Code points, as the apps count them: an emoji is one or two,
            // whatever the font draws.
            throw new SocialException(HttpStatus.BAD_REQUEST, ProblemCode.NAME_INVALID,
                    "A name is 1 to " + NAME_MAX + " characters.");
        }
        if (impersonates(value) || !filter.allows(value)) {
            throw new SocialException(HttpStatus.BAD_REQUEST, SocialException.NOT_ALLOWED,
                    "That name is not allowed.");
        }
        return value;
    }

    private static boolean impersonates(String text) {
        String letters = ContentFilter.normalise(text).replaceAll("[^\\p{L}]", "");
        return IMPERSONATING.stream().anyMatch(letters::contains);
    }
}

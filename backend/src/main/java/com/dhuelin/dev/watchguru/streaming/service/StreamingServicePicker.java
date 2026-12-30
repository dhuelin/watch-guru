package com.dhuelin.dev.watchguru.streaming.service;

import com.dhuelin.dev.watchguru.streaming.domain.StreamingService;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The streaming services worth offering one person in a picker (#537).
 *
 * <p>The service table is everything the server has ever seen, from every
 * country anybody looked a title up in: well over a hundred, most of them sold
 * only somewhere else, and many of them the same service again. A picker of
 * all of them is a list nobody can find their service in. This keeps:
 * <ul>
 *   <li>the services TMDB lists in the person's own country, most prominent
 *       there first, which is how a person scans for theirs;</li>
 *   <li>without an add-on channel ("Paramount Plus Amazon Channel") when the
 *       country also lists the service itself: it is the same service bought
 *       through another store's account. A channel whose service is sold no
 *       other way there stays, or that service would vanish;</li>
 *   <li>without the ad tiers ("Netflix Standard with Ads"): the same service at
 *       another price;</li>
 *   <li>and the connections (Plex, Jellyfin, Emby, Trakt) at the end, which a
 *       viewing can come from. The apps leave them out of "My services".</li>
 * </ul>
 *
 * <p>Nothing is deleted. Offers and viewings that point at a service left out
 * here keep it; it is only not offered as a choice.
 */
@Service
public class StreamingServicePicker {

    private static final Logger log = LoggerFactory.getLogger(StreamingServicePicker.class);

    /**
     * TMDB names a resold channel after the service and then the store:
     * "Shudder Amazon Channel", "Paramount Plus Apple TV Channel",
     * "Starz Roku Premium Channel". The store alone ("Amazon Prime Video",
     * "Apple TV") does not match: it has no word "Channel" after it.
     */
    private static final Pattern ADD_ON_CHANNEL = Pattern.compile(
            "\\s+(amazon|apple tv|apple tv plus|roku premium|prime video|youtube)\\s+channels?$",
            Pattern.CASE_INSENSITIVE);

    /** "Netflix basic with Ads", "Amazon Prime Video with Ads". */
    private static final Pattern AD_TIER = Pattern.compile("\\bwith ads$", Pattern.CASE_INSENSITIVE);

    /**
     * The rows that are connections rather than services: the media servers
     * and Trakt, added by the migrations that brought them (V8, V9, V10,
     * V17). Never offered as a service.
     */
    static final Set<String> CONNECTIONS = Set.of("plex", "plex-account", "jellyfin", "emby", "trakt");

    /**
     * The connections a picker lists. Not "plex-account": that row is the
     * Plex sign-in link, and every Plex viewing is recorded under "plex", so
     * a second "Plex" would be a choice that matches nothing.
     */
    static final Set<String> LISTED_CONNECTIONS = Set.of("plex", "jellyfin", "emby", "trakt");

    /**
     * How long a country that could not be fetched, or that TMDB lists
     * nothing for, waits before it is asked about again. Without it every
     * open of a picker would be another request to TMDB.
     */
    static final Duration RETRY_AFTER = Duration.ofHours(24);

    private final StreamingServiceRepository services;
    private final AvailabilityService availability;
    private final Clock clock;

    /** When each country was last fetched on request; one machine, so in memory. */
    private final ConcurrentHashMap<String, Instant> attempts = new ConcurrentHashMap<>();

    public StreamingServicePicker(StreamingServiceRepository services,
                                  AvailabilityService availability,
                                  Clock clock) {
        this.services = services;
        this.availability = availability;
        this.clock = clock;
    }

    /**
     * The services for a picker in this country, most prominent first, the
     * connections last.
     *
     * <p>A country nobody has asked for yet is fetched now, once: the weekly
     * refresh only covers the countries users were in at the time, and a
     * person who just moved should not see an empty list until Monday. Only
     * one request fetches a country at a time, and a country that gave
     * nothing is not asked again for a day. Until it has a list, the answer
     * is every known service without the duplicates, the most prominent
     * anywhere first: longer than it should be, but never empty.
     *
     * @param region an upper-case ISO 3166-1 country
     */
    public List<StreamingService> forRegion(String region) {
        if (!services.hasRegion(region) && claim(region)) {
            try {
                availability.reconcileServices(region);
            } catch (RuntimeException e) {
                log.warn("Could not fetch the streaming services for {}: {}", region, e.toString());
            }
        }

        List<StreamingService> listed = services.findListedIn(region);
        if (listed.isEmpty()) {
            listed = services.findAllRanked();
        }
        List<StreamingService> picked = new ArrayList<>(withoutDuplicates(listed.stream()
                .filter(service -> !CONNECTIONS.contains(service.getSlug()))
                .toList()));

        services.findBySlugIn(LISTED_CONNECTIONS).stream()
                .sorted(Comparator.comparing(StreamingService::getName))
                .forEach(picked::add);
        return picked;
    }

    /**
     * The services to filter one person's history by (#550): those of a
     * picker in their country, and after them every other one a viewing of
     * theirs has. That can be another country's service, an add-on channel or
     * an ad tier: a sync from abroad, or a year before they moved.
     */
    public List<StreamingService> forHistory(String region, long userId) {
        List<StreamingService> picked = new ArrayList<>(forRegion(region));
        Set<Long> offered = picked.stream().map(StreamingService::getId).collect(Collectors.toSet());
        services.findUsedBy(userId).stream()
                .filter(service -> !offered.contains(service.getId()))
                .forEach(picked::add);
        return picked;
    }

    /** Forgets every attempt, so a test starts from "never fetched". */
    void forgetAttempts() {
        attempts.clear();
    }

    /** Whether this request is the one to fetch the country; at most one a day. */
    private boolean claim(String region) {
        Instant now = clock.instant();
        boolean[] won = {false};
        attempts.compute(region, (key, last) -> {
            if (last == null || !last.plus(RETRY_AFTER).isAfter(now)) {
                won[0] = true;
                return now;
            }
            return last;
        });
        return won[0];
    }

    /**
     * The list without ad tiers, and without add-on channels whose service
     * the same list carries itself.
     */
    static List<StreamingService> withoutDuplicates(List<StreamingService> listed) {
        Set<String> names = listed.stream()
                .map(service -> nameKey(service.getName()))
                .collect(Collectors.toSet());
        return listed.stream()
                .filter(service -> !isAdTier(service.getName()))
                .filter(service -> {
                    String base = channelBase(service.getName());
                    return base == null || !names.contains(nameKey(base));
                })
                .toList();
    }

    /** Whether a name is an ad-supported tier of another service. */
    static boolean isAdTier(String name) {
        return name != null && AD_TIER.matcher(name.strip()).find();
    }

    /**
     * The service an add-on channel resells ("Paramount Plus" for
     * "Paramount Plus Amazon Channel"), or null when the name is no channel.
     */
    static String channelBase(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = name.strip();
        Matcher channel = ADD_ON_CHANNEL.matcher(trimmed);
        return channel.find() ? trimmed.substring(0, channel.start()).strip() : null;
    }

    /**
     * A name reduced to what tells services apart, so "Paramount+" and
     * "Paramount Plus" are one: TMDB writes both.
     */
    static String nameKey(String name) {
        return name.toLowerCase(Locale.ROOT)
                .replace("+", "plus")
                .replaceAll("[^\\p{L}\\p{N}]", "");
    }
}

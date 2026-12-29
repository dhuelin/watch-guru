package com.dhuelin.dev.watchguru.streaming.service;

import com.dhuelin.dev.watchguru.streaming.domain.StreamingService;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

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
 *   <li>without the add-on channels ("Paramount Plus Amazon Channel"): the
 *       same service bought through another store's account, which TMDB
 *       lists once per store. Somebody who subscribes to Paramount+ looks for
 *       Paramount+, not for which shop they pay through;</li>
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
            "\\s(amazon|apple tv|apple tv plus|roku premium|prime video|youtube)\\s+channels?$",
            Pattern.CASE_INSENSITIVE);

    /** "Netflix basic with Ads", "Amazon Prime Video with Ads". */
    private static final Pattern AD_TIER = Pattern.compile("\\bwith ads$", Pattern.CASE_INSENSITIVE);

    /**
     * The rows that are connections rather than services: the media servers
     * and Trakt, added by the migrations that brought them (V8, V9, V10,
     * V17). Plex is there twice, once for its webhook and once for signing in.
     */
    static final Set<String> CONNECTIONS = Set.of("plex", "plex-account", "jellyfin", "emby", "trakt");

    private final StreamingServiceRepository services;
    private final AvailabilityService availability;

    public StreamingServicePicker(StreamingServiceRepository services, AvailabilityService availability) {
        this.services = services;
        this.availability = availability;
    }

    /**
     * The services for a picker in this country, most prominent first, the
     * connections last.
     *
     * <p>A country nobody has asked for yet is fetched now, once: the weekly
     * refresh only covers the countries users were in at the time, and a
     * person who just moved should not see an empty list until Monday. If
     * that fetch fails, the answer is every known service without the
     * duplicates, by name: longer than it should be, but never empty.
     *
     * @param region an upper-case ISO 3166-1 country
     */
    public List<StreamingService> forRegion(String region) {
        if (!services.hasRegion(region)) {
            try {
                availability.reconcileServices(region);
            } catch (RuntimeException e) {
                log.warn("Could not fetch the streaming services for {}: {}", region, e.toString());
            }
        }

        List<StreamingService> picked = new ArrayList<>();
        List<StreamingService> listed = services.findListedIn(region);
        if (listed.isEmpty()) {
            services.findAll().stream()
                    .filter(service -> !CONNECTIONS.contains(service.getSlug()))
                    .sorted(Comparator.comparing(service -> service.getName().toLowerCase(Locale.ROOT)))
                    .forEach(picked::add);
        } else {
            picked.addAll(listed);
        }
        picked.removeIf(service -> isDuplicate(service.getName()));

        services.findBySlugIn(CONNECTIONS).stream()
                .sorted(Comparator.comparing(StreamingService::getName))
                .forEach(picked::add);
        return picked;
    }

    /** Whether a name is an add-on channel or an ad tier of another service. */
    static boolean isDuplicate(String name) {
        if (name == null) {
            return false;
        }
        String trimmed = name.strip();
        return ADD_ON_CHANNEL.matcher(trimmed).find() || AD_TIER.matcher(trimmed).find();
    }
}

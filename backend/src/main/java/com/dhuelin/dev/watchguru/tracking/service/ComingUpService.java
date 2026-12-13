package com.dhuelin.dev.watchguru.tracking.service;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.streaming.domain.OfferType;
import com.dhuelin.dev.watchguru.streaming.domain.TitleAvailability;
import com.dhuelin.dev.watchguru.streaming.repository.TitleAvailabilityRepository;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.EpisodeWatchRepository;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The release calendar: episodes of the series in someone's library that air
 * in a window of days.
 *
 * <p>Dates only. TMDB, where the catalogue comes from, records the day an
 * episode airs and not the hour, so the calendar says "Thursday" and never
 * invents a time.
 *
 * <p>Where to watch is read from availability already cached for the user's
 * region, never fetched here: a calendar of forty series must not become
 * forty calls to the provider. A series nobody has opened in that region yet
 * simply shows no service.
 */
@Service
public class ComingUpService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ComingUpService.class);

    /** The widest window one request may ask for: a month view plus the weeks around it, with room. */
    public static final int MAX_DAYS = 200;

    /** More than any real library airs in {@link #MAX_DAYS}; a bound so a pathological one stays cheap. */
    static final int MAX_EPISODES = 3000;

    /** Offers worth naming on a calendar row, best first: what the user can already watch. */
    private static final List<OfferType> NAMED_OFFERS = List.of(OfferType.FLATRATE, OfferType.FREE, OfferType.ADS);

    /** How far ahead a request that names no end looks. */
    static final int DEFAULT_DAYS = 90;

    private final EpisodeRepository episodes;
    private final TitleAvailabilityRepository availability;
    private final EpisodeWatchRepository watches;
    private final Clock clock;

    public ComingUpService(EpisodeRepository episodes, TitleAvailabilityRepository availability,
                           EpisodeWatchRepository watches, Clock clock) {
        this.episodes = episodes;
        this.availability = availability;
        this.watches = watches;
        this.clock = clock;
    }

    /**
     * Episodes airing from {@code from} to {@code to}, both inclusive, in
     * calendar order.
     *
     * @param from null for today in the user's own time zone, which is where
     *             "tonight" is
     * @param to   null for {@value #DEFAULT_DAYS} days after {@code from}
     * @throws IllegalArgumentException when the window is backwards or wider
     *                                  than {@link #MAX_DAYS}
     */
    @Transactional(readOnly = true)
    public List<ComingUp> forUser(AppUser user, LocalDate from, LocalDate to) {
        if (from == null) {
            from = LocalDate.now(clock.withZone(user.zone()));
        }
        if (to == null) {
            to = from.plusDays(DEFAULT_DAYS);
        }
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("'to' is before 'from'");
        }
        if (ChronoUnit.DAYS.between(from, to) > MAX_DAYS) {
            throw new IllegalArgumentException("At most " + MAX_DAYS + " days at a time");
        }

        List<Episode> airing = episodes.findInLibraryAiringBetween(user.getId(), from, to, Limit.of(MAX_EPISODES));
        if (airing.isEmpty()) {
            return List.of();
        }
        if (airing.size() == MAX_EPISODES) {
            log.warn("Coming up for user {} hit the cap of {} episodes; the window was cut short",
                    user.getId(), MAX_EPISODES);
        }

        Set<Long> titleIds = new LinkedHashSet<>();
        airing.forEach(e -> titleIds.add(e.getTitle().getId()));
        Map<Long, String> services = serviceNames(titleIds, user.getRegion());
        // One query for the whole window, so a week of past episodes can show their tick.
        Set<Long> watched = watches.findWatchedAmong(user.getId(), airing.stream().map(Episode::getId).toList());

        return airing.stream()
                .map(e -> new ComingUp(e, kindOf(e), services.get(e.getTitle().getId()), watched.contains(e.getId())))
                .toList();
    }

    /**
     * What makes an episode worth a badge.
     *
     * <p>A premiere is read from the numbering, which is certain. A finale is
     * read only from TMDB's own label: guessing it from the highest episode
     * number would call the second episode of a season a finale whenever only
     * two had been announced, which is most new seasons.
     */
    static Kind kindOf(Episode episode) {
        if (episode.getEpisodeNumber() == 1) {
            return episode.getSeasonNumber() == 1 ? Kind.SERIES_PREMIERE : Kind.SEASON_PREMIERE;
        }
        if ("finale".equals(episode.getEpisodeType())) {
            return Kind.SEASON_FINALE;
        }
        if ("mid_season".equals(episode.getEpisodeType())) {
            return Kind.MID_SEASON_FINALE;
        }
        return Kind.EPISODE;
    }

    /**
     * One service per series, the one most worth naming: included in a
     * subscription before free with ads, and alphabetical among equals so the
     * same series does not change service between two loads.
     */
    private Map<Long, String> serviceNames(Set<Long> titleIds, String region) {
        Map<Long, TitleAvailability> best = new HashMap<>();
        Comparator<TitleAvailability> order = Comparator
                .comparingInt((TitleAvailability a) -> NAMED_OFFERS.indexOf(a.getOfferType()))
                .thenComparing(a -> a.getStreamingService().getName(), String.CASE_INSENSITIVE_ORDER);
        for (TitleAvailability offer : availability.findByTitleIdInAndRegion(titleIds, region)) {
            if (!NAMED_OFFERS.contains(offer.getOfferType())) {
                continue;
            }
            best.merge(offer.getTitle().getId(), offer, (a, b) -> order.compare(a, b) <= 0 ? a : b);
        }
        Map<Long, String> names = new HashMap<>();
        best.forEach((titleId, offer) -> names.put(titleId, offer.getStreamingService().getName()));
        return names;
    }

    public enum Kind {
        EPISODE,
        /** Episode one of season one. */
        SERIES_PREMIERE,
        /** Episode one of a later season. */
        SEASON_PREMIERE,
        MID_SEASON_FINALE,
        SEASON_FINALE
    }

    /**
     * @param serviceName null when no cached offer in the user's region says where it streams
     * @param watched     the user has the episode in their watch history
     */
    public record ComingUp(Episode episode, Kind kind, String serviceName, boolean watched) {
    }
}

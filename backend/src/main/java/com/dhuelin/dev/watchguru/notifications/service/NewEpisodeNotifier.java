package com.dhuelin.dev.watchguru.notifications.service;

import com.dhuelin.dev.watchguru.api.dto.ImageUrls;
import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.translation.TranslationStore;
import com.dhuelin.dev.watchguru.config.NotificationProperties;
import com.dhuelin.dev.watchguru.notifications.domain.DeviceToken;
import com.dhuelin.dev.watchguru.notifications.repository.DeviceTokenRepository;
import com.dhuelin.dev.watchguru.notifications.repository.NotificationDeliveryRepository;
import com.dhuelin.dev.watchguru.notifications.repository.NotificationPreferenceRepository;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.EpisodeWatchRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Tells people about episodes of series they follow.
 *
 * <p>The scan runs often and sends rarely. Everything that decides whether a
 * particular user hears anything -- their global switch, their per-series
 * mutes, the hour where they are, how many pushes they have already had today,
 * and what they have already been told -- is checked here rather than at the
 * point of sending, so a user in the wrong time zone costs one cheap query
 * instead of a push.
 */
@Service
public class NewEpisodeNotifier {

    private static final Logger log = LoggerFactory.getLogger(NewEpisodeNotifier.class);

    /**
     * The statuses that mean "I am following this".
     *
     * <p>Watched is one of them (#401): finishing every episode there is so
     * far is how following a running series looks between seasons, and the
     * people who are caught up are the ones a new episode is news for. For
     * them only an episode that aired after they finished counts, and only
     * of a series they tracked here; see {@link #announcementsFor}.
     */
    private static final List<WatchStatus> FOLLOWED =
            List.of(WatchStatus.WATCHING, WatchStatus.WATCHLIST, WatchStatus.COMPLETED);

    private static final String ENGLISH = "en";

    private final AppUserRepository users;
    private final WatchlistItemRepository watchlist;
    private final EpisodeRepository episodes;
    private final EpisodeWatchRepository episodeWatches;
    private final DeviceTokenRepository devices;
    private final NotificationPreferenceRepository preferences;
    private final NotificationDeliveryRepository deliveries;
    private final NotificationDeliveryRecorder recorder;
    private final ImageUrls images;
    private final TranslationStore translations;
    private final PushSender push;
    private final NotificationProperties properties;
    private final Clock clock;

    public NewEpisodeNotifier(AppUserRepository users,
                              WatchlistItemRepository watchlist,
                              EpisodeRepository episodes,
                              EpisodeWatchRepository episodeWatches,
                              DeviceTokenRepository devices,
                              NotificationPreferenceRepository preferences,
                              NotificationDeliveryRepository deliveries,
                              NotificationDeliveryRecorder recorder,
                              ImageUrls images,
                              TranslationStore translations,
                              PushSender push,
                              NotificationProperties properties,
                              Clock clock) {
        this.users = users;
        this.watchlist = watchlist;
        this.episodes = episodes;
        this.episodeWatches = episodeWatches;
        this.devices = devices;
        this.preferences = preferences;
        this.deliveries = deliveries;
        this.recorder = recorder;
        this.images = images;
        this.translations = translations;
        this.push = push;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Scans one user and sends what is due.
     *
     * @return how many notifications were sent
     */
    @Transactional
    public int scanUser(Long userId) {
        if (!properties.enabled()) {
            return 0;
        }
        // Locked, so two workers cannot both find the same room under the
        // daily cap and both fill it. The lock is held for the whole scan,
        // sending included: the scan is hourly and per user, so the only
        // thing it ever waits for is another run of itself.
        //
        // Hibernate renders PESSIMISTIC_WRITE on Postgres as FOR NO KEY
        // UPDATE, which is what makes this safe to hold across the nested
        // claim transaction: that transaction inserts rows referencing this
        // user, and the foreign-key check takes a KEY SHARE lock on this very
        // row. FOR UPDATE would block it, and the outer transaction would then
        // be waiting on a transaction that is waiting on it. FOR NO KEY UPDATE
        // does not conflict with KEY SHARE, so it does not.
        AppUser user = users.findByIdForUpdate(userId).orElse(null);
        if (user == null || !user.isNotificationsEnabled()) {
            return 0;
        }

        ZonedDateTime local = ZonedDateTime.now(clock).withZoneSameInstant(user.zone());
        if (!quietHours().allows(local.toLocalTime())) {
            return 0;
        }

        int remaining = properties.dailyCap()
                - (int) deliveries.countNotificationsSince(
                        userId, local.toLocalDate().atStartOfDay(user.zone()).toInstant());
        if (remaining <= 0) {
            return 0;
        }

        List<EpisodeAnnouncement> due = announcementsFor(user, local.toLocalDate());
        if (due.isEmpty()) {
            return 0;
        }

        // Only those a message can reach. Asked before anything is claimed:
        // an episode nobody could be told about has not been announced.
        List<DeviceToken> registered = devices.findByUserId(userId).stream()
                .filter(device -> push.reaches(device.getPlatform()))
                .toList();
        if (registered.isEmpty()) {
            return 0;
        }

        int sent = 0;
        for (EpisodeAnnouncement announcement : due) {
            if (sent >= remaining) {
                // Over the cap. Nothing is claimed for what is left, so it is
                // announced tomorrow rather than lost -- as long as it is
                // still inside the lookback window, which is what that window
                // is for.
                break;
            }
            UUID batch;
            try {
                batch = recorder.claim(user, announcement.episodes());
            } catch (DataIntegrityViolationException e) {
                // Another scan claimed these first: already announced.
                log.debug("Already announced {} to user {}", announcement.titleName(), userId);
                continue;
            }

            boolean delivered;
            try {
                delivered = deliver(registered, announcement);
            } catch (RuntimeException e) {
                // A real APNs or FCM client will throw as readily as it
                // returns a failure, and an exception here would leave the
                // claim committed and the episode announced forever.
                log.warn("Push failed for user {}: {}", userId, e.toString());
                delivered = false;
            }

            if (delivered) {
                sent++;
            } else {
                // Nothing accepted it. Give the claim back, or this episode is
                // marked announced forever and the user never hears about it.
                recorder.release(batch);
            }
        }
        return sent;
    }

    /**
     * Sends to every device, and says whether any of them took it.
     *
     * <p>A dead token is not a failure to deliver -- that device is gone, and
     * the announcement is not owed to it. Only a transient failure on every
     * remaining device means nobody was told.
     */
    private boolean deliver(List<DeviceToken> registered, EpisodeAnnouncement announcement) {
        Map<String, PushMessage> messages = new HashMap<>();
        boolean delivered = false;

        for (DeviceToken device : registered) {
            PushMessage message = messages.computeIfAbsent(
                    device.getLanguage() == null ? ENGLISH : device.getLanguage(),
                    language -> messageIn(language, announcement));
            PushSender.Result result = push.send(device, message);
            switch (result) {
                case DELIVERED -> delivered = true;
                case TOKEN_INVALID ->
                    // The app is gone from that device. Keeping the row would
                    // mean calling the push service about it forever.
                        recorder.forget(device);
                case TEMPORARY_FAILURE -> {
                    // Nothing to do per device; the caller decides once it
                    // knows whether any other device took it.
                }
            }
        }
        return delivered;
    }

    /**
     * The message with the names the catalogue has in this language. What it
     * has, and no more: a scan does not ask the provider for a translation.
     */
    private PushMessage messageIn(String language, EpisodeAnnouncement announcement) {
        if (ENGLISH.equals(language)) {
            return announcement.toMessage();
        }
        Long episodeId = announcement.firstEpisode().getId();
        TranslationStore.TitleText series = translations.title(announcement.titleId(), language).orElse(null);
        TranslationStore.Text episode = translations.episodes(List.of(episodeId), language).get(episodeId);
        return announcement.toMessage(language,
                series == null ? null : series.name(), episode == null ? null : episode.name());
    }

    /**
     * What this user should be told about today, one entry per series.
     *
     * <p>An episode the person has already watched is never news: a media
     * server sync can tick it before the hourly scan gets to it.
     *
     * <p>A series under Watched is announced by the line Up Next draws
     * ({@link EpisodeRepository#findNewEpisodesOfWatchedSeries}), so the two
     * agree about which series came back: only an episode that aired after
     * the day it was finished, and only when somebody ticked episodes of it
     * here. One they swiped as seen and never tracked stays quiet.
     */
    private List<EpisodeAnnouncement> announcementsFor(AppUser user, LocalDate today) {
        // Series id to the day it was finished; null while it is not Watched.
        Map<Long, LocalDate> followed = new HashMap<>();
        for (WatchlistItemRepository.FollowedSeries series
                : watchlist.findSeriesByStatusIn(user.getId(), FOLLOWED)) {
            LocalDate finished = null;
            if (series.getStatus() == WatchStatus.COMPLETED) {
                Instant at = series.getCompletedAt() != null ? series.getCompletedAt() : series.getAddedAt();
                finished = at.atZone(ZoneOffset.UTC).toLocalDate();
            }
            followed.put(series.getTitleId(), finished);
        }
        followed.keySet().removeAll(preferences.findMutedTitleIds(user.getId()));
        if (followed.isEmpty()) {
            return List.of();
        }

        List<Episode> aired = episodes.findAiredBetween(
                followed.keySet(), today.minusDays(properties.lookbackDays()), today);
        if (aired.isEmpty()) {
            return List.of();
        }

        List<Long> airedIds = aired.stream().map(Episode::getId).toList();
        Set<Long> alreadyTold = deliveries.findNotifiedEpisodeIds(user.getId(), airedIds);
        Set<Long> alreadyWatched = episodeWatches.findWatchedAmong(user.getId(), airedIds);
        // Asked only about the Watched series with something in the window.
        Set<Long> finishedWithNews = new HashSet<>();
        for (Episode episode : aired) {
            if (followed.get(episode.getTitle().getId()) != null) {
                finishedWithNews.add(episode.getTitle().getId());
            }
        }
        Set<Long> tracked = finishedWithNews.isEmpty()
                ? Set.of()
                : episodeWatches.findTitleIdsWithWatches(user.getId(), finishedWithNews);

        // LinkedHashMap: the repository returns air-date order, so the series
        // whose episode landed first is the first one announced -- which is
        // what the daily cap should be spent on.
        Map<Long, List<Episode>> byTitle = new LinkedHashMap<>();
        for (Episode episode : aired) {
            Long titleId = episode.getTitle().getId();
            LocalDate finished = followed.get(titleId);
            boolean news = !alreadyTold.contains(episode.getId())
                    && !alreadyWatched.contains(episode.getId())
                    && (finished == null
                            || (tracked.contains(titleId) && episode.getAirDate().isAfter(finished)));
            if (news) {
                byTitle.computeIfAbsent(titleId, id -> new ArrayList<>()).add(episode);
            }
        }

        List<EpisodeAnnouncement> announcements = new ArrayList<>();
        for (Map.Entry<Long, List<Episode>> entry : byTitle.entrySet()) {
            List<Episode> group = entry.getValue();
            announcements.add(new EpisodeAnnouncement(
                    entry.getKey(),
                    group.getFirst().getTitle().getPrimaryTitle(),
                    group,
                    images.still(group.getFirst().getStillPath())));
        }
        return announcements;
    }

    private QuietHours quietHours() {
        return new QuietHours(properties.quietFrom(), properties.quietUntil());
    }
}

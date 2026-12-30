package com.dhuelin.dev.watchguru.notifications.service;

import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.notifications.domain.DevicePlatform;
import com.dhuelin.dev.watchguru.notifications.domain.DeviceToken;
import com.dhuelin.dev.watchguru.notifications.domain.NotificationPreference;
import com.dhuelin.dev.watchguru.notifications.repository.DeviceTokenRepository;
import com.dhuelin.dev.watchguru.notifications.repository.NotificationPreferenceRepository;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;

/** Device registration and the notification settings screen. */
@Service
public class NotificationSettingsService {

    private static final Logger log = LoggerFactory.getLogger(NotificationSettingsService.class);

    /** Phones and tablets one account is notified on; nobody uses more. */
    public static final int MAX_DEVICES = 10;

    private final DeviceTokenRepository devices;
    private final NotificationPreferenceRepository preferences;
    private final TitleRepository titles;
    private final AppUserRepository users;
    private final PushSender push;

    public NotificationSettingsService(DeviceTokenRepository devices,
                                       NotificationPreferenceRepository preferences,
                                       TitleRepository titles,
                                       AppUserRepository users,
                                       PushSender push) {
        this.devices = devices;
        this.preferences = preferences;
        this.titles = titles;
        this.users = users;
        this.push = push;
    }

    /**
     * Records where to push to, or refreshes a token already known.
     *
     * <p>A token already registered to somebody else moves to this user rather
     * than being rejected or duplicated: that is a phone handed on, or a shared
     * tablet, and the person who signed in last is the one whose episodes
     * should appear on the lock screen. Leaving the old row would push one
     * user's viewing habits to another's device.
     */
    @Transactional
    public void register(AppUser user, String token, DevicePlatform platform) {
        register(user, token, platform, null, null);
    }

    /**
     * As above, and takes the device's time zone while it is talking.
     *
     * <p>This is the only place the server learns where somebody is. An
     * account starts on UTC and no other endpoint sets the zone, so without
     * this every user's quiet hours are Greenwich's -- which is 3am for a good
     * part of the world. An unparseable zone is ignored rather than rejected:
     * the registration is what matters, and a bad zone leaves the previous
     * one, which is no worse than before the call.
     *
     * @param language the language the app shows, for the text of what is
     *                 pushed to it; null for English
     */
    @Transactional
    public void register(AppUser user, String token, DevicePlatform platform, String timeZone, String language) {
        applyTimeZone(user, timeZone);

        DeviceToken existing = devices.findByToken(token).orElse(null);
        if (existing == null) {
            DeviceToken device = new DeviceToken(user, token, platform);
            device.setLanguage(language);
            devices.save(device);
            keepNewest(user);
            return;
        }
        existing.setUser(user);
        existing.setPlatform(platform);
        existing.setLanguage(language);
        existing.setLastSeenAt(Instant.now());
        devices.save(existing);
        // It may have come from another account.
        keepNewest(user);
    }

    /**
     * Every notice goes to each device on the list, so a client that made up
     * a token at each launch would turn one into thousands of calls and get
     * the sender throttled for everybody (#478).
     */
    private void keepNewest(AppUser user) {
        int dropped = devices.deleteAllButNewest(user.getId(), MAX_DEVICES);
        if (dropped > 0) {
            log.info("Dropped {} device(s) of user {} past the newest {}", dropped, user.getId(), MAX_DEVICES);
        }
    }

    private void applyTimeZone(AppUser user, String timeZone) {
        if (timeZone == null || timeZone.isBlank() || timeZone.equals(user.getTimeZone())) {
            return;
        }
        try {
            user.setTimeZone(ZoneId.of(timeZone).getId());
            users.save(user);
        } catch (DateTimeException e) {
            log.debug("Ignoring unknown time zone \"{}\" from a device registration", timeZone);
        }
    }

    /**
     * Forgets one of this user's devices, on sign-out or when they turn
     * notifications off on that device.
     *
     * <p>Scoped to the caller. A token is a bearer-ish string that another
     * user could plausibly learn, and deleting by token alone would let them
     * silence somebody else's phone.
     */
    @Transactional
    public void unregister(AppUser user, String token) {
        devices.deleteByUserIdAndToken(user.getId(), token);
    }

    @Transactional(readOnly = true)
    public Responses.NotificationSettingsResponse settings(AppUser user) {
        List<Responses.SeriesNotificationResponse> series = preferences.findByUserId(user.getId()).stream()
                .map(p -> new Responses.SeriesNotificationResponse(
                        p.getTitle().getId(), p.getTitle().getPrimaryTitle(), p.isNewEpisodes()))
                .toList();
        List<DevicePlatform> reached = Arrays.stream(DevicePlatform.values()).filter(push::reaches).toList();
        return new Responses.NotificationSettingsResponse(
                user.isNotificationsEnabled(), series, devices.findByUserId(user.getId()).size(), reached);
    }

    @Transactional
    public Responses.NotificationSettingsResponse setEnabled(AppUser user, boolean enabled) {
        user.setNotificationsEnabled(enabled);
        return settings(users.save(user));
    }

    /**
     * Sets, or clears, what this user has said about one series.
     *
     * <p>Turning a series back on deletes the row rather than storing true:
     * the default is to notify, so an explicit "yes" and no row at all mean
     * the same thing, and keeping both would leave two ways to express one
     * state.
     */
    @Transactional
    public Responses.NotificationSettingsResponse setSeries(AppUser user, Long titleId, boolean newEpisodes) {
        Title title = titles.findById(titleId)
                .orElseThrow(() -> NotFoundException.of("Title", titleId));

        NotificationPreference existing = preferences.findByUserIdAndTitleId(user.getId(), titleId).orElse(null);
        if (newEpisodes) {
            if (existing != null) {
                preferences.delete(existing);
            }
        } else if (existing == null) {
            preferences.save(new NotificationPreference(user, title, false));
        } else {
            existing.setNewEpisodes(false);
            preferences.save(existing);
        }
        return settings(user);
    }
}

package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.api.dto.Requests;
import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.common.WatchedDates;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchOrigin;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.lists.ListStore;
import com.dhuelin.dev.watchguru.tracking.repository.EpisodeWatchRepository;
import com.dhuelin.dev.watchguru.tracking.repository.UnwatchedMarkRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import com.dhuelin.dev.watchguru.tracking.service.SameViewing;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

/**
 * Writes one imported row, in a transaction of its own.
 *
 * <p>A separate bean from {@link ImportService} for a mechanical reason rather
 * than a tidiness one: a call from one method of a bean to another goes
 * straight to the object and never through the proxy, so an {@code importOne}
 * living next to the loop that calls it would not be transactional at all.
 * Each row needs its own transaction so that a row which cannot be written
 * fails alone instead of taking the other three hundred with it.
 */
@Service
public class ImportWriter {

    /**
     * Import rows are dates; watch events are instants.
     *
     * <p>Midday, in the user's own zone. Midnight would land on the previous
     * evening for anybody west of Greenwich; midday in UTC would land on the
     * next day for anybody at UTC+13, which is a real place with a real date
     * line. Midday where they are is the only reading that puts an imported
     * row on the day the file says.
     */
    private static final LocalTime IMPORTED_TIME_OF_DAY = LocalTime.NOON;

    private final WatchlistService watchlist;
    private final WatchlistItemRepository items;
    private final TitleRepository titles;
    private final EpisodeRepository episodes;
    private final ListStore lists;
    private final SameViewing sameViewing;
    private final WatchEventRepository watchEvents;
    private final UnwatchedMarkRepository unwatched;
    private final EpisodeWatchRepository episodeWatches;
    private final Clock clock;

    public ImportWriter(WatchlistService watchlist,
                        WatchlistItemRepository items,
                        TitleRepository titles,
                        EpisodeRepository episodes,
                        ListStore lists,
                        SameViewing sameViewing,
                        WatchEventRepository watchEvents,
                        UnwatchedMarkRepository unwatched,
                        EpisodeWatchRepository episodeWatches,
                        Clock clock) {
        this.sameViewing = sameViewing;
        this.watchEvents = watchEvents;
        this.unwatched = unwatched;
        this.episodeWatches = episodeWatches;
        this.watchlist = watchlist;
        this.items = items;
        this.titles = titles;
        this.episodes = episodes;
        this.lists = lists;
        this.clock = clock;
    }

    /**
     * @return whether the row added anything: a viewing, a Watchlist entry or
     *         a place on a list. False for a row whose viewing another source
     *         already has (#409) or the person removed (#479), even where its
     *         rating was taken
     * @throws org.springframework.dao.DataIntegrityViolationException if this
     *         row has already been imported -- the unique index on (user,
     *         origin, origin_ref) is what makes a repeated import a no-op
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean write(AppUser user, MatchedRow row) {
        Title title = titles.findById(row.titleId()).orElse(null);
        if (title == null) {
            return false;
        }

        String listName = row.row().listName();
        if (listName != null) {
            return addToList(user, listName, title);
        }

        // Before anything is asked: what somebody else is just recording about
        // this title must count here (#499).
        items.lockPlace(user.getId(), title.getId());

        if (row.row().isWatchlistOnly()) {
            // Something the user meant to watch: a library entry and nothing
            // else. A title already in the library keeps whatever state it
            // has -- "want to watch" from an old export must not demote
            // something they have since finished.
            if (items.findByUserIdAndTitleId(user.getId(), title.getId()).isPresent()) {
                return false;
            }
            WatchlistItem fresh = new WatchlistItem(user, title, WatchStatus.WATCHLIST);
            fresh.setOrigin(WatchOrigin.FILE_IMPORT);
            fresh.setOriginRef(row.row().sourceRef());
            items.save(fresh);
            return true;
        }

        // Checked before anything is written. An episode row whose episode
        // was never resolved used to create the library entry and apply its
        // rating on the way to returning false, so a row the import reported
        // as skipped had still changed the library.
        if (row.episodeId() == null && row.row().isEpisode()) {
            return false;
        }

        Episode episode = null;
        if (row.episodeId() != null) {
            episode = episodes.findById(row.episodeId()).orElse(null);
            // The two ids arrive from the client independently, and nothing
            // upstream ties them together. An unchecked pair would put title A
            // in the library and a watch event on episode B -- advancing a
            // series the user never mentioned.
            if (episode == null || !episode.getTitle().getId().equals(title.getId())) {
                throw new IllegalArgumentException(
                        "episode " + row.episodeId() + " does not belong to title " + title.getId());
            }
        }

        // In turn with a change the person makes at this moment, such as a
        // rating, which would otherwise fail the row or be written over (#500).
        WatchlistItem held = items.findByUserIdAndTitleId(user.getId(), title.getId())
                .filter(items::lockAndRefresh).orElse(null);

        if (episode == null && title.getTitleType() == TitleType.TV_SERIES) {
            return writeSeries(user, title, held, row.row());
        }

        // A file is history, and most of it is often here already: synced
        // from a service, ticked by hand, or brought by another tracker's
        // file. A file only fills gaps (#409). Asked before the library entry
        // is made: a row that adds no viewing must not add the title either,
        // or something watched and since removed would come back on the
        // Watchlist. Its rating still counts where the title is kept.
        if (sameViewing.inAFile(user.getId(), title.getId(), episode == null ? null : episode.getId(),
                row.row().sourceRef())) {
            if (held != null) {
                applyRating(held, row.row().rating());
            }
            return false;
        }

        // Not every file's dates are checked when it is read, and the rows
        // come back from the app (#611). Reported as a row not written.
        if (row.row().watchedAt() != null && WatchedDates.stillToCome(row.row().watchedAt(), clock)) {
            throw new IllegalArgumentException("watched on a day still to come: " + row.row().watchedAt());
        }

        // What the person unwatched stays so, as with a sync (#187): the same
        // file, or a newer one from the same tracker, brings the viewing they
        // removed once more. A row without a date is one of those too, however
        // late the file is read (#479). Not while it is Watched without
        // a viewing, set so again since: then the first row with a date gives
        // that its day.
        boolean withoutADay = row.row().watchedAt() != null && (episode != null
                ? episodeWatches.findByUserIdAndEpisodeId(user.getId(), episode.getId())
                        .filter(watch -> watch.getWatchedAt() == null).isPresent()
                : held != null && held.getStatus() == WatchStatus.COMPLETED
                        && !watchEvents.existsByUserIdAndTitleIdAndEpisodeIsNull(user.getId(), title.getId()));
        if (!withoutADay && unwatched.removed(user.getId(), title.getId(), episode == null ? null : episode.getId(),
                row.row().watchedAt() == null ? Instant.EPOCH : noon(row.row().watchedAt(), user))) {
            if (held != null) {
                applyRating(held, row.row().rating());
            }
            return false;
        }

        // The library entry first: a watch event for a title that is not in
        // your library is history with no home.
        WatchlistItem item = held;
        if (item == null) {
            WatchlistItem fresh = new WatchlistItem(user, title, WatchStatus.WATCHLIST);
            fresh.setOrigin(WatchOrigin.FILE_IMPORT);
            fresh.setOriginRef(row.row().sourceRef());
            item = items.save(fresh);
        }

        applyRating(item, row.row().rating());

        // A row with no date is "watched today" -- today where the user is,
        // at the same midday every other imported row gets. Passing null would
        // hand the decision to WatchlistService, whose fallback is the current
        // instant, which is a different day across a date boundary and a
        // different time of day from every dated row in the same file.
        LocalDate watchedOn = row.row().watchedAt() == null
                ? LocalDate.now(clock.withZone(user.zone()))
                : row.row().watchedAt();
        Instant watchedAt = noon(watchedOn, user);

        if (episode != null) {
            watchlist.logEpisodeWatched(user.getId(), episode.getId(), watchedAt, null,
                    WatchOrigin.FILE_IMPORT, row.row().sourceRef());
            return true;
        }

        watchlist.logMovieWatched(user.getId(), title.getId(), watchedAt, null,
                WatchOrigin.FILE_IMPORT, row.row().sourceRef());
        return true;
    }

    private static Instant noon(LocalDate day, AppUser user) {
        return day.atTime(IMPORTED_TIME_OF_DAY).atZone(user.zone()).toInstant();
    }

    /**
     * A row about a whole series, such as a rating on IMDb: its place in the
     * library and its rating, and no viewing. A viewing without an episode is
     * a film's, and would count as one in History and Statistics (#445).
     *
     * <p>A Netflix row is one evening and never a whole series, nor is a row
     * with a season. One that gets here comes from an app that did not yet
     * send the episode back, or from a file that names no episode.
     *
     * <p>A series with viewings that is not in the library was taken out of
     * it, and stays out. One that was only ever rated leaves no trace when it
     * is removed, so the same file adds it again.
     */
    private boolean writeSeries(AppUser user, Title series, WatchlistItem held, ImportRow row) {
        if ((row.sourceRef() != null && row.sourceRef().startsWith("netflix:")) || row.seasonNumber() != null) {
            return false;
        }
        if (held != null) {
            applyRating(held, row.rating());
            // Put back on the Watchlist by hand, it has a start: it stays there.
            if (held.getStatus() != WatchStatus.WATCHLIST || held.getStartedAt() != null) {
                return false;
            }
            held.transitionTo(WatchStatus.COMPLETED);
            items.save(held);
            return true;
        }
        if (watchEvents.existsByUserIdAndTitleId(user.getId(), series.getId())) {
            return false;
        }
        WatchlistItem fresh = new WatchlistItem(user, series, WatchStatus.WATCHLIST);
        fresh.transitionTo(WatchStatus.COMPLETED);
        fresh.setOrigin(WatchOrigin.FILE_IMPORT);
        fresh.setOriginRef(row.sourceRef());
        applyRating(items.save(fresh), row.rating());
        return true;
    }

    /**
     * Puts the title on the user's list of that name, making the list the
     * first time (#256). Nothing else changes: a list says "these belong
     * together", not "I watched these" or "I want to". Rows arrive in the
     * file's order, and each goes to the end, so the list keeps its order.
     *
     * @return false when it was already there (a second run of the same
     *         file), or the limits on lists and items are reached
     */
    private boolean addToList(AppUser user, String listName, Title title) {
        Instant now = clock.instant();
        // Capped to the app's 100 characters when the row was read, so the
        // preview showed this very name.
        String name = listName;
        Long listId = lists.idByName(user.getId(), name).orElse(null);
        if (listId == null) {
            if (lists.count(user.getId()) >= Requests.ListLimits.MAX_LISTS) {
                return false;
            }
            listId = lists.create(user.getId(), name, null, now);
        }
        if (lists.itemCount(listId) >= Requests.ListLimits.MAX_ITEMS) {
            return false;
        }
        return lists.add(listId, title.getId(), null, now);
    }

    /**
     * Takes the rating from the file, but never over one the user gave.
     *
     * <p>A rating already on the item was typed by this person in this app.
     * An imported one is what some other service recorded, possibly years ago
     * and on a different scale; overwriting the first with the second would
     * lose the only opinion here that was expressed deliberately.
     */
    private void applyRating(WatchlistItem item, BigDecimal rating) {
        if (rating == null || item.getUserRating() != null) {
            return;
        }
        item.setUserRating(rating);
        items.save(item);
    }
}

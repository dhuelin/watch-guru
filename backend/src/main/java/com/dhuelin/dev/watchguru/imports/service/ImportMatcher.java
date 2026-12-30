package com.dhuelin.dev.watchguru.imports.service;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.catalog.service.CatalogService;
import com.dhuelin.dev.watchguru.common.DatabaseTrouble;
import com.dhuelin.dev.watchguru.common.Words;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import com.dhuelin.dev.watchguru.provider.MetadataProviderNotConfiguredException;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Works out which catalogue title, if any, a row of somebody's export means.
 *
 * <p>In order of how much the evidence is worth: an IMDb id is exact, so it
 * wins outright; a name and year in the local catalogue is next; and only then
 * the metadata provider, which is a network call and is therefore budgeted.
 *
 * <p>Nothing here writes a watch. Matching produces a preview, and the user
 * agrees to it before anything is recorded, because an import that quietly
 * marks four hundred titles watched -- wrongly -- is worse than no import.
 */
@Service
public class ImportMatcher {

    private static final Logger log = LoggerFactory.getLogger(ImportMatcher.class);

    private final TitleRepository titles;
    private final EpisodeRepository episodes;
    private final CatalogService catalog;

    /**
     * How old a series' episode list may be before an episode it does not
     * hold is worth asking the provider about again.
     */
    private static final Duration EPISODE_LIST_MAX_AGE = Duration.ofHours(1);

    /**
     * How long {@link #matchBatch} goes on through the rows that need no
     * lookup when the call's own time is used up or nearly so. Short, because
     * the apps are waiting for the answer, on Android for 30 seconds.
     */
    private static final Duration WITHOUT_LOOKUPS = Duration.ofSeconds(5);

    /**
     * What is learnt about one file and holds for the whole of it, over the
     * several calls it may take ({@link #matchBatch}). Not for use by two
     * calls at once.
     */
    static final class Learnt {
        /**
         * Provider ids found for TVDB and IMDb ids, 0 for "the provider
         * knows none": a series with four hundred episode rows is looked up
         * once and not once per call.
         */
        final Map<String, Long> external = new HashMap<>();
        /** Names the provider has no single title for: not asked about again. */
        final Map<String, ProviderMatch> withoutTitle = new HashMap<>();
        /** Series whose episode list was already asked for again: once per file, whatever came of it. */
        final Set<Long> refreshed = new HashSet<>();
        /** Those of them whose list could not be fetched, because the provider could not be reached. */
        final Set<Long> unreachableSeries = new HashSet<>();
        /** Titles by type and provider id that could not be saved: not tried again for every row. */
        final Set<String> unsaved = new HashSet<>();
        /** Titles by type and provider id that the provider no longer has: looked up by what else their rows say. */
        final Set<String> gone = new HashSet<>();
    }

    /**
     * What one {@link #matchBatch} call keeps to itself.
     *
     * <p>Per call and never on the bean: this is a singleton, and a sync and
     * an import matching at the same moment used to share one plain map.
     *
     * @param searches  catalogue searches already made for the rows in hand.
     *                  Within a file the catalogue does not move, and across
     *                  files it might
     */
    private static final class Pass {
        final Map<String, List<Title>> searches = new HashMap<>();
        /** The note of a row that waits for a lookup, by its title. */
        final Map<String, String> waiting = new HashMap<>();
        Learnt learnt = new Learnt();
        /** What the provider answered about a name in this pass. */
        final Map<String, ProviderMatch> byName = new HashMap<>();
        /** Titles by type and provider id, so a series' thousand episode rows load it once. */
        final Map<String, Optional<Title>> byProviderId = new HashMap<>();
        /** Each series' episodes by "season:episode", loaded in one query when first needed. */
        final Map<Long, Map<String, Episode>> episodesByTitle = new HashMap<>();
        int budget;
        /** When lookups stop, as {@link System#nanoTime()}; 0 for never. */
        long deadline;
        /** When going through the rest without lookups stops, the same way; 0 while that is not under way. */
        long endOfRest;
        boolean refused;
        /** Set while a row is settled, when the provider could not be reached for it. */
        boolean unreachable;

        boolean canLookUp() {
            return budget > 0 && !pastDeadline();
        }

        boolean pastDeadline() {
            return deadline != 0 && System.nanoTime() - deadline >= 0;
        }

        /** Whether no further row is looked at in this call. */
        boolean isOver() {
            return endOfRest == 0 ? pastDeadline() : System.nanoTime() - endOfRest >= 0;
        }
    }

    public ImportMatcher(TitleRepository titles, EpisodeRepository episodes, CatalogService catalog) {
        this.titles = titles;
        this.episodes = episodes;
        this.catalog = catalog;
    }

    /**
     * Matches a whole file's worth of rows.
     *
     * @param providerLookups how many rows may be looked up against the
     *                        metadata provider. A decade of Netflix history is
     *                        thousands of rows, and firing thousands of
     *                        searches at an upstream on one button press is how
     *                        an API key gets suspended. Rows past the budget
     *                        are reported as not looked up, which the user can
     *                        act on, rather than as "not found", which is a
     *                        claim this has not earned.
     */
    public List<MatchedRow> match(List<ImportRow> rows, int providerLookups) {
        return matchCounting(rows, providerLookups).rows();
    }

    /**
     * What {@link #matchCounting} matched, and how many provider lookups it
     * spent doing so -- for a caller that holds one budget across several
     * calls, such as a sync reading history a page at a time.
     */
    /**
     * @param firstRefused index of the first row left unmatched only because
     *                     the budget was spent, or -1. A caller that reads a
     *                     history in order stops there, so the row is read
     *                     again once there is budget, rather than passed over
     * @param refused      rows a file matched over several calls asks about
     *                     again: out of budget or time, or the provider
     *                     failed, whatever it said
     * @param unreachable  rows left unmatched because the provider could not
     *                     be reached ({@link MetadataProviderException#isTemporary()}),
     *                     so "not found" is not known. A history sync waits
     *                     at the first of them for a while. A title the
     *                     provider answers 404 for is not among them: waiting
     *                     there would stop the sync for good
     */
    public record Counted(List<MatchedRow> rows, int lookupsSpent, int firstRefused, Set<Integer> refused,
                          Set<Integer> unreachable) {
        public Counted(List<MatchedRow> rows, int lookupsSpent, int firstRefused) {
            this(rows, lookupsSpent, firstRefused, Set.of(), Set.of());
        }
    }

    /** {@link #match}, also saying how much of the budget it used. */
    public Counted matchCounting(List<ImportRow> rows, int providerLookups) {
        return matchBatch(rows, providerLookups, null, new Learnt(), false);
    }

    /**
     * {@link #matchCounting(List, int)} for a file matched over several
     * calls.
     *
     * @param timeLimit how long lookups may go on for, or null for as long as
     *                  the budget lasts. A series lookup fetches every season,
     *                  so fifty of them can outlast a phone's patience
     * @param learnt    what earlier calls learnt about this file; read and
     *                  added to
     * @param moreCalls whether another call follows for what is left. This
     *                  one then stops at the first row that needs a lookup it
     *                  no longer has, and answers the rows up to there: the
     *                  next call reads the rest anyway. Unless nothing was
     *                  settled before that row, when the others are gone
     *                  through for what needs no lookup, up to the time
     *                  limit or a few seconds past it: a provider that fails
     *                  on the first rows must not cost those
     */
    Counted matchBatch(List<ImportRow> rows, int providerLookups, Duration timeLimit, Learnt learnt,
                       boolean moreCalls) {
        List<MatchedRow> matched = new ArrayList<>(rows.size());
        Set<Integer> refusedRows = new HashSet<>();
        Set<Integer> unreachableRows = new HashSet<>();
        // A Netflix history is one row per episode, so the same series name
        // arrives hundreds of times. Without the pass's cache, a file of ten
        // thousand rows is ten thousand catalogue searches for a few hundred
        // distinct names.
        Pass pass = new Pass();
        pass.budget = Math.max(providerLookups, 0);
        pass.learnt = learnt;
        if (timeLimit != null) {
            pass.deadline = System.nanoTime() + timeLimit.toNanos();
            if (pass.deadline == 0) {
                pass.deadline = 1;
            }
        }
        int firstRefused = -1;
        boolean stops = moreCalls;

        for (int next = 0; next < rows.size(); next++) {
            ImportRow originalRow = withoutGoneId(rows.get(next), learnt);
            if (stops && !matched.isEmpty() && (firstRefused >= 0 || pass.pastDeadline())) {
                if (firstRefused >= 0 && matched.size() > refusedRows.size()) {
                    break;
                }
                if (matched.size() == refusedRows.size()) {
                    stops = false;
                    Duration rest = timeLimit == null || timeLimit.compareTo(WITHOUT_LOOKUPS) > 0
                            ? WITHOUT_LOOKUPS : timeLimit;
                    pass.endOfRest = Math.max(System.nanoTime() + rest.toNanos(), 1);
                    // Lookups that failed at once leave most of the call's time.
                    if (pass.deadline != 0 && pass.deadline - pass.endOfRest > 0) {
                        pass.endOfRest = pass.deadline;
                    }
                }
            }
            // Out of time, the rest waits for the next call untouched. At
            // least one row is always settled, so every call gets somewhere.
            if (!matched.isEmpty() && pass.isOver()) {
                if (firstRefused < 0) {
                    firstRefused = matched.size();
                }
                refusedRows.add(matched.size());
                matched.add(MatchedRow.unmatched(originalRow, outOfLookups(pass, originalRow, providerLookups)));
                continue;
            }
            ImportRow row = originalRow;
            Title local = byImdbId(row).orElse(null);
            // A lookup by external id already paid for this row; importing the
            // title it found is the same lookup finishing, not a second one.
            boolean paid = false;

            if (local == null && row.tmdbId() == null && row.titleType() != null && externalKey(row) != null) {
                String key = externalKey(row);
                Long found = pass.learnt.external.get(key);
                if (found == null && !pass.canLookUp() && row.tvdbId() != null) {
                    // A TVDB row is never matched by name: TV Time gives no
                    // year, and "The Office" would find whichever one the
                    // catalogue happens to hold. It waits for the next call.
                    if (firstRefused < 0) {
                        firstRefused = matched.size();
                    }
                    refusedRows.add(matched.size());
                    matched.add(MatchedRow.unmatched(row, outOfLookups(pass, row, providerLookups)));
                    continue;
                }
                // An IMDb row out of lookups carries on by name and year: a
                // title already in the catalogue still matches for free.
                if (found == null && pass.canLookUp()) {
                    pass.budget--;
                    paid = true;
                    try {
                        found = byExternalId(row).orElse(0L);
                    } catch (MetadataProviderNotConfiguredException e) {
                        // A deployment without a provider: nothing to ask,
                        // and nothing wrong with the row. By name, then.
                        found = 0L;
                    } catch (MetadataProviderException e) {
                        log.warn("Provider lookup by external id failed for \"{}\": {}", row.titleText(), e.getMessage());
                        // Pending for a batched import, which asks again and
                        // stops once a call settles nothing. Not firstRefused:
                        // a history sync holds its cursor there, and a title
                        // TMDB answers 404 for would stop it for good. Not
                        // reached at all is told apart, for that sync.
                        refusedRows.add(matched.size());
                        if (e.isTemporary()) {
                            unreachableRows.add(matched.size());
                        }
                        matched.add(MatchedRow.unmatched(row, Words.say("import.match.unreachable", said(row))));
                        continue;
                    }
                    pass.learnt.external.put(key, found);
                }
                if (found != null && found != 0L) {
                    row = row.withIds(found, null);
                } else if (found != null && row.tvdbId() != null) {
                    matched.add(MatchedRow.unmatched(row,
                            Words.say("import.match.tvdb_unknown", String.valueOf(row.tvdbId()), said(row))));
                    continue;
                }
                // An IMDb id TMDB does not know: name and year below.
            }

            if (local == null && row.tmdbId() != null && row.titleType() != null) {
                // The source says which title it means. Nothing about the name
                // is consulted from here on: the name is how two series called
                // "One Piece" became "several titles share this name".
                final ImportRow lookup = row;
                local = pass.byProviderId.computeIfAbsent(row.titleType() + ":" + row.tmdbId(),
                        k -> titles.findByTmdbIdAndTitleType(lookup.tmdbId(), lookup.titleType())).orElse(null);
                if (local == null) {
                    if (pass.learnt.unsaved.contains(row.titleType() + ":" + row.tmdbId())) {
                        matched.add(MatchedRow.unmatched(row, Words.say("import.match.not_saved", said(row))));
                        continue;
                    }
                    if (!paid && !pass.canLookUp()) {
                        if (firstRefused < 0) {
                            firstRefused = matched.size();
                        }
                        refusedRows.add(matched.size());
                        matched.add(MatchedRow.unmatched(originalRow, outOfLookups(pass, row, providerLookups)));
                        continue;
                    }
                    if (!paid) {
                        pass.budget--;
                    }
                    try {
                        local = importWhole(row.titleType(), row.tmdbId(), pass);
                        if (local == null) {
                            matched.add(MatchedRow.unmatched(row, Words.say("import.match.not_saved", said(row))));
                            continue;
                        }
                        pass.byProviderId.put(row.titleType() + ":" + row.tmdbId(), Optional.of(local));
                    } catch (MetadataProviderException e) {
                        log.warn("Provider lookup by id failed for \"{}\": {}", row.titleText(), e.getMessage());
                        if (!e.isTemporary() && hasAnotherWay(originalRow)) {
                            // The provider merged or removed that entry, which the
                            // source has not noticed: the same row again, by what else it says.
                            learnt.gone.add(providerKey(originalRow));
                            next--;
                            continue;
                        }
                        // Pending for a batched import only; see above.
                        refusedRows.add(matched.size());
                        if (e.isTemporary()) {
                            unreachableRows.add(matched.size());
                        }
                        matched.add(MatchedRow.unmatched(row, Words.say("import.match.unreachable", said(row))));
                        continue;
                    }
                }
            }

            if (local == null) {
                List<Title> exact = exactLocalMatches(row, pass);
                if (exact.size() == 1) {
                    local = exact.getFirst();
                } else if (exact.size() > 1) {
                    matched.add(MatchedRow.ambiguous(row, candidates(exact)));
                    continue;
                }
            }

            if (local == null) {
                String name = nameKey(row);
                ProviderMatch provider = pass.byName.getOrDefault(name, pass.learnt.withoutTitle.get(name));
                if (provider == null && !pass.canLookUp()) {
                    if (firstRefused < 0) {
                        firstRefused = matched.size();
                    }
                    refusedRows.add(matched.size());
                    matched.add(MatchedRow.unmatched(row, outOfLookups(pass, row, providerLookups)));
                    continue;
                }
                if (provider == null) {
                    pass.budget--;
                    provider = fromProvider(row, pass);
                    if (!provider.unavailable()) {
                        // A Netflix series is one row per episode, all by the same name.
                        pass.byName.put(name, provider);
                        if (provider.title() == null && !provider.notSaved()) {
                            pass.learnt.withoutTitle.put(name, provider);
                        }
                    }
                }
                if (provider.unavailable()) {
                    unreachableRows.add(matched.size());
                    matched.add(MatchedRow.unmatched(row, Words.say("import.match.unreachable_file", said(row))));
                    continue;
                }
                if (provider.notSaved()) {
                    matched.add(MatchedRow.unmatched(row, Words.say("import.match.not_saved", said(row))));
                    continue;
                }
                if (provider.ambiguous()) {
                    matched.add(MatchedRow.unmatched(row, Words.say("import.match.several", said(row))));
                    continue;
                }
                local = provider.title();
            }

            if (local == null) {
                matched.add(MatchedRow.unmatched(row, Words.say("import.match.none", said(row))));
                continue;
            }
            pass.refused = false;
            pass.unreachable = false;
            MatchedRow result = withEpisode(row, local, pass);
            if (pass.refused) {
                if (firstRefused < 0) {
                    firstRefused = matched.size();
                }
                refusedRows.add(matched.size());
            }
            if (pass.unreachable) {
                unreachableRows.add(matched.size());
            }
            matched.add(result);
        }
        return new Counted(matched, Math.max(providerLookups, 0) - pass.budget, firstRefused, refusedRows,
                unreachableRows);
    }

    /**
     * Two different situations, and saying which is the whole point: one is
     * worth re-running the file for, the other means this deployment never
     * looks anything up.
     */
    private static String outOfLookups(Pass pass, ImportRow row, int providerLookups) {
        // One text for the rows of one title: a series is hundreds of rows.
        return pass.waiting.computeIfAbsent(row.titleText(), title -> providerLookups > 0
                ? Words.say("import.match.out_of_lookups", said(row))
                : Words.say("import.match.no_lookups", said(row)));
    }

    /** What {@link #fromProvider} goes by: rows alike in this get the same answer. */
    private static String nameKey(ImportRow row) {
        return row.titleType() + ":" + row.year() + ":" + row.titleText().trim().toLowerCase(Locale.ROOT);
    }

    /** What a note calls a row: the start of its title. */
    private static String said(ImportRow row) {
        return ImportParser.cut(row.titleText(), ImportParser.MAX_NAME_SAID);
    }

    /**
     * Finds the episodes of accepted rows that name one but have none: rows
     * whose title several shared, until the user picked it (#445). Every other
     * row comes back as it is.
     *
     * @return the same rows in the same order; one whose episode the picked
     *         title does not have is unmatched, and says so
     */
    public List<MatchedRow> placeEpisodes(List<MatchedRow> accepted, int providerLookups, Duration timeLimit) {
        Pass pass = new Pass();
        pass.budget = Math.max(providerLookups, 0);
        pass.deadline = Math.max(System.nanoTime() + timeLimit.toNanos(), 1);
        Map<Long, Optional<Title>> picked = new HashMap<>();
        List<MatchedRow> placed = new ArrayList<>(accepted.size());
        for (MatchedRow row : accepted) {
            Title title = row.titleId() == null || row.episodeId() != null || !row.row().isEpisode() ? null
                    : picked.computeIfAbsent(row.titleId(), titles::findById).orElse(null);
            placed.add(title == null ? row : withEpisode(row.row(), title, pass));
        }
        return placed;
    }

    /** Resolves the episode as well, where the row names one. */
    private MatchedRow withEpisode(ImportRow row, Title title, Pass pass) {
        if (!row.isEpisode()) {
            return MatchedRow.matched(row, title.getId(), title.getPrimaryTitle(), null, null, null);
        }

        Episode episode = findEpisode(row, title, pass);
        if (episode == null && staleEpisodeList(title) && !pass.learnt.refreshed.contains(title.getId())) {
            // The series is known and this episode is not. Usually that is a
            // series saved from a search result whose episodes were never
            // fetched, or a season that started since. Ask once per series.
            if (!pass.canLookUp()) {
                pass.refused = true;
                return MatchedRow.unmatched(row,
                        Words.say("import.match.episodes_not_fetched", title.getPrimaryTitle()));
            }
            pass.budget--;
            pass.learnt.refreshed.add(title.getId());
            try {
                fetched(title.getTitleType(), title.getTmdbId(), EPISODE_LIST_MAX_AGE);
            } catch (MetadataProviderException e) {
                log.warn("Could not refresh the episodes of \"{}\": {}", title.getPrimaryTitle(), e.getMessage());
                if (e.isTemporary()) {
                    pass.learnt.unreachableSeries.add(title.getId());
                }
            } catch (RuntimeException e) {
                notSaved(title.getTitleType(), title.getTmdbId(), pass, e);
            }
            // Looked for again either way: a refresh that missed one season
            // has still brought the others, and this episode may be in them.
            pass.episodesByTitle.remove(title.getId());
            episode = findEpisode(row, title, pass);
        }
        if (episode == null && pass.learnt.unreachableSeries.contains(title.getId())) {
            // Whether the series has this episode is not known: its list
            // could not be fetched. Said so, and told to the caller, rather
            // than "it has no such episode".
            pass.unreachable = true;
            return MatchedRow.unmatched(row,
                    Words.say("import.match.episodes_unreachable", title.getPrimaryTitle()));
        }
        if (episode == null && pass.learnt.unsaved.contains(title.getTitleType() + ":" + title.getTmdbId())) {
            return MatchedRow.unmatched(row, Words.say("import.match.not_saved", said(row)));
        }
        if (episode == null && row.episodeNumber() == null && row.episodeName() != null
                && episodes.findBySeasonAndName(title.getId(), row.seasonNumber(), row.episodeName()).size() > 1) {
            return MatchedRow.unmatched(row, Words.say("import.match.episode_name_twice",
                    String.valueOf(row.seasonNumber()),
                    ImportParser.cut(row.episodeName(), ImportParser.MAX_NAME_SAID)));
        }

        if (episode == null) {
            // The series is right and the episode is not findable. Reported
            // rather than imported as "watched the series", which would be a
            // different claim than the file made.
            return MatchedRow.unmatched(row, row.episodeNumber() != null
                    ? Words.say("import.match.no_such_episode", title.getPrimaryTitle(),
                            String.valueOf(row.seasonNumber()), String.valueOf(row.episodeNumber()))
                    : Words.say("import.match.no_episode_by_name", title.getPrimaryTitle(),
                            String.valueOf(row.seasonNumber())));
        }
        return MatchedRow.matched(row, title.getId(), title.getPrimaryTitle(),
                episode.getId(), episode.code(), null);
    }

    /**
     * The title for a provider id, with its episodes.
     *
     * <p>When the title arrived and the episodes of one of its seasons did
     * not (the provider could not be reached for them), the title is still
     * the answer: a row for an episode it holds matches as it always did.
     * The series is marked, so that an episode it lacks is reported as not
     * known rather than as not existing, and is not asked for a second time
     * in this pass.
     *
     * @return null when the database will not take a new title, whoever asks
     *         ({@link Learnt#unsaved}): the rows after it are matched all the same
     * @throws MetadataProviderException when there is no title to return
     */
    private Title importWhole(TitleType titleType, long providerId, Pass pass) {
        if (pass.learnt.unsaved.contains(titleType + ":" + providerId)) {
            return held(titleType, providerId);
        }
        try {
            return fetched(titleType, providerId, null);
        } catch (MetadataProviderException e) {
            Title partial = e.isTemporary() ? held(titleType, providerId) : null;
            if (partial == null) {
                throw e;
            }
            log.warn("\"{}\" was imported without all of its episodes: {}", partial.getPrimaryTitle(), e.getMessage());
            pass.learnt.refreshed.add(partial.getId());
            pass.learnt.unreachableSeries.add(partial.getId());
            return partial;
        } catch (RuntimeException e) {
            notSaved(titleType, providerId, pass, e);
            return held(titleType, providerId);
        }
    }

    /**
     * The title from the provider, saved. Once more when somebody else was
     * just saving it, its IMDb id or a new genre: that is seen the second
     * time.
     *
     * @param maxAge how old is too old, or null for the usual time
     */
    private Title fetched(TitleType titleType, long providerId, Duration maxAge) {
        try {
            return fetchedOnce(titleType, providerId, maxAge);
        } catch (MetadataProviderException e) {
            throw e;
        } catch (RuntimeException e) {
            if (!DatabaseTrouble.isDuplicate(e) && !(e instanceof OptimisticLockingFailureException)) {
                throw e;
            }
            log.info("Title {} {} was not saved, trying once more: {}", titleType, providerId, e.toString());
            return fetchedOnce(titleType, providerId, maxAge);
        }
    }

    private Title fetchedOnce(TitleType titleType, long providerId, Duration maxAge) {
        return maxAge == null ? catalog.importTitleOrFail(titleType, providerId)
                : catalog.importTitleOrFail(titleType, providerId, maxAge);
    }

    /** The title as it was before, when only its refresh could not be saved. */
    private Title held(TitleType titleType, long providerId) {
        return titles.findByTmdbIdAndTitleType(providerId, titleType).orElse(null);
    }

    /**
     * Notes a title that cannot be saved, for the log and for the rows about
     * it; a database that is not there is for the caller to deal with.
     */
    private static void notSaved(TitleType titleType, long providerId, Pass pass, RuntimeException e) {
        if (DatabaseTrouble.passes(e)) {
            throw e;
        }
        log.error("Title {} {} cannot be saved; its rows are left out", titleType, providerId, e);
        pass.learnt.unsaved.add(titleType + ":" + providerId);
    }

    private static boolean staleEpisodeList(Title title) {
        return title.getTitleType() == TitleType.TV_SERIES && title.getTmdbId() != null
                && title.needsDetailRefresh(EPISODE_LIST_MAX_AGE);
    }

    /** The episode a row names, or null when there is none or more than one. */
    private Episode findEpisode(ImportRow row, Title title, Pass pass) {
        Episode episode = null;
        if (row.episodeNumber() != null) {
            // One query per series rather than one per row: a TV Time history
            // is ten thousand episode rows across a few hundred series.
            episode = pass.episodesByTitle.computeIfAbsent(title.getId(), id -> {
                Map<String, Episode> byNumber = new HashMap<>();
                for (Episode e : episodes.findByTitleIdOrderBySeasonNumberAscEpisodeNumberAsc(id)) {
                    byNumber.putIfAbsent(e.getSeasonNumber() + ":" + e.getEpisodeNumber(), e);
                }
                return byNumber;
            }).get(row.seasonNumber() + ":" + row.episodeNumber());
        } else if (row.episodeName() != null) {
            List<Episode> byName = episodes.findBySeasonAndName(
                    title.getId(), row.seasonNumber(), row.episodeName());
            if (byName.size() == 1) {
                episode = byName.getFirst();
            }
        }
        return episode;
    }

    private static String providerKey(ImportRow row) {
        return row.titleType() + ":" + row.tmdbId();
    }

    /** Whether a row with a provider id can be placed without it: by another id, or by its name if the year is known. */
    private static boolean hasAnotherWay(ImportRow row) {
        return row.tmdbId() != null && (externalKey(row) != null || row.year() != null);
    }

    private static ImportRow withoutGoneId(ImportRow row, Learnt learnt) {
        return hasAnotherWay(row) && learnt.gone.contains(providerKey(row))
                ? row.withIds(null, null) : row;
    }

    /**
     * The cache key for a row's external id: TVDB first, because TV Time's
     * series carry no IMDb id and its movies carry both.
     */
    private static String externalKey(ImportRow row) {
        if (row.tvdbId() != null && row.titleType() == TitleType.TV_SERIES) {
            return "tvdb:" + row.tvdbId();
        }
        if (row.imdbId() != null) {
            return "imdb:" + row.titleType() + ":" + row.imdbId();
        }
        return null;
    }

    private Optional<Long> byExternalId(ImportRow row) {
        if (row.tvdbId() != null && row.titleType() == TitleType.TV_SERIES) {
            return catalog.findByExternalId(row.titleType(), MetadataProvider.ExternalSource.TVDB,
                    String.valueOf(row.tvdbId()));
        }
        return catalog.findByExternalId(row.titleType(), MetadataProvider.ExternalSource.IMDB, row.imdbId());
    }

    /**
     * The title that holds the row's IMDb id, unless it is of the other type:
     * TMDB lists some mini-series as a film too, both under one IMDb id, and
     * only one of them can hold it here (#448). The row then goes on by its
     * other ids. A row that has none and names no episode takes the title all
     * the same: IMDb and TMDB do not always agree on what is a series.
     */
    private Optional<Title> byImdbId(ImportRow row) {
        return row.imdbId() == null ? Optional.empty() : titles.findByImdbId(row.imdbId())
                .filter(t -> row.titleType() == null || t.getTitleType() == row.titleType()
                        || (row.tmdbId() == null && row.tvdbId() == null && !row.isEpisode()));
    }

    private static List<MatchedRow.Candidate> candidates(List<Title> titles) {
        return titles.stream()
                .map(t -> new MatchedRow.Candidate(t.getId(), t.getPrimaryTitle(),
                        t.primaryReleaseDate() == null ? null : t.primaryReleaseDate().getYear()))
                .toList();
    }

    /** Exact name matches in the local catalogue, narrowed by type and year. */
    private List<Title> exactLocalMatches(ImportRow row, Pass pass) {
        List<Title> candidates = pass.searches
                .computeIfAbsent(row.titleText().trim().toLowerCase(Locale.ROOT),
                        titles::findByName)
                .stream()
                .filter(t -> row.titleType() == null || t.getTitleType() == row.titleType())
                .toList();

        if (row.year() == null) {
            return candidates;
        }
        // The year is what separates a remake from what it remade. A candidate
        // whose year we hold and which disagrees is out -- including when it
        // is the only one, which is how a 1996 Fargo used to match a 2019 one.
        // A candidate whose year we do not hold survives: an unknown year is
        // not a contradiction.
        return candidates.stream()
                .filter(t -> t.primaryReleaseDate() == null
                        || t.primaryReleaseDate().getYear() == row.year())
                .toList();
    }

    /**
     * Last resort: ask the metadata provider.
     *
     * <p>Only an exact name match counts. The provider searches loosely and
     * returns its results by popularity, so taking the first hit would file
     * "Heat" under whatever is popular this month whenever the real title is
     * missing -- and a wrong match imported silently is the failure this whole
     * feature is built to avoid.
     *
     * <p>Several exact matches means the answer is genuinely unclear, and the
     * row is left for the user rather than decided for them.
     */
    private ProviderMatch fromProvider(ImportRow row, Pass pass) {
        try {
            List<ProviderTitleSummary> hits = catalog.search(row.titleText(), 1, null).results().stream()
                    .filter(hit -> row.titleType() == null || hit.titleType() == row.titleType())
                    .filter(hit -> row.year() == null || hit.releaseDate() == null
                            || hit.releaseDate().getYear() == row.year())
                    .filter(hit -> equalsIgnoreCase(hit.title(), row.titleText())
                            || equalsIgnoreCase(hit.originalTitle(), row.titleText()))
                    .toList();

            if (hits.isEmpty()) {
                return ProviderMatch.nothing();
            }
            if (hits.size() > 1) {
                return ProviderMatch.several();
            }

            ProviderTitleSummary hit = hits.getFirst();
            Title title = importWhole(
                    hit.titleType() == null ? TitleType.MOVIE : hit.titleType(), hit.providerId(), pass);
            return title == null ? ProviderMatch.unsaved() : ProviderMatch.one(title);
        } catch (MetadataProviderException e) {
            // An upstream that is down must not turn into "this title does not
            // exist", which is what a caught-and-ignored exception would say.
            log.warn("Provider lookup failed while importing \"{}\": {}", row.titleText(), e.getMessage());
            // Not reached is said as such. A deployment without a provider
            // stays "nothing found", as it always was here: that is how it
            // is set up, not something that passes.
            return e.isTemporary() ? ProviderMatch.couldNotAsk() : ProviderMatch.nothing();
        }
    }

    /**
     * What the provider had to say: one title, several, nothing -- or nothing
     * because it could not be asked, which is a different row entirely.
     */
    private record ProviderMatch(Title title, boolean ambiguous, boolean unavailable, boolean notSaved) {
        static ProviderMatch one(Title title) {
            return new ProviderMatch(title, false, false, false);
        }

        static ProviderMatch nothing() {
            return new ProviderMatch(null, false, false, false);
        }

        static ProviderMatch several() {
            return new ProviderMatch(null, true, false, false);
        }

        static ProviderMatch couldNotAsk() {
            return new ProviderMatch(null, false, true, false);
        }

        static ProviderMatch unsaved() {
            return new ProviderMatch(null, false, false, true);
        }
    }

    private static boolean equalsIgnoreCase(String a, String b) {
        return a != null && b != null && a.trim().toLowerCase(Locale.ROOT).equals(b.trim().toLowerCase(Locale.ROOT));
    }
}

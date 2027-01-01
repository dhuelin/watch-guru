package com.dhuelin.dev.watchguru.catalog.translation;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.config.CatalogProperties;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.SeasonFetch;
import com.dhuelin.dev.watchguru.provider.model.ProviderEpisode;
import com.dhuelin.dev.watchguru.provider.model.ProviderGenre;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleDetail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Fetches a title's text in another language and stores it beside the
 * canonical rows.
 *
 * <p>Two steps, at the two moments the text is needed, so neither screen pays
 * for the other's:
 * <ul>
 *   <li>{@link #ensureTitle}: the name, tagline, overview and genres. One
 *       provider call, when a title is opened, imported or added.</li>
 *   <li>{@link #ensureEpisodes}: season and episode names and overviews. One
 *       call per season, only when the episode list is opened.</li>
 * </ul>
 * Lists then show whatever has been translated, and the canonical text for
 * anything that has not.
 *
 * <p>Best effort throughout. A provider that is down, or a season it will not
 * serve, leaves the canonical text in place, and the attempt is recorded as
 * nearly expired, so it is tried again in {@link #RETRY_AFTER_FAILURE} rather
 * than on every request (each of which would pay the provider's timeouts and
 * retries again) or not for a week.
 *
 * <p>Synchronous, on the request that needs the text. With open-in-view the
 * request already holds a database connection while it waits for the
 * provider; the canonical import does the same, and the title step adds one
 * call to it. Each write is an upsert in its own statement, so two requests
 * translating the same title at once both succeed.
 */
@Service
public class TranslationService {

    private static final Logger log = LoggerFactory.getLogger(TranslationService.class);

    /** How soon a failed attempt is retried. */
    static final Duration RETRY_AFTER_FAILURE = Duration.ofMinutes(10);

    /**
     * The words TMDB uses for an episode nobody has named in a language,
     * followed by its number: "Folge 4", "Épisode 4". Lower case.
     */
    private static final Set<String> PLACEHOLDER_WORDS = Set.of(
            "episode", "folge", "épisode", "episodio", "episódio", "aflevering", "afsnit", "avsnitt",
            "jakso", "odcinek", "epizoda", "epizód", "epizod", "bölüm", "серия", "эпизод", "επεισόδιο");

    private final TranslationStore store;
    private final MetadataProvider provider;
    private final CatalogProperties catalog;

    public TranslationService(TranslationStore store, MetadataProvider provider, CatalogProperties catalog) {
        this.store = store;
        this.provider = provider;
        this.catalog = catalog;
    }

    /**
     * Makes sure {@code title}'s own text is fresh in {@code language}.
     *
     * @param language an ISO 639-1 code from {@link ContentLanguage}, or
     *                 empty for the canonical language, which needs nothing
     */
    public void ensureTitle(Title title, Optional<String> language) {
        if (language.isEmpty() || title == null || title.getId() == null) {
            return;
        }
        String code = language.get();
        Optional<TranslationStore.TitleText> existing = store.title(title.getId(), code);
        if (existing.isPresent() && isFresh(existing.get().fetchedAt(), title)) {
            return;
        }
        Instant started = Instant.now();
        try {
            ProviderTitleDetail detail = provider.fetchDetail(title.getTitleType(), title.getTmdbId(), code);
            for (ProviderGenre genre : detail.genres()) {
                String name = blankToNull(genre.name());
                if (genre.providerId() != null && name != null) {
                    store.saveGenre(genre.providerId(), code, name);
                }
            }
            store.saveTitle(title.getId(), code,
                    titleName(detail, title, code),
                    blankToNull(detail.tagline()),
                    blankToNull(detail.summary().overview()),
                    started);
        } catch (RuntimeException e) {
            log.warn("Could not translate {} {} into {}: {}",
                    title.getTitleType(), title.getTmdbId(), code, e.getMessage());
            store.markTitle(title.getId(), code, retrySoon(started));
        }
    }

    /**
     * Makes sure a series' season and episode text is fresh in
     * {@code language}. Does nothing for a film.
     */
    public void ensureEpisodes(Title title, Optional<String> language) {
        if (language.isEmpty() || title == null || title.getId() == null
                || title.getTitleType() != TitleType.TV_SERIES) {
            return;
        }
        String code = language.get();
        Optional<TranslationStore.TitleText> existing = store.title(title.getId(), code);
        Instant fetched = existing.map(TranslationStore.TitleText::episodesFetchedAt).orElse(null);
        if (fetched != null && isFresh(fetched, title)) {
            return;
        }

        Instant started = Instant.now();
        boolean complete = true;
        Map<Integer, Long> seasons = store.seasonIds(title.getId());
        Map<Integer, SeasonFetch.Answer> answers =
                SeasonFetch.all(provider, title.getTmdbId(), seasons.keySet(), code);
        for (Map.Entry<Integer, Long> season : seasons.entrySet()) {
            try {
                translateSeason(season.getValue(), answers.get(season.getKey()).get(), code);
            } catch (RuntimeException e) {
                complete = false;
                log.warn("Could not translate {} season {} into {}: {}",
                        title.getTmdbId(), season.getKey(), code, e.getMessage());
            }
        }
        // A season that failed would otherwise stay English for the whole
        // TTL behind a timestamp that says everything is done.
        store.markEpisodes(title.getId(), code, complete ? started : retrySoon(started));
    }

    /**
     * Fresh while inside the detail TTL, and no older than the canonical row
     * it translates. The second condition is what picks up a new season: the
     * canonical refresh adds its episodes, and a translation fetched before
     * that has no rows for them.
     */
    private boolean isFresh(Instant fetchedAt, Title title) {
        Instant expired = Instant.now().minus(catalog.detailTtl());
        if (fetchedAt.isBefore(expired)) {
            return false;
        }
        // A failed attempt is recorded as nearly expired, so it is older than
        // any canonical refresh and would fail the check below on every
        // request. Inside that last window the entry is retried within
        // minutes anyway, so the comparison is not needed.
        if (fetchedAt.isBefore(expired.plus(RETRY_AFTER_FAILURE))) {
            return true;
        }
        Instant canonical = title.getDetailFetchedAt();
        return canonical == null || !fetchedAt.isBefore(canonical);
    }

    /** A timestamp that expires {@link #RETRY_AFTER_FAILURE} from now. */
    private Instant retrySoon(Instant now) {
        return now.minus(catalog.detailTtl()).plus(RETRY_AFTER_FAILURE);
    }

    private void translateSeason(long seasonId, ProviderSeasonDetail detail, String language) {
        if (detail.season() != null) {
            store.saveSeason(seasonId, language,
                    blankToNull(detail.season().name()), blankToNull(detail.season().overview()));
        }
        Map<Integer, TranslationStore.StoredEpisode> stored = store.storedEpisodes(seasonId);
        List<TranslationStore.EpisodeText> rows = new ArrayList<>();
        for (ProviderEpisode episode : detail.episodes()) {
            TranslationStore.StoredEpisode canonical = stored.get(episode.episodeNumber());
            if (canonical != null) {
                rows.add(new TranslationStore.EpisodeText(
                        canonical.id(),
                        episodeName(episode.name(), canonical.name(), episode.episodeNumber()),
                        blankToNull(episode.overview())));
            }
        }
        store.saveEpisodes(language, rows);
    }

    /**
     * The translated name, unless it is only the original-language name.
     *
     * <p>Where TMDB has no translation of a name it answers with the original
     * one. For a Spanish series asked for in German that is the Spanish name,
     * which a German reader may well know it by; for a Korean one it is Hangul,
     * which they almost certainly do not, where the English name is at least
     * legible. So the original name is kept only when the series is in the
     * requested language anyway, or when the canonical row has nothing better.
     */
    private static String titleName(ProviderTitleDetail detail, Title title, String language) {
        String name = blankToNull(detail.summary().title());
        if (name == null || language.equals(detail.summary().originalLanguage())) {
            return name;
        }
        boolean untranslated = name.equals(detail.summary().originalTitle())
                && !name.equals(title.getPrimaryTitle());
        return untranslated ? null : name;
    }

    /**
     * The translated episode name, unless it is only a placeholder.
     *
     * <p>An episode nobody has named in the requested language comes back as
     * "Folge 4", "Épisode 4". That is a worse answer than the real English name
     * it would replace, so it replaces only another placeholder. Matched on
     * TMDB's own placeholder words, so a real name such as "Teil 2" is kept.
     */
    static String episodeName(String translated, String canonical, Integer episodeNumber) {
        String name = blankToNull(translated);
        if (name == null || episodeNumber == null || !isPlaceholder(name, episodeNumber)) {
            return name;
        }
        return canonical == null || isPlaceholder(canonical, episodeNumber) ? name : null;
    }

    private static boolean isPlaceholder(String name, int episodeNumber) {
        String[] words = name.trim().split("\\s+");
        return words.length == 2
                && PLACEHOLDER_WORDS.contains(words[0].toLowerCase(java.util.Locale.ROOT))
                && words[1].equals(Integer.toString(episodeNumber));
    }

    /**
     * TMDB answers a missing translation with an empty string. Stored as an
     * empty string it would replace the English overview with nothing.
     */
    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}

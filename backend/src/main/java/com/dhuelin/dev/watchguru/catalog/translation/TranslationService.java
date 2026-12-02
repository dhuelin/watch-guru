package com.dhuelin.dev.watchguru.catalog.translation;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.config.CatalogProperties;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.model.ProviderEpisode;
import com.dhuelin.dev.watchguru.provider.model.ProviderGenre;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonSummary;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleDetail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Fetches a title's text in another language and stores it beside the
 * canonical rows.
 *
 * <p>Called when somebody opens a title, not when a list is drawn. The detail
 * screen is where the long prose is, it is one title at a time, and it is
 * already the moment the canonical row is refreshed. Lists then show whatever
 * has been translated, and the canonical text for anything that has not --
 * which in practice is a title nobody has opened in that language yet.
 *
 * <p>Best effort throughout. A provider that is down, or a season it will not
 * serve, leaves the canonical text in place: English is a worse answer than
 * German for a German reader, but an error page is a worse answer than either.
 *
 * <p>Deliberately not transactional. A series is one request for the title
 * and one per season, and holding a database transaction open across a few
 * dozen HTTP calls is how a slow provider becomes an exhausted pool. Each
 * write stands on its own and every one is an upsert, so a half-finished run
 * is simply finished by the next one.
 */
@Service
public class TranslationService {

    private static final Logger log = LoggerFactory.getLogger(TranslationService.class);

    private final TranslationStore store;
    private final MetadataProvider provider;
    private final CatalogProperties catalog;

    public TranslationService(TranslationStore store, MetadataProvider provider, CatalogProperties catalog) {
        this.store = store;
        this.provider = provider;
        this.catalog = catalog;
    }

    /**
     * Makes sure {@code title} has fresh text in {@code language}.
     *
     * @param language an ISO 639-1 code from {@link ContentLanguage}, or
     *                 empty for the canonical language, which needs nothing
     */
    public void ensure(Title title, Optional<String> language) {
        if (language.isEmpty() || title == null || title.getId() == null) {
            return;
        }
        String code = language.get();
        Optional<TranslationStore.TitleText> existing = store.title(title.getId(), code);
        if (existing.isPresent() && isFresh(existing.get().fetchedAt(), title)) {
            return;
        }
        try {
            translate(title, code);
        } catch (RuntimeException e) {
            log.warn("Could not translate {} {} into {}: {}",
                    title.getTitleType(), title.getTmdbId(), code, e.getMessage());
        }
    }

    /**
     * Fresh while inside the detail TTL, and no older than the canonical row
     * it translates. The second condition is what picks up a new season: the
     * canonical refresh adds its episodes, and a translation fetched before
     * that has no rows for them.
     */
    private boolean isFresh(Instant fetchedAt, Title title) {
        if (fetchedAt.isBefore(Instant.now().minus(catalog.detailTtl()))) {
            return false;
        }
        Instant canonical = title.getDetailFetchedAt();
        return canonical == null || !fetchedAt.isBefore(canonical);
    }

    private void translate(Title title, String language) {
        Instant started = Instant.now();
        ProviderTitleDetail detail = provider.fetchDetail(title.getTitleType(), title.getTmdbId(), language);

        for (ProviderGenre genre : detail.genres()) {
            String name = blankToNull(genre.name());
            if (genre.providerId() != null && name != null) {
                store.saveGenre(genre.providerId(), language, name);
            }
        }

        if (title.getTitleType() == TitleType.TV_SERIES) {
            translateSeasons(title, detail.seasons(), language);
        }

        // Written last, because its timestamp is what marks the whole title
        // as done. Were it first, a failure part-way through the seasons would
        // leave a fresh-looking row over missing episodes until the TTL ran out.
        store.saveTitle(title.getId(), language,
                titleName(detail, title, language),
                blankToNull(detail.tagline()),
                blankToNull(detail.summary().overview()),
                started);
    }

    private void translateSeasons(Title title, List<ProviderSeasonSummary> summaries, String language) {
        Map<Integer, Long> seasonIds = store.seasonIds(title.getId());
        for (ProviderSeasonSummary summary : summaries) {
            Long seasonId = seasonIds.get(summary.seasonNumber());
            if (seasonId == null) {
                // A season the canonical import has not stored yet. Nothing
                // can be shown for it in any language, so there is nothing to
                // translate; the next canonical refresh brings it in.
                continue;
            }
            store.saveSeason(seasonId, language, blankToNull(summary.name()), blankToNull(summary.overview()));
            try {
                translateEpisodes(title, seasonId, summary.seasonNumber(), language);
            } catch (RuntimeException e) {
                log.warn("Could not translate {} season {} into {}: {}",
                        title.getTmdbId(), summary.seasonNumber(), language, e.getMessage());
            }
        }
    }

    private void translateEpisodes(Title title, long seasonId, int seasonNumber, String language) {
        ProviderSeasonDetail detail = provider.fetchSeason(title.getTmdbId(), seasonNumber, language);
        Map<Integer, TranslationStore.StoredEpisode> stored = store.episodes(seasonId);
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
        store.saveEpisodes(title.getId(), language, rows);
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
     * it would replace, so it replaces only another placeholder.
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
        return words.length == 2 && words[1].equals(Integer.toString(episodeNumber));
    }

    /**
     * TMDB answers a missing translation with an empty string. Stored as an
     * empty string it would replace the English overview with nothing.
     */
    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}

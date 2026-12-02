package com.dhuelin.dev.watchguru.catalog.translation;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Genre;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * The catalogue's text in the language of the current request.
 *
 * <p>Every response that shows a title, season, episode or genre name reads it
 * through here rather than from the entity, so one place decides the language
 * and no route can forget. For the canonical language, and outside a request
 * altogether (scheduled jobs, notifications), it is the entity's own field and
 * costs nothing.
 *
 * <p>Otherwise each field falls back separately: a German title with no German
 * tagline shows the German name over the English tagline, rather than all of
 * one or all of the other.
 *
 * <p>Lookups are cached for the length of the request. A list should call
 * {@link #prefetch} with everything it is about to show, which costs one
 * query per kind of row for the whole page; anything not prefetched is looked
 * up on its own the first time it is asked for.
 */
@Component
public class CatalogText {

    private static final String CACHE = CatalogText.class.getName() + ".cache";

    private final ContentLanguage language;
    private final TranslationStore store;

    public CatalogText(ContentLanguage language, TranslationStore store) {
        this.language = language;
        this.store = store;
    }

    /** Loads, in one query each, the translations of everything a list is about to show. */
    public void prefetch(Collection<Title> titles, Collection<Season> seasons, Collection<Episode> episodes) {
        cache().ifPresent(c -> {
            load(c.titles, ids(titles, Title::getId), store::titles, c.language);
            load(c.seasons, ids(seasons, Season::getId), store::seasons, c.language);
            load(c.episodes, ids(episodes, Episode::getId), store::episodes, c.language);
        });
    }

    /** For results that carry a title's id rather than the entity, such as aggregates. */
    public void prefetchTitleIds(Collection<Long> titleIds) {
        cache().ifPresent(c -> load(c.titles, titleIds, store::titles, c.language));
    }

    /** A title's name from its id and canonical name, for aggregate rows. */
    public String titleName(Long titleId, String canonical) {
        return text(titleId, canonical, TranslationStore.TitleText::name, c -> c.titles, store::titles);
    }

    public String titleName(Title title) {
        return titleText(title, title.getPrimaryTitle(), TranslationStore.TitleText::name);
    }

    public String tagline(Title title) {
        return titleText(title, title.getTagline(), TranslationStore.TitleText::tagline);
    }

    public String overview(Title title) {
        return titleText(title, title.getOverview(), TranslationStore.TitleText::overview);
    }

    public String seasonName(Season season) {
        return text(season.getId(), season.getName(), TranslationStore.Text::name, c -> c.seasons, store::seasons);
    }

    public String seasonOverview(Season season) {
        return text(season.getId(), season.getOverview(), TranslationStore.Text::overview,
                c -> c.seasons, store::seasons);
    }

    public String episodeName(Episode episode) {
        return text(episode.getId(), episode.getName(), TranslationStore.Text::name,
                c -> c.episodes, store::episodes);
    }

    public String episodeOverview(Episode episode) {
        return text(episode.getId(), episode.getOverview(), TranslationStore.Text::overview,
                c -> c.episodes, store::episodes);
    }

    public String genreName(Genre genre) {
        return genreName(genre.getId(), genre.getName());
    }

    /** A genre's name from its id and canonical name, for aggregate rows. */
    public String genreName(Long genreId, String canonical) {
        Optional<Cache> cache = cache();
        if (cache.isEmpty() || genreId == null) {
            return canonical;
        }
        Cache c = cache.get();
        if (c.genres == null) {
            c.genres = store.genres(c.language);
        }
        return c.genres.getOrDefault(genreId, canonical);
    }

    private String titleText(Title title, String canonical, Function<TranslationStore.TitleText, String> field) {
        return text(title.getId(), canonical, field, c -> c.titles, store::titles);
    }

    private <T> String text(Long id, String canonical, Function<T, String> field,
                            Function<Cache, Map<Long, Optional<T>>> map,
                            BiFunction<Collection<Long>, String, Map<Long, T>> loader) {
        Optional<Cache> cache = cache();
        if (cache.isEmpty() || id == null) {
            return canonical;
        }
        Cache c = cache.get();
        Map<Long, Optional<T>> known = map.apply(c);
        if (!known.containsKey(id)) {
            load(known, List.of(id), loader, c.language);
        }
        String translated = known.get(id).map(field).orElse(null);
        return translated == null ? canonical : translated;
    }

    private static <T> void load(Map<Long, Optional<T>> known, Collection<Long> ids,
                                 BiFunction<Collection<Long>, String, Map<Long, T>> loader, String language) {
        List<Long> missing = ids.stream().filter(id -> !known.containsKey(id)).distinct().toList();
        if (missing.isEmpty()) {
            return;
        }
        Map<Long, T> found = loader.apply(missing, language);
        // Absent is cached too, so an untranslated row is not asked for twice.
        missing.forEach(id -> known.put(id, Optional.ofNullable(found.get(id))));
    }

    private static <E> List<Long> ids(Collection<E> entities, Function<E, Long> id) {
        return entities == null ? List.of()
                : entities.stream().filter(Objects::nonNull).map(id).filter(Objects::nonNull).toList();
    }

    /**
     * Answers the rest of this request in {@code requested} rather than the
     * header's language. For the routes that take an explicit {@code language}
     * parameter, so the response is in the language that was just fetched.
     */
    public void useForThisRequest(Optional<String> requested) {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes != null) {
            attributes.setAttribute(CACHE, new Cache(requested.orElse(null)), RequestAttributes.SCOPE_REQUEST);
        }
    }

    /** This request's cache, or empty when the canonical text applies. */
    private Optional<Cache> cache() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes == null) {
            return Optional.empty();
        }
        Object existing = attributes.getAttribute(CACHE, RequestAttributes.SCOPE_REQUEST);
        Cache c;
        if (existing instanceof Cache found) {
            c = found;
        } else {
            c = new Cache(language.ofCurrentRequest().orElse(null));
            attributes.setAttribute(CACHE, c, RequestAttributes.SCOPE_REQUEST);
        }
        return c.language == null ? Optional.empty() : Optional.of(c);
    }

    private static final class Cache {
        final String language;
        final Map<Long, Optional<TranslationStore.TitleText>> titles = new HashMap<>();
        final Map<Long, Optional<TranslationStore.Text>> seasons = new HashMap<>();
        final Map<Long, Optional<TranslationStore.Text>> episodes = new HashMap<>();
        Map<Long, String> genres;

        Cache(String language) {
            this.language = language;
        }
    }
}

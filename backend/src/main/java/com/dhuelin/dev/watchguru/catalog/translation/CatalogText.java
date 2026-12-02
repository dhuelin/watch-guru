package com.dhuelin.dev.watchguru.catalog.translation;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Genre;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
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
 * <p>Lookups are cached for the length of the request. A library page asks
 * for the same series' name once per row and an episode list for one series
 * many times, so the cost is one query per title (and one more for its
 * episodes, if any are shown), not one per field.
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

    public String titleName(Title title) {
        return overlay(title, title.getPrimaryTitle(), TranslationStore.TitleText::name);
    }

    public String tagline(Title title) {
        return overlay(title, title.getTagline(), TranslationStore.TitleText::tagline);
    }

    public String overview(Title title) {
        return overlay(title, title.getOverview(), TranslationStore.TitleText::overview);
    }

    public String seasonName(Season season) {
        return seasonText(season, season.getName(), TranslationStore.Text::name);
    }

    public String seasonOverview(Season season) {
        return seasonText(season, season.getOverview(), TranslationStore.Text::overview);
    }

    public String episodeName(Episode episode) {
        return episodeText(episode, episode.getName(), TranslationStore.Text::name);
    }

    public String episodeOverview(Episode episode) {
        return episodeText(episode, episode.getOverview(), TranslationStore.Text::overview);
    }

    public String genreName(Genre genre) {
        Optional<Cache> cache = cache();
        if (cache.isEmpty() || genre.getId() == null) {
            return genre.getName();
        }
        Cache c = cache.get();
        if (c.genres == null) {
            c.genres = store.genres(c.language);
        }
        return c.genres.getOrDefault(genre.getId(), genre.getName());
    }

    private String overlay(Title title, String canonical, Function<TranslationStore.TitleText, String> field) {
        Optional<Cache> cache = cache();
        if (cache.isEmpty() || title.getId() == null) {
            return canonical;
        }
        Cache c = cache.get();
        Optional<TranslationStore.TitleText> text = c.titles.computeIfAbsent(
                title.getId(), id -> store.title(id, c.language));
        String translated = text.map(field).orElse(null);
        return translated == null ? canonical : translated;
    }

    private String seasonText(Season season, String canonical, Function<TranslationStore.Text, String> field) {
        Optional<Cache> cache = cache();
        if (cache.isEmpty() || season.getId() == null) {
            return canonical;
        }
        Cache c = cache.get();
        // getId() on the lazy association reads the foreign key without
        // loading the title.
        long titleId = season.getTitle().getId();
        Map<Long, TranslationStore.Text> seasons = c.seasons.computeIfAbsent(
                titleId, id -> store.seasons(id, c.language));
        return pick(seasons.get(season.getId()), canonical, field);
    }

    private String episodeText(Episode episode, String canonical, Function<TranslationStore.Text, String> field) {
        Optional<Cache> cache = cache();
        if (cache.isEmpty() || episode.getId() == null) {
            return canonical;
        }
        Cache c = cache.get();
        long titleId = episode.getTitle().getId();
        Map<Long, TranslationStore.Text> episodes = c.episodes.computeIfAbsent(
                titleId, id -> store.episodes(id, c.language));
        return pick(episodes.get(episode.getId()), canonical, field);
    }

    private static String pick(TranslationStore.Text text, String canonical,
                               Function<TranslationStore.Text, String> field) {
        String translated = text == null ? null : field.apply(text);
        return translated == null ? canonical : translated;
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
        if (existing instanceof Cache c) {
            return c.language == null ? Optional.empty() : Optional.of(c);
        }
        Cache created = new Cache(language.ofCurrentRequest().orElse(null));
        attributes.setAttribute(CACHE, created, RequestAttributes.SCOPE_REQUEST);
        return created.language == null ? Optional.empty() : Optional.of(created);
    }

    private static final class Cache {
        final String language;
        final Map<Long, Optional<TranslationStore.TitleText>> titles = new HashMap<>();
        final Map<Long, Map<Long, TranslationStore.Text>> seasons = new HashMap<>();
        final Map<Long, Map<Long, TranslationStore.Text>> episodes = new HashMap<>();
        Map<Long, String> genres;

        Cache(String language) {
            this.language = language;
        }
    }
}

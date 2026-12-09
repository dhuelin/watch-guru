package com.dhuelin.dev.watchguru.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Caching for provider search results.
 *
 * <p>Search is the highest-volume endpoint and the only one that was not cached
 * at all: title details and availability already have TTL-based freshness in the
 * database, but every keystroke-debounced search went straight to TMDB. Two apps
 * with search boxes is enough to start collecting 429s, which reach the user as
 * a search that simply failed.
 *
 * <p>Deliberately in-memory rather than in the database. These entries live for
 * a minute and exist to collapse a burst, not to be durable; putting them in
 * Postgres would mean writes on the read path for data that is stale almost
 * immediately.
 *
 * <p>The corollary is that this cache is per-instance. Behind several replicas
 * the hit rate falls but nothing breaks, and a shared cache can be introduced
 * later without changing any calling code.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    /** Cache of provider search pages, keyed by query, page and language. */
    public static final String SEARCH_CACHE = "tmdbSearch";

    /**
     * Cache of the trending list, keyed by page and language.
     *
     * <p>Shares the search cache's settings, which is generous rather than
     * wrong: this is one list per language that every user opening the search
     * tab asks for, so it collapses far more traffic than search does, and a
     * weekly chart is not less true a minute later.
     */
    public static final String TRENDING_CACHE = "tmdbTrending";

    /**
     * Provider lists the taste deck draws its cards from: recommendations of
     * a title, discover pages and genre names. The same for everybody who
     * liked the same title, so shared like trending.
     */
    public static final String TASTE_CACHE = "tmdbTaste";

    /**
     * A title's cast, by provider id and language. Kept for a day rather than
     * a minute: a cast hardly changes, and every viewer of a popular title
     * asks for the same one.
     */
    public static final String CAST_CACHE = "tmdbCast";

    @Bean
    CaffeineCacheManager cacheManager(TmdbProperties properties) {
        TmdbProperties.Search search = properties.search();

        CaffeineCacheManager manager = new CaffeineCacheManager(SEARCH_CACHE, TRENDING_CACHE, TASTE_CACHE);
        manager.setCaffeine(Caffeine.newBuilder()
                .expireAfterWrite(search.cacheTtl())
                .maximumSize(search.cacheMaxSize())
                // Required for the cache metrics actuator exposes; without it
                // the hit ratio is invisible and there is no way to tell whether
                // this is working.
                .recordStats());
        // search() always returns a page object, so nulls never arise; an empty
        // page is a real value and is cached like any other. That matters: a
        // user typing a title that does not exist is exactly the case that
        // would otherwise pound the provider with misses.
        manager.setAllowNullValues(false);
        manager.registerCustomCache(CAST_CACHE, Caffeine.newBuilder()
                .expireAfterWrite(java.time.Duration.ofHours(24))
                .maximumSize(5_000)
                .recordStats()
                .build());
        return manager;
    }
}

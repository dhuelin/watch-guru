package com.dhuelin.dev.watchguru.taste;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.config.CacheConfig;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.model.ProviderGenre;
import com.dhuelin.dev.watchguru.provider.model.ProviderSearchPage;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The provider lists behind the taste deck, cached.
 *
 * <p>A separate bean from {@link TasteService} only so the cache applies: a
 * call from a bean to its own cached method skips the cache.
 */
@Component
public class TasteCatalog {

    private final MetadataProvider provider;

    public TasteCatalog(MetadataProvider provider) {
        this.provider = provider;
    }

    @Cacheable(cacheNames = CacheConfig.TASTE_CACHE,
            key = "'rec|' + #type + '|' + #providerId + '|' + T(java.util.Objects).toString(#language)")
    public List<ProviderTitleSummary> recommendations(TitleType type, long providerId, String language) {
        return provider.recommendations(type, providerId, language);
    }

    @Cacheable(cacheNames = CacheConfig.TASTE_CACHE,
            key = "'disc|' + #type + '|' + #genreIds + '|' + #byVoteCount + '|' + #page + '|' "
                    + "+ T(java.util.Objects).toString(#language)")
    public ProviderSearchPage discover(TitleType type, List<Long> genreIds, boolean byVoteCount, int page,
                                       String language) {
        return provider.discover(type, genreIds, byVoteCount, page, language);
    }

    /** Provider genre id to its name, for one title type. */
    @Cacheable(cacheNames = CacheConfig.TASTE_CACHE,
            key = "'genres|' + #type + '|' + T(java.util.Objects).toString(#language)")
    public Map<Long, String> genreNames(TitleType type, String language) {
        return provider.genres(type, language).stream()
                .collect(Collectors.toUnmodifiableMap(ProviderGenre::providerId, ProviderGenre::name,
                        (a, b) -> a));
    }
}

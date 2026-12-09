package com.dhuelin.dev.watchguru.catalog.service;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.config.CacheConfig;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.model.ProviderCastMember;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * A title's main cast, read from the provider and kept for a day.
 *
 * <p>Not stored with the title: nothing else uses it, it would be one more
 * thing to keep fresh, and the title screen shows it below the fold where a
 * moment's wait is not noticed. A provider failure throws and is therefore
 * not cached, so the next viewer tries again.
 */
@Service
public class TitleCast {

    /** Enough for a row people scroll; the rest are minor parts. */
    static final int LIMIT = 15;

    private final MetadataProvider provider;

    public TitleCast(MetadataProvider provider) {
        this.provider = provider;
    }

    @Cacheable(cacheNames = CacheConfig.CAST_CACHE,
            key = "#type + '|' + #providerId + '|' + T(java.util.Objects).toString(#language)")
    public List<ProviderCastMember> cast(TitleType type, long providerId, String language) {
        return provider.cast(type, providerId, language, LIMIT);
    }
}

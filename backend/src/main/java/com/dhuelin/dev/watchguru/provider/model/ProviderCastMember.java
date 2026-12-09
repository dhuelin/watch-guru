package com.dhuelin.dev.watchguru.provider.model;

/**
 * One person in a title's cast, in billing order.
 *
 * @param character the role; for a series, the role in most episodes
 */
public record ProviderCastMember(
        long personId,
        String name,
        String character,
        String profilePath
) {
}

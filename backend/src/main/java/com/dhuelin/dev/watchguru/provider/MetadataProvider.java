package com.dhuelin.dev.watchguru.provider;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.provider.model.ProviderGenre;
import com.dhuelin.dev.watchguru.provider.model.ProviderOffer;
import com.dhuelin.dev.watchguru.provider.model.ProviderSearchPage;
import com.dhuelin.dev.watchguru.provider.model.ProviderSeasonDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleDetail;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;
import com.dhuelin.dev.watchguru.provider.model.ProviderWatchService;

import java.util.List;

/**
 * Source of film and series metadata.
 *
 * <p>Everything above this interface works in terms of the provider-neutral
 * records in {@code provider.model}, so swapping TMDB for another source — or
 * layering the IMDb bulk datasets alongside it — does not reach into the
 * catalog or tracking code.
 */
public interface MetadataProvider {

    /** Short name of the backing source, recorded for diagnostics. */
    String sourceName();

    /** Combined movie and series search, 1-based page numbering. */
    ProviderSearchPage search(String query, int page, String language);

    /**
     * What people are watching this week, films and series together.
     *
     * <p>The answer to an empty search box. A tracker whose search screen is
     * blank until something is typed gives a new user nothing to track, and
     * asks them to remember a title before the app is any use.
     *
     * <p>Returns the same summaries as {@link #search}, so a row here and a
     * result there are the same thing and are imported the same way.
     */
    ProviderSearchPage trending(int page, String language);

    ProviderTitleDetail fetchDetail(TitleType titleType, long providerId, String language);

    ProviderSeasonDetail fetchSeason(long seriesProviderId, int seasonNumber, String language);

    /** Ways to watch the title in the given ISO 3166-1 region. */
    List<ProviderOffer> fetchOffers(TitleType titleType, long providerId, String region);

    /** The provider's full list of streaming services for a region. */
    List<ProviderWatchService> listWatchServices(String region);

    /**
     * Titles the provider suggests for people who liked this one.
     *
     * <p>The strongest signal the taste deck has: after somebody says they
     * liked a title, these are what its next cards are drawn from. Defaults to
     * nothing so a provider without the endpoint still works, with a deck that
     * leans on {@link #discover} alone.
     */
    default List<ProviderTitleSummary> recommendations(TitleType titleType, long providerId, String language) {
        return List.of();
    }

    /**
     * One page of titles of one type, optionally in any of the given genres.
     *
     * @param byVoteCount true to rank by how many people rated a title (the
     *                    ones everybody recognises), false for current
     *                    popularity
     */
    default ProviderSearchPage discover(TitleType titleType, List<Long> genreIds, boolean byVoteCount,
                                        int page, String language) {
        return new ProviderSearchPage(List.of(), page, 0, 0);
    }

    /**
     * Popular anime, series and films (#263), what Search shows under its Anime filter
     * before anything is typed. Empty for a provider without discover.
     */
    default ProviderSearchPage popularAnime(int page, String language) {
        return new ProviderSearchPage(List.of(), page, 0, 0);
    }

    /** The provider's genre names for one title type, in the given language. */
    default List<ProviderGenre> genres(TitleType titleType, String language) {
        return List.of();
    }

    /**
     * The title's main cast, in billing order, at most {@code limit} people.
     * Defaults to nobody, so a provider without credits still works.
     */
    default List<com.dhuelin.dev.watchguru.provider.model.ProviderCastMember> cast(
            TitleType titleType, long providerId, String language, int limit) {
        return List.of();
    }

    /** The other catalogues whose ids {@link #findByExternalId} can resolve. */
    enum ExternalSource {
        IMDB("imdb_id"),
        TVDB("tvdb_id");

        private final String tmdbName;

        ExternalSource(String tmdbName) {
            this.tmdbName = tmdbName;
        }

        public String tmdbName() {
            return tmdbName;
        }
    }

    /**
     * The provider's own id for a title another catalogue knows by its id:
     * how an export that names everything by TheTVDB or IMDb id is matched
     * exactly rather than by name. Empty when the provider knows no title of
     * that type under that id, or has no such lookup.
     */
    default java.util.Optional<Long> findByExternalId(TitleType titleType, ExternalSource source, String externalId) {
        return java.util.Optional.empty();
    }
}

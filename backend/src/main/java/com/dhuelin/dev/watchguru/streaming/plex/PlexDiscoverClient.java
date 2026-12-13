package com.dhuelin.dev.watchguru.streaming.plex;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The Plex account's own Watchlist, on Plex's Discover service (#307).
 *
 * <p>Not a documented API: it is what Plex's own apps call, and what
 * Overseerr, Jellyseerr and PlexTraktSync use. Titles are named by Plex's own
 * id (a ratingKey, the same for every account); {@link #metadata} tells which
 * TMDB title one is. Every failure arrives as {@link PlexException}, a 401 as
 * an expired sign-in.
 */
@Component
public class PlexDiscoverClient {

    private static final String TOKEN_HEADER = "X-Plex-Token";

    /** Titles per watchlist page. */
    static final int PAGE_SIZE = 100;

    /** Pages read at most: 5,000 titles, far more than any watchlist holds. */
    static final int MAX_PAGES = 50;

    /** Plex's ids are short hex or digits; anything else is not sent back to it as a path. */
    private static final Pattern RATING_KEY = Pattern.compile("[A-Za-z0-9]{1,64}");

    private final RestClient client;
    private final String baseUrl;

    public PlexDiscoverClient(RestClient plexRestClient,
                              @Value("${watch-guru.plex.discover-url:https://discover.provider.plex.tv}")
                              String baseUrl) {
        this.client = plexRestClient;
        this.baseUrl = baseUrl;
    }

    /** Whether Plex could have given this id; only those are sent back to it. */
    public static boolean isRatingKey(String ratingKey) {
        return ratingKey != null && RATING_KEY.matcher(ratingKey).matches();
    }

    /**
     * The whole Watchlist, every page. Throws rather than answer with part of
     * it: a title missing from the answer would look removed.
     */
    public List<Item> watchlist(String token) {
        List<Item> all = new ArrayList<>();
        int start = 0;
        Integer expected = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            Container container;
            try {
                Envelope envelope = client.get()
                        .uri(UriComponentsBuilder.fromUriString(baseUrl)
                                // No filters, as Overseerr asks: whatever Plex
                                // lists is read, so nothing added here can be
                                // missing from the next read and look removed.
                                .path("/library/sections/watchlist/all")
                                .build().toUri())
                        .header(TOKEN_HEADER, token)
                        .header("X-Plex-Container-Start", Integer.toString(start))
                        .header("X-Plex-Container-Size", Integer.toString(PAGE_SIZE))
                        .retrieve()
                        .body(Envelope.class);
                container = envelope == null ? null : envelope.container();
            } catch (RestClientException e) {
                throw PlexException.from("reading your Watchlist", true, e);
            }
            if (container == null) {
                throw new PlexException("Plex returned no Watchlist", false);
            }
            // A list read only in part would make what is missing look
            // removed, so anything short of Plex's own total is an error.
            if (container.totalSize() == null) {
                throw new PlexException("Plex's Watchlist did not say how long it is", false);
            }
            int total = container.totalSize();
            if (expected != null && total != expected) {
                // Changed between pages: what moved across a page edge was
                // never read.
                throw new PlexException("Plex's Watchlist changed while it was read", false);
            }
            expected = total;
            List<Item> items = container.all();
            all.addAll(items);
            start += items.size();
            if (start >= total) {
                long distinct = all.stream().map(Item::ratingKey).distinct().count();
                if (distinct != total) {
                    throw new PlexException("Plex's Watchlist came back with " + distinct
                            + " of " + total + " titles", false);
                }
                return all;
            }
            if (items.isEmpty()) {
                throw new PlexException("Plex's Watchlist ended after " + start + " of " + total
                        + " titles", false);
            }
        }
        throw new PlexException("Plex's Watchlist did not end within " + MAX_PAGES + " pages", false);
    }

    /**
     * One title with the ids it is known by elsewhere.
     *
     * @return empty when Plex no longer has it
     */
    public Optional<Item> metadata(String token, String ratingKey) {
        if (!isRatingKey(ratingKey)) {
            return Optional.empty();
        }
        try {
            Envelope envelope = client.get()
                    .uri(UriComponentsBuilder.fromUriString(baseUrl)
                            .path("/library/metadata/{key}")
                            .buildAndExpand(ratingKey).encode().toUri())
                    .header(TOKEN_HEADER, token)
                    .retrieve()
                    .body(Envelope.class);
            if (envelope == null || envelope.container() == null) {
                return Optional.empty();
            }
            return envelope.container().all().stream().findFirst();
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (RestClientException e) {
            throw PlexException.from("looking up a title", true, e);
        }
    }

    /**
     * Films or series Plex finds by name, best first.
     *
     * @param movie films when true, series otherwise
     */
    public List<Item> search(String token, String query, boolean movie) {
        URI uri = UriComponentsBuilder.fromUriString(baseUrl)
                .path("/library/search")
                .queryParam("query", query)
                .queryParam("limit", 10)
                .queryParam("searchTypes", movie ? "movies" : "tv")
                .queryParam("searchProviders", "discover")
                .queryParam("includeMetadata", 1)
                .encode().build().toUri();
        SearchEnvelope envelope;
        try {
            envelope = client.get()
                    .uri(uri)
                    .header(TOKEN_HEADER, token)
                    .retrieve()
                    .body(SearchEnvelope.class);
        } catch (RestClientException e) {
            throw PlexException.from("searching for a title", true, e);
        }
        List<Item> found = new ArrayList<>();
        if (envelope == null || envelope.container() == null || envelope.container().groups() == null) {
            return found;
        }
        for (SearchGroup group : envelope.container().groups()) {
            if (group == null || group.results() == null) {
                continue;
            }
            for (SearchResult result : group.results()) {
                if (result != null && result.metadata() != null
                        && (movie ? "movie" : "show").equals(result.metadata().type())) {
                    found.add(result.metadata());
                }
            }
        }
        return found;
    }

    /** Puts a title on the Watchlist. */
    public void add(String token, String ratingKey) {
        change(token, ratingKey, "/actions/addToWatchlist", "adding to your Watchlist");
    }

    /** Takes a title off the Watchlist. */
    public void remove(String token, String ratingKey) {
        change(token, ratingKey, "/actions/removeFromWatchlist", "removing from your Watchlist");
    }

    private void change(String token, String ratingKey, String path, String what) {
        if (!isRatingKey(ratingKey)) {
            throw new PlexException("Not a Plex id: refused to send it", false);
        }
        try {
            client.put()
                    .uri(UriComponentsBuilder.fromUriString(baseUrl)
                            .path(path)
                            .queryParam("ratingKey", ratingKey)
                            .build().toUri())
                    .header(TOKEN_HEADER, token)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            throw PlexException.from(what, true, e);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Envelope(@JsonProperty("MediaContainer") Container container) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Container(Integer totalSize,
                     @JsonProperty("Metadata") List<Item> items,
                     @JsonProperty("Video") List<Item> videos,
                     @JsonProperty("Directory") List<Item> directories) {

        /** Every entry, whichever of the shapes Plex has answered in. */
        List<Item> all() {
            List<Item> found = new ArrayList<>();
            if (items != null) {
                found.addAll(items);
            }
            if (videos != null) {
                found.addAll(videos);
            }
            if (directories != null) {
                found.addAll(directories);
            }
            return found;
        }
    }

    /**
     * A film or series on Plex.
     *
     * @param type  "movie" or "show"
     * @param guids the ids it is known by elsewhere, as {@code tmdb://603};
     *              only {@link #metadata} carries them
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Item(String ratingKey, String type, String title, Integer year,
                       @JsonProperty("Guid") List<PlexResponses.Guid> guids) {

        /** The TMDB id among {@link #guids}, if Plex knows one. */
        public Optional<Long> tmdbId() {
            if (guids == null) {
                return Optional.empty();
            }
            for (PlexResponses.Guid guid : guids) {
                if (guid != null && guid.id() != null && guid.id().startsWith("tmdb://")) {
                    try {
                        return Optional.of(Long.parseLong(guid.id().substring("tmdb://".length())));
                    } catch (NumberFormatException e) {
                        return Optional.empty();
                    }
                }
            }
            return Optional.empty();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SearchEnvelope(@JsonProperty("MediaContainer") SearchContainer container) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SearchContainer(@JsonProperty("SearchResults") List<SearchGroup> groups) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SearchGroup(String id, @JsonProperty("SearchResult") List<SearchResult> results) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SearchResult(@JsonProperty("Metadata") Item metadata) {
    }
}

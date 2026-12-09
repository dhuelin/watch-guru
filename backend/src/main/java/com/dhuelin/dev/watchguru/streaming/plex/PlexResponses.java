package com.dhuelin.dev.watchguru.streaming.plex;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.ArrayList;
import java.util.List;

/**
 * The parts of Plex's JSON this service reads, and nothing more.
 *
 * <p>Every record ignores what it does not name. Plex adds fields freely, and a
 * sync that broke on the first unknown one would break on Plex's schedule
 * rather than ours.
 */
public final class PlexResponses {

    private PlexResponses() {
    }

    /** A sign-in in progress, from {@code /api/v2/pins}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Pin(Long id, String code, String authToken) {
    }

    /** The signed-in account, from {@code /api/v2/user}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record User(Long id, String username, String title) {
    }

    /** A device on the account, from {@code /api/v2/resources}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Resource(String name, String provides, String clientIdentifier, Boolean owned,
                           String accessToken, List<Connection> connections) {

        public boolean isOwnedServer() {
            return Boolean.TRUE.equals(owned) && provides != null
                    && List.of(provides.split(",")).contains("server");
        }
    }

    /** One way of reaching a server. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Connection(String uri, Boolean local, Boolean relay) {
    }

    /** {@code { "MediaContainer": { ... } }}, the envelope every server answer has. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record HistoryEnvelope(@JsonProperty("MediaContainer") HistoryContainer container) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record HistoryContainer(Integer size, Integer totalSize,
                                   @JsonProperty("Metadata") List<HistoryItem> items) {
    }

    /**
     * One viewing in a server's history.
     *
     * @param viewedAt epoch seconds
     * @param year     a film's release year; on an episode, that episode's air
     *                 year, which is why it is ignored there
     * @param key      where the item's own record is on the server,
     *                 {@code /library/metadata/<id>}; absent once it has been
     *                 deleted from the library
     * @param grandparentKey the same for an episode's series
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record HistoryItem(String historyKey, String ratingKey, String type, String title,
                              String grandparentTitle, Integer parentIndex, Integer index,
                              Integer year, String originallyAvailableAt, Long viewedAt,
                              Long accountID, String key, String grandparentKey) {

        /** An entry as servers described it before the keys were read. */
        public HistoryItem(String historyKey, String ratingKey, String type, String title,
                           String grandparentTitle, Integer parentIndex, Integer index,
                           Integer year, String originallyAvailableAt, Long viewedAt, Long accountID) {
            this(historyKey, ratingKey, type, title, grandparentTitle, parentIndex, index, year,
                    originallyAvailableAt, viewedAt, accountID, null, null);
        }

        /**
         * The record that says which title this is: the series for an
         * episode, the film itself otherwise.
         */
        public String titleKey() {
            return "episode".equalsIgnoreCase(type) ? grandparentKey : key;
        }
    }

    /** {@code { "MediaContainer": { "Metadata": [ ... ] } }} for one library item. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MetadataEnvelope(@JsonProperty("MediaContainer") MetadataContainer container) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MetadataContainer(@JsonProperty("Metadata") List<LibraryItem> items) {
    }

    /**
     * A film or series in a library, for the ids it is known by elsewhere.
     *
     * @param guid  the item's own id. With Plex's current agents an opaque
     *              {@code plex://} id; with the older ones the external id
     *              itself, as {@code com.plexapp.agents.themoviedb://1396?lang=en}
     * @param guids the external ids, as {@code tmdb://1396}, {@code imdb://tt0903747}
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LibraryItem(String guid, @JsonProperty("Guid") List<Guid> guids) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Guid(String id) {
    }

    /**
     * Which title a library item is, in ids the catalogue understands.
     *
     * @param tmdbId the provider's id, or null
     * @param imdbId {@code tt...}, or null
     */
    public record ExternalIds(Long tmdbId, String imdbId) {

        public static final ExternalIds NONE = new ExternalIds(null, null);

        static ExternalIds of(LibraryItem item) {
            if (item == null) {
                return NONE;
            }
            Long tmdb = null;
            String imdb = null;
            List<String> ids = new ArrayList<>();
            if (item.guids() != null) {
                item.guids().forEach(g -> ids.add(g == null ? null : g.id()));
            }
            ids.add(item.guid());
            for (String id : ids) {
                if (id == null || !id.contains("://")) {
                    continue;
                }
                String value = id.substring(id.indexOf("://") + 3).split("[?/]", 2)[0];
                if (value.isBlank()) {
                    continue;
                }
                if (tmdb == null && (id.startsWith("tmdb://") || id.startsWith("com.plexapp.agents.themoviedb://"))
                        && value.chars().allMatch(Character::isDigit) && value.length() <= 12) {
                    tmdb = Long.parseLong(value);
                } else if (imdb == null && (id.startsWith("imdb://") || id.startsWith("com.plexapp.agents.imdb://"))
                        && value.matches("tt\\d{5,12}")) {
                    imdb = value;
                }
            }
            return new ExternalIds(tmdb, imdb);
        }
    }
}

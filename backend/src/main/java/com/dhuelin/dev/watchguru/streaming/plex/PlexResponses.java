package com.dhuelin.dev.watchguru.streaming.plex;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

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
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record HistoryItem(String historyKey, String ratingKey, String type, String title,
                              String grandparentTitle, Integer parentIndex, Integer index,
                              Integer year, String originallyAvailableAt, Long viewedAt,
                              Long accountID) {
    }
}

package com.dhuelin.dev.watchguru.streaming.plex;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** What is sent to Plex Discover (#307), and that what comes back is read. */
class PlexDiscoverClientTest {

    private static final String BASE = "https://discover.provider.plex.tv";

    private MockRestServiceServer server;
    private PlexDiscoverClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new PlexDiscoverClient(builder.build(), BASE);
    }

    @Test
    @DisplayName("the Watchlist is read page by page until Plex's total is reached")
    void readsEveryPage() {
        String url = BASE + "/library/sections/watchlist/all";
        server.expect(requestTo(url))
                .andExpect(header("X-Plex-Token", "token"))
                .andExpect(header("X-Plex-Container-Start", "0"))
                .andRespond(withSuccess(page(PlexDiscoverClient.PAGE_SIZE, 0, PlexDiscoverClient.PAGE_SIZE + 1),
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(url))
                .andExpect(header("X-Plex-Container-Start", Integer.toString(PlexDiscoverClient.PAGE_SIZE)))
                .andRespond(withSuccess(page(1, PlexDiscoverClient.PAGE_SIZE, PlexDiscoverClient.PAGE_SIZE + 1),
                        MediaType.APPLICATION_JSON));

        assertThat(client.watchlist("token")).hasSize(PlexDiscoverClient.PAGE_SIZE + 1)
                .first().satisfies(item -> {
                    assertThat(item.ratingKey()).isEqualTo("k0");
                    assertThat(item.type()).isEqualTo("movie");
                });
        server.verify();
    }

    @Test
    @DisplayName("a Watchlist that cannot be read is an error, never an empty list")
    void failedReadThrows() {
        server.expect(requestTo(BASE + "/library/sections/watchlist/all"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> client.watchlist("token"))
                .isInstanceOfSatisfying(PlexException.class, e -> assertThat(e.isAuthFailure()).isTrue());
    }

    @Test
    @DisplayName("a list cut short, or without its length, is an error, never part of the list")
    void partialReadThrows() {
        String url = BASE + "/library/sections/watchlist/all";
        // Entries in a shape not read, while Plex says three titles are there.
        server.expect(requestTo(url)).andRespond(withSuccess(
                "{\"MediaContainer\":{\"totalSize\":3,\"Other\":[{\"ratingKey\":\"a\"}]}}",
                MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.watchlist("token")).isInstanceOf(PlexException.class);

        server.reset();
        server.expect(requestTo(url)).andRespond(withSuccess(page(2, 0, 2).replace("\"totalSize\":2,", ""),
                MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.watchlist("token")).isInstanceOf(PlexException.class);

        server.reset();
        // The first page again where the second should be: two titles, three said.
        server.expect(requestTo(url)).andRespond(withSuccess(page(2, 0, 3), MediaType.APPLICATION_JSON));
        server.expect(requestTo(url)).andRespond(withSuccess(page(1, 0, 3), MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.watchlist("token")).isInstanceOf(PlexException.class);

        server.reset();
        // A title removed on Plex between the pages: the total shrinks.
        server.expect(requestTo(url)).andRespond(withSuccess(page(2, 0, 3), MediaType.APPLICATION_JSON));
        server.expect(requestTo(url)).andRespond(withSuccess(page(0, 2, 2), MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.watchlist("token")).isInstanceOf(PlexException.class);
    }

    @Test
    @DisplayName("entries Plex sends as Video or Directory are read too")
    void readsOtherShapes() {
        server.expect(requestTo(BASE + "/library/sections/watchlist/all")).andRespond(withSuccess(
                "{\"MediaContainer\":{\"totalSize\":2,\"Video\":[{\"ratingKey\":\"v1\",\"type\":\"movie\"}],"
                        + "\"Directory\":[{\"ratingKey\":\"d1\",\"type\":\"show\"}]}}",
                MediaType.APPLICATION_JSON));

        assertThat(client.watchlist("token")).extracting(PlexDiscoverClient.Item::ratingKey)
                .containsExactly("v1", "d1");
    }

    @Test
    @DisplayName("metadata gives the TMDB id; a title Plex no longer has is empty")
    void readsTheTmdbId() {
        server.expect(requestTo(BASE + "/library/metadata/5d776b59ad5437001f79c6f8"))
                .andRespond(withSuccess("""
                        {"MediaContainer":{"Metadata":[{"ratingKey":"5d776b59ad5437001f79c6f8","type":"movie",
                        "title":"The Matrix","year":1999,
                        "Guid":[{"id":"imdb://tt0133093"},{"id":"tmdb://603"},{"id":"tvdb://169"}]}]}}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/library/metadata/gone"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(client.metadata("token", "5d776b59ad5437001f79c6f8"))
                .get().satisfies(item -> assertThat(item.tmdbId()).contains(603L));
        assertThat(client.metadata("token", "gone")).isEmpty();
        // Not a Plex id: never sent.
        assertThat(client.metadata("token", "../users")).isEmpty();
    }

    @Test
    @DisplayName("search asks Discover for one kind of title and keeps only that kind")
    void searches() {
        server.expect(requestTo(BASE + "/library/search?query=The%20Matrix&limit=10&searchTypes=movies"
                        + "&searchProviders=discover&includeMetadata=1"))
                .andRespond(withSuccess("""
                        {"MediaContainer":{"SearchResults":[{"id":"external","SearchResult":[
                        {"score":0.9,"Metadata":{"ratingKey":"a1","type":"movie","title":"The Matrix","year":1999}},
                        {"score":0.5,"Metadata":{"ratingKey":"a2","type":"show","title":"The Matrix","year":2020}}
                        ]}]}}
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.search("token", "The Matrix", true))
                .extracting(PlexDiscoverClient.Item::ratingKey).containsExactly("a1");
    }

    @Test
    @DisplayName("adding and removing are PUTs with Plex's id")
    void addsAndRemoves() {
        server.expect(requestTo(BASE + "/actions/addToWatchlist?ratingKey=a1"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(header("X-Plex-Token", "token"))
                .andRespond(withSuccess());
        server.expect(requestTo(BASE + "/actions/removeFromWatchlist?ratingKey=a2"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withSuccess());

        client.add("token", "a1");
        client.remove("token", "a2");
        server.verify();
    }

    private static String page(int size, int from, int total) {
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < size; i++) {
            if (i > 0) {
                items.append(',');
            }
            items.append("{\"ratingKey\":\"k").append(from + i).append("\",\"type\":\"movie\",\"title\":\"T\"}");
        }
        return "{\"MediaContainer\":{\"totalSize\":" + total + ",\"Metadata\":[" + items + "]}}";
    }
}

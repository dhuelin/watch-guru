package com.dhuelin.dev.watchguru.streaming.plex;

import com.dhuelin.dev.watchguru.config.PlexProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** What is sent to Plex, and that what comes back is read. */
class PlexClientTest {

    private MockRestServiceServer server;
    private PlexClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        PlexProperties properties = new PlexProperties("client-id", "Watch Guru", "https://plex.tv",
                "https://app.plex.tv/auth", Duration.ofMinutes(15), 100, 20, 200, Duration.ZERO, Duration.ofSeconds(4),
                Duration.ofSeconds(15), false, "watchguru://plex/callback", Duration.ofMinutes(30), Duration.ofHours(24));
        client = new PlexClient(builder.build(), properties);
    }

    @Test
    @DisplayName("history asks for the owner's viewing after the cursor, oldest first, and reads it")
    void readsHistory() {
        server.expect(requestTo("https://1-2-3-4.abc.plex.direct:32400/status/sessions/history/all"
                        + "?sort=viewedAt:asc&accountID=1&viewedAt%3E=1700000000"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("X-Plex-Token", "server-token"))
                .andExpect(header("X-Plex-Container-Start", "0"))
                .andExpect(header("X-Plex-Container-Size", "100"))
                .andRespond(withSuccess("""
                        {"MediaContainer":{"size":1,"Metadata":[{"historyKey":"/status/sessions/history/9",
                        "ratingKey":"101","type":"episode","title":"In Perpetuity",
                        "grandparentTitle":"Severance","parentIndex":1,"index":3,
                        "viewedAt":1700000100,"accountID":1,"deviceID":4}]}}
                        """, MediaType.APPLICATION_JSON));

        var history = client.history(URI.create("https://1-2-3-4.abc.plex.direct:32400"),
                "server-token", 1_700_000_000L, 0);

        assertThat(history.items()).singleElement().satisfies(item -> {
            assertThat(item.grandparentTitle()).isEqualTo("Severance");
            assertThat(item.parentIndex()).isEqualTo(1);
            assertThat(item.index()).isEqualTo(3);
            assertThat(item.viewedAt()).isEqualTo(1_700_000_100L);
        });
        server.verify();
    }

    @Test
    @DisplayName("an empty history has no Metadata at all, which is not an error")
    void readsAnEmptyHistory() {
        server.expect(requestTo("https://1-2-3-4.abc.plex.direct/status/sessions/history/all"
                        + "?sort=viewedAt:asc&accountID=1"))
                .andRespond(withSuccess("{\"MediaContainer\":{\"size\":0}}", MediaType.APPLICATION_JSON));

        assertThat(client.history(URI.create("https://1-2-3-4.abc.plex.direct"), "t", null, 0).items())
                .isNull();
    }

    @Test
    @DisplayName("servers are read from the account's resources, owned or not")
    void readsResources() {
        server.expect(requestTo("https://plex.tv/api/v2/resources?includeHttps=1&includeRelay=1"))
                .andExpect(header("X-Plex-Token", "plex-token"))
                .andRespond(withSuccess("""
                        [{"name":"Living room","provides":"server","clientIdentifier":"abc","owned":true,
                          "accessToken":"server-token","connections":[{"protocol":"https",
                          "uri":"https://1-2-3-4.abc.plex.direct:32400","local":false,"relay":false}]},
                         {"name":"Phone","provides":"client,player","owned":true}]
                        """, MediaType.APPLICATION_JSON));

        var resources = client.resources("plex-token");

        assertThat(resources).hasSize(2);
        assertThat(resources.get(0).isOwnedServer()).isTrue();
        assertThat(resources.get(1).isOwnedServer()).isFalse();
    }
}

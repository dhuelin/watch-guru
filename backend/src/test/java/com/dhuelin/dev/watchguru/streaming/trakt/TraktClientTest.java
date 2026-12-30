package com.dhuelin.dev.watchguru.streaming.trakt;

import com.dhuelin.dev.watchguru.config.TraktProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Which of Trakt's two hosts each call goes to (#489): the token calls to its
 * sign-in host, the data calls to its API host. And what a token call that
 * failed means: connect again, fix the application, or try later.
 */
class TraktClientTest {

    private static final String API = "https://api.trakt.test";
    private static final String AUTH = "https://auth.trakt.test";
    private static final String CALLBACK = "https://api.watch-guru.test/callback";
    private static final String TOKEN = """
            {"access_token":"access-2","refresh_token":"refresh-2","expires_in":604800,
             "created_at":1798243200,"scope":"public","token_type":"bearer"}""";

    private MockRestServiceServer server;
    private TraktClient client;

    @BeforeEach
    void setUp() {
        client = clientFor(AUTH);
    }

    private TraktClient clientFor(String authBaseUrl) {
        return clientFor(authBaseUrl, null);
    }

    private TraktClient clientFor(String authBaseUrl, String clientSecret) {
        TraktProperties properties = new TraktProperties(
                "test-client", clientSecret, API, authBaseUrl, authBaseUrl + "/oauth/authorize", "",
                100, 20, Duration.ofMinutes(10), Duration.ofSeconds(5), Duration.ofSeconds(15),
                "watchguru://trakt/callback", 200, Duration.ofSeconds(1), Duration.ofHours(24));
        // As TraktClientConfig builds it: based on the API host, with the
        // headers that name the application on every call.
        RestClient.Builder builder = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .defaultHeader("trakt-api-version", "2")
                .defaultHeader("trakt-api-key", properties.clientId());
        server = MockRestServiceServer.bindTo(builder).build();
        return new TraktClient(builder.build(), properties);
    }

    @Test
    @DisplayName("the code is exchanged on the sign-in host, with the application's headers")
    void exchangesOnTheSignInHost() {
        server.expect(requestTo(AUTH + "/oauth/token"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("trakt-api-key", "test-client"))
                .andExpect(header("trakt-api-version", "2"))
                .andExpect(jsonPath("$.grant_type").value("authorization_code"))
                .andExpect(jsonPath("$.code").value("the-code"))
                .andExpect(jsonPath("$.redirect_uri").value("https://api.watch-guru.test/callback"))
                .andExpect(jsonPath("$.client_id").value("test-client"))
                .andExpect(jsonPath("$.code_verifier").value("the-verifier"))
                .andExpect(jsonPath("$.client_secret").doesNotExist())
                .andRespond(withSuccess(TOKEN, MediaType.APPLICATION_JSON));

        TraktResponses.Token token = client.exchange("the-code", "https://api.watch-guru.test/callback",
                "the-verifier");

        assertThat(token.accessToken()).isEqualTo("access-2");
        assertThat(token.refreshToken()).isEqualTo("refresh-2");
        server.verify();
    }

    @Test
    @DisplayName("a token is renewed on the sign-in host")
    void renewsOnTheSignInHost() {
        server.expect(requestTo(AUTH + "/oauth/token"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.grant_type").value("refresh_token"))
                .andExpect(jsonPath("$.refresh_token").value("refresh-1"))
                .andExpect(jsonPath("$.client_id").value("test-client"))
                .andExpect(jsonPath("$.client_secret").doesNotExist())
                .andRespond(withSuccess(TOKEN, MediaType.APPLICATION_JSON));

        assertThat(client.refresh("refresh-1", "https://api.watch-guru.test/callback").accessToken())
                .isEqualTo("access-2");
        server.verify();
    }

    @Test
    @DisplayName("the account of a token is read from the API host, by the id that stays")
    void readsWhoseTokenItIs() {
        server.expect(requestTo(API + "/users/settings"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer access-1"))
                .andRespond(withSuccess("""
                        {"user":{"username":"sean","ids":{"slug":"sean","uuid":"b6589fc6"},"vip":true},
                         "account":{"timezone":"Europe/Zurich"}}""", MediaType.APPLICATION_JSON));

        assertThat(client.account("access-1")).contains("uuid:b6589fc6");
        server.verify();
    }

    @Test
    @DisplayName("an account Trakt does not name, or does not answer about, is no failure")
    void doesNotKnowWhoseTokenItIs() {
        server.expect(requestTo(API + "/users/settings"))
                .andRespond(withSuccess("{\"user\":{\"ids\":{\"slug\":\"sean\"}}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(API + "/users/settings"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(API + "/users/settings"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThat(client.account("access-1")).contains("slug:sean");
        assertThat(client.account("access-1")).isEmpty();
        assertThat(client.account("access-1")).isEmpty();
    }

    @Test
    @DisplayName("a token is revoked on the sign-in host")
    void revokesOnTheSignInHost() {
        server.expect(requestTo(AUTH + "/oauth/revoke"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.token").value("access-1"))
                .andExpect(jsonPath("$.client_id").value("test-client"))
                .andExpect(jsonPath("$.client_secret").doesNotExist())
                .andRespond(withSuccess());

        client.revoke("access-1");

        server.verify();
    }

    @Test
    @DisplayName("a client secret, when one is set, goes with the token calls; an authorisation without a verifier sends none")
    void sendsASecretOnlyWhenSet() {
        client = clientFor(AUTH, "test-secret");
        server.expect(requestTo(AUTH + "/oauth/token"))
                .andExpect(jsonPath("$.client_secret").value("test-secret"))
                .andExpect(jsonPath("$.code_verifier").doesNotExist())
                .andRespond(withSuccess(TOKEN, MediaType.APPLICATION_JSON));
        server.expect(requestTo(AUTH + "/oauth/token"))
                .andExpect(jsonPath("$.grant_type").value("refresh_token"))
                .andExpect(jsonPath("$.client_secret").value("test-secret"))
                .andRespond(withSuccess(TOKEN, MediaType.APPLICATION_JSON));
        server.expect(requestTo(AUTH + "/oauth/revoke"))
                .andExpect(jsonPath("$.client_secret").value("test-secret"))
                .andRespond(withSuccess());

        client.exchange("the-code", CALLBACK, null);
        client.refresh("refresh-1", CALLBACK);
        client.revoke("access-1");

        server.verify();
    }

    @Test
    @DisplayName("a revoke Trakt refuses does not stop the disconnect")
    void refusedRevokeIsNotFatal() {
        server.expect(requestTo(AUTH + "/oauth/revoke"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        client.revoke("access-1");

        server.verify();
    }

    @Test
    @DisplayName("a blank client secret is not sent")
    void doesNotSendABlankSecret() {
        client = clientFor(AUTH, "  ");
        server.expect(requestTo(AUTH + "/oauth/token"))
                .andExpect(jsonPath("$.client_secret").doesNotExist())
                .andRespond(withSuccess(TOKEN, MediaType.APPLICATION_JSON));

        client.refresh("refresh-1", CALLBACK);

        server.verify();
    }

    @Test
    @DisplayName("history is still read from the API host")
    void readsHistoryFromTheApiHost() {
        server.expect(requestTo(API + "/sync/history?page=1&limit=100"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer access-1"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        assertThat(client.history("access-1", null, null, 1).items()).isEmpty();
        server.verify();
    }

    @Test
    @DisplayName("history is asked for between two instants, and Trakt's page count is passed on")
    void readsAStretchOfHistory() {
        server.expect(requestTo(API + "/sync/history?page=2&limit=100"
                        + "&start_at=2020-01-01T00:00:00Z&end_at=2024-05-01T10:00:01Z"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON)
                        .header("X-Pagination-Page-Count", "7"));

        TraktResponses.HistoryPage page = client.history("access-1",
                Instant.parse("2020-01-01T00:00:00Z"), Instant.parse("2024-05-01T10:00:01Z"), 2);

        assertThat(page.pageCount()).isEqualTo(7);
        server.verify();
    }

    @Test
    @DisplayName("an answer without a page count is read all the same, the count as not said")
    void missingPageCount() {
        server.expect(requestTo(API + "/sync/history?page=1&limit=100"))
                .andRespond(withSuccess("""
                        [{"id": 1, "watched_at": "2024-05-01T10:00:00.000Z", "action": "scrobble",
                          "type": "movie", "movie": {"title": "Heat", "year": 1995, "ids": {"trakt": 1}}}]
                        """, MediaType.APPLICATION_JSON));

        TraktResponses.HistoryPage page = client.history("access-1", null, null, 1);

        // The sync does not go by the count: it reads on until a page comes
        // back empty (TraktHistoryReadTest).
        assertThat(page.items()).hasSize(1);
        assertThat(page.pageCount()).isZero();
        server.verify();
    }

    @Test
    @DisplayName("a sign-in host written with a closing slash still gives one slash")
    void closingSlashOnTheSignInHost() {
        client = clientFor(AUTH + "/");
        server.expect(requestTo(AUTH + "/oauth/token"))
                .andRespond(withSuccess(TOKEN, MediaType.APPLICATION_JSON));

        client.refresh("refresh-1", "https://api.watch-guru.test/callback");

        server.verify();
    }

    @Test
    @DisplayName("a refresh token Trakt refuses by name means reconnect, and the failure says what Trakt said")
    void refusedRenewalIsAnAuthFailure() {
        server.expect(requestTo(AUTH + "/oauth/token"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":\"invalid_grant\",\"error_description\":\"session not found\"}"));

        assertThatThrownBy(() -> client.refresh("spent", CALLBACK))
                .isInstanceOfSatisfying(TraktException.class, e -> {
                    assertThat(e.isAuthFailure()).isTrue();
                    assertThat(e.isApplicationRefused()).isFalse();
                    assertThat(e.getMessage()).contains("400", "invalid_grant", "session not found");
                });
    }

    @Test
    @DisplayName("a 401 that names no error means reconnect too")
    void bareUnauthorisedIsAnAuthFailure() {
        server.expect(requestTo(AUTH + "/oauth/token")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> client.refresh("spent", CALLBACK))
                .isInstanceOfSatisfying(TraktException.class, e -> {
                    assertThat(e.isAuthFailure()).isTrue();
                    assertThat(e.isApplicationRefused()).isFalse();
                });
    }

    @Test
    @DisplayName("a refusal of the application itself is nobody's reconnect")
    void refusedApplicationIsNotAnAuthFailure() {
        record Refusal(HttpStatus status, String body) {
        }
        for (Refusal refusal : new Refusal[] {
                // A wrong or missing client secret.
                new Refusal(HttpStatus.UNAUTHORIZED, "{\"error\":\"invalid_client\"}"),
                new Refusal(HttpStatus.BAD_REQUEST, "{\"error\":\"invalid_client\"}"),
                // A redirect URI that is not the registered one.
                new Refusal(HttpStatus.BAD_REQUEST,
                        "{\"error\":\"invalid_request\",\"error_description\":\"redirect_uri mismatch\"}"),
                // An application Trakt no longer lists as approved.
                new Refusal(HttpStatus.FORBIDDEN, ""),
                // A refusal in a shape nobody documented.
                new Refusal(HttpStatus.BAD_REQUEST, "<html>Bad Request</html>")}) {
            server.reset();
            server.expect(requestTo(AUTH + "/oauth/token"))
                    .andRespond(withStatus(refusal.status())
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(refusal.body()));

            assertThatThrownBy(() -> client.refresh("refresh-1", CALLBACK))
                    .as("answer %s", refusal)
                    .isInstanceOfSatisfying(TraktException.class, e -> {
                        assertThat(e.isAuthFailure()).isFalse();
                        assertThat(e.isApplicationRefused()).isTrue();
                    });
        }
    }

    @Test
    @DisplayName("a renewal Trakt could not serve means try again later")
    void unservedRenewalIsNotAnAuthFailure() {
        for (HttpStatus status : new HttpStatus[] {
                HttpStatus.REQUEST_TIMEOUT, HttpStatus.TOO_MANY_REQUESTS,
                HttpStatus.BAD_GATEWAY, HttpStatus.SERVICE_UNAVAILABLE}) {
            server.reset();
            server.expect(requestTo(AUTH + "/oauth/token")).andRespond(withStatus(status));

            assertThatThrownBy(() -> client.refresh("refresh-1", CALLBACK))
                    .as("answer %s", status)
                    .isInstanceOfSatisfying(TraktException.class, e -> {
                        assertThat(e.isAuthFailure()).isFalse();
                        assertThat(e.isApplicationRefused()).isFalse();
                    });
        }
    }

    @Test
    @DisplayName("no answer at all means try again later")
    void unreachableIsNotAnAuthFailure() {
        server.expect(requestTo(AUTH + "/oauth/token")).andRespond(withException(new IOException("timed out")));

        assertThatThrownBy(() -> client.refresh("refresh-1", CALLBACK))
                .isInstanceOfSatisfying(TraktException.class, e -> {
                    assertThat(e.isAuthFailure()).isFalse();
                    assertThat(e.isApplicationRefused()).isFalse();
                    assertThat(e.getMessage()).contains("could not be reached");
                });
    }

    @Test
    @DisplayName("an answer without the optional fields is still a token pair")
    void readsATokenAnswerWithoutLifetimeOrDate() {
        server.expect(requestTo(AUTH + "/oauth/token"))
                .andRespond(withSuccess(
                        "{\"access_token\":\"access-2\",\"refresh_token\":\"refresh-2\",\"token_type\":\"bearer\"}",
                        MediaType.APPLICATION_JSON));

        TraktResponses.Token token = client.refresh("refresh-1", CALLBACK);

        assertThat(token.accessToken()).isEqualTo("access-2");
        assertThat(token.refreshToken()).isEqualTo("refresh-2");
        assertThat(token.expiresIn()).isNull();
        // Kept, and renewed at the next sync, since nobody said how long it lasts.
        Instant now = Instant.parse("2026-12-26T12:00:00Z");
        TraktTokens kept = TraktTokens.from(token, null, now);
        assertThat(kept.refreshToken()).isEqualTo("refresh-2");
        assertThat(kept.needsRenewal(now)).isTrue();
    }

    @Test
    @DisplayName("an answer that cannot be read is neither a reconnect nor called unreachable")
    void unreadableAnswerIsNotAnAuthFailure() {
        record Answer(MediaType type, String body) {
        }
        for (Answer answer : new Answer[] {
                new Answer(MediaType.APPLICATION_JSON, "<html>one moment</html>"),
                new Answer(MediaType.APPLICATION_JSON, "{\"access_token\":{\"secret-inside\":true}}"),
                new Answer(MediaType.TEXT_HTML, "<html>one moment</html>")}) {
            server.reset();
            server.expect(requestTo(AUTH + "/oauth/token")).andRespond(withSuccess(answer.body(), answer.type()));

            assertThatThrownBy(() -> client.refresh("refresh-1", CALLBACK))
                    .as("answer %s", answer)
                    .isInstanceOfSatisfying(TraktException.class, e -> {
                        assertThat(e.isAuthFailure()).isFalse();
                        assertThat(e.isApplicationRefused()).isFalse();
                        assertThat(e.getMessage()).contains("could not be read")
                                .doesNotContain("could not be reached")
                                // The message is logged and kept with the sync run.
                                .doesNotContain("secret-inside").doesNotContain("one moment");
                    });
        }
    }

    @Test
    @DisplayName("a 200 without an access token is not a reconnect")
    void answerWithoutATokenIsNotAnAuthFailure() {
        server.expect(requestTo(AUTH + "/oauth/token"))
                .andRespond(withSuccess("{\"token_type\":\"bearer\"}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.refresh("refresh-1", CALLBACK))
                .isInstanceOfSatisfying(TraktException.class, e -> {
                    assertThat(e.isAuthFailure()).isFalse();
                    assertThat(e.getMessage()).contains("without an access token");
                });
    }
}

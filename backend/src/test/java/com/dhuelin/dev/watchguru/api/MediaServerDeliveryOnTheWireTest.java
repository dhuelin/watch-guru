package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.streaming.mediaserver.MediaServerWebhookService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Deliveries as bytes to the running server (#601).
 *
 * <p>MockMvc's {@code multipart()} sends no body, and which of the
 * controller's methods Spring picks depends on whether there is one: a mapping
 * that left every real Plex message unanswered passed there.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@Import(PostgresTestConfig.class)
class MediaServerDeliveryOnTheWireTest {

    private static final String JSON = "{\"SeriesName\": \"Élite\"}";

    @Value("${local.server.port}")
    private int port;
    @MockitoBean
    private MediaServerWebhookService webhooks;

    private int post(String service, String contentType, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/v1/webhooks/" + service + "/1.secret"))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    private static String form(String field) {
        return "--edge\r\nContent-Disposition: form-data; name=\"" + field + "\"\r\n"
                + "Content-Type: application/json\r\n\r\n" + JSON + "\r\n"
                + "--edge\r\nContent-Disposition: form-data; name=\"thumb\"; filename=\"thumb.jpg\"\r\n"
                + "Content-Type: image/jpeg\r\n\r\nx\r\n--edge--\r\n";
    }

    @Test
    @DisplayName("Plex's form")
    void plex() throws Exception {
        assertThat(post("plex", "multipart/form-data; boundary=edge", form("payload"))).isEqualTo(204);
        verify(webhooks).receive("plex", "1.secret", JSON);
    }

    @Test
    @DisplayName("Emby's form")
    void emby() throws Exception {
        assertThat(post("emby", "multipart/form-data; boundary=edge", form("data"))).isEqualTo(204);
        verify(webhooks).receive("emby", "1.secret", JSON);
    }

    @Test
    @DisplayName("Jellyfin's text/plain, and a body that says nothing about itself")
    void bodies() throws Exception {
        assertThat(post("jellyfin", "text/plain; charset=utf-8", JSON)).isEqualTo(204);
        verify(webhooks).receive("jellyfin", "1.secret", JSON);
        assertThat(post("emby", null, JSON)).isEqualTo(204);
        verify(webhooks).receive("emby", "1.secret", JSON);
    }

    @Test
    @DisplayName("a web form's encoding is refused")
    void webForm() throws Exception {
        assertThat(post("emby", "application/x-www-form-urlencoded", "data=x")).isEqualTo(415);
        verifyNoInteractions(webhooks);
    }
}

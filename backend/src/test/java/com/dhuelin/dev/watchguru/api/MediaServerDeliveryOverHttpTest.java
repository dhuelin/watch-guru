package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.streaming.mediaserver.MediaServerWebhookService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The ways the three servers wrap the same JSON, as each does with its
 * settings left alone. Refusing one of them records nothing, and nobody is
 * told: the refusal is in that server's log.
 */
class MediaServerDeliveryOverHttpTest {

    private static final String JSON = "{\"SeriesName\": \"Élite\"}";

    private final MediaServerWebhookService webhooks = mock(MediaServerWebhookService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new MediaServerWebhookController(webhooks)).build();
    }

    private static MockHttpServletRequestBuilder body(String service) {
        return post("/api/v1/webhooks/" + service + "/1.secret").content(JSON.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("Jellyfin's plugin calls its JSON text/plain")
    void plainText() throws Exception {
        mvc.perform(body("jellyfin").contentType("text/plain; charset=utf-8")).andExpect(status().isNoContent());
        verify(webhooks).receive("jellyfin", "1.secret", JSON);
    }

    @Test
    @DisplayName("text/plain without a charset is UTF-8 all the same")
    void plainTextWithoutCharset() throws Exception {
        mvc.perform(body("jellyfin").contentType(MediaType.TEXT_PLAIN)).andExpect(status().isNoContent());
        verify(webhooks).receive("jellyfin", "1.secret", JSON);
    }

    @Test
    @DisplayName("JSON that says so, and a body that says nothing about itself")
    void json() throws Exception {
        mvc.perform(body("emby").contentType(MediaType.APPLICATION_JSON)).andExpect(status().isNoContent());
        verify(webhooks).receive("emby", "1.secret", JSON);
        mvc.perform(body("plex")).andExpect(status().isNoContent());
        verify(webhooks).receive("plex", "1.secret", JSON);
    }

    @Test
    @DisplayName("Emby sends a form with a data field, Plex one with a payload field")
    void forms() throws Exception {
        mvc.perform(multipart("/api/v1/webhooks/emby/1.secret").param("data", JSON))
                .andExpect(status().isNoContent());
        verify(webhooks).receive("emby", "1.secret", JSON);
        mvc.perform(multipart("/api/v1/webhooks/plex/1.secret").param("payload", JSON)
                        .file(new MockMultipartFile("thumb", new byte[] {1})))
                .andExpect(status().isNoContent());
        verify(webhooks).receive("plex", "1.secret", JSON);
    }

    @Test
    @DisplayName("a field sent as a file is the same field")
    void fieldAsFile() throws Exception {
        mvc.perform(multipart("/api/v1/webhooks/emby/1.secret").file(new MockMultipartFile(
                        "data", "", "application/json", JSON.getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isNoContent());
        verify(webhooks).receive("emby", "1.secret", JSON);
    }

    @Test
    @DisplayName("an empty message arrives as one, so that the connection can say so")
    void empty() throws Exception {
        mvc.perform(post("/api/v1/webhooks/jellyfin/1.secret").contentType(MediaType.TEXT_PLAIN))
                .andExpect(status().isNoContent());
        verify(webhooks).receive("jellyfin", "1.secret", "");
    }

    @Test
    @DisplayName("a form with neither field is refused")
    void neither() throws Exception {
        mvc.perform(multipart("/api/v1/webhooks/emby/1.secret").param("other", JSON))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(webhooks);
    }

    @Test
    @DisplayName("a web form's encoding is none of the ways")
    void webForm() throws Exception {
        mvc.perform(body("emby").contentType(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(webhooks);
    }

    @Test
    @DisplayName("what is not JSON is refused with a reason")
    void unreadable() throws Exception {
        org.mockito.Mockito.when(webhooks.receive(any(), any(), any()))
                .thenThrow(new IllegalArgumentException("That payload could not be read"));
        mvc.perform(body("emby").contentType(MediaType.TEXT_PLAIN)).andExpect(status().isBadRequest());
    }
}

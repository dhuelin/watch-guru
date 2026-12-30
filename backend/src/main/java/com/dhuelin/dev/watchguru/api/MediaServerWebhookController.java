package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.streaming.mediaserver.MediaServerWebhookService;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Where a user's media server posts what they watched.
 *
 * <p>Hidden from the API document on purpose. The generated Kotlin and Swift
 * clients are built from that document, and neither app will ever call this --
 * the caller is somebody's Plex, Jellyfin or Emby server, and shipping it as a
 * client method would only invite one.
 *
 * <p>The token is in the path because none of these servers sends headers of
 * our choosing or offers a signing secret: the URL is the entire credential.
 * That has one unavoidable consequence worth naming -- webhook URLs appear in
 * access logs, so the deployment's logs are as sensitive as a password file,
 * and the token can be retired from the app at any time.
 */
@RestController
@RequestMapping("/api/v1/webhooks/{service}")
@Hidden
public class MediaServerWebhookController {

    private final MediaServerWebhookService webhooks;

    public MediaServerWebhookController(MediaServerWebhookService webhooks) {
        this.webhooks = webhooks;
    }

    /**
     * How Plex and, unless told otherwise, Emby post: multipart, with the JSON
     * in a field. Plex calls it {@code payload} and for some events sends a
     * thumbnail alongside; Emby calls it {@code data}.
     */
    @PostMapping(path = "/{token}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Object> receiveMultipart(@PathVariable String service,
                                                   @PathVariable String token,
                                                   MultipartHttpServletRequest request) {
        for (String field : List.of("payload", "data")) {
            String payload = request.getParameter(field);
            if (payload != null) {
                return accept(service, token, payload);
            }
            // Some versions send the part with a content type, which makes it a
            // file rather than a form field to the servlet API.
            MultipartFile file = request.getFile(field);
            if (file != null) {
                try {
                    return accept(service, token, new String(file.getBytes(), StandardCharsets.UTF_8));
                } catch (IOException e) {
                    return problem("That payload could not be read.");
                }
            }
        }
        return problem("A multipart delivery must carry a payload or a data part.");
    }

    /**
     * The JSON as the body, whatever the server calls it. Jellyfin's Webhook
     * plugin says {@code text/plain} unless its owner adds a header by hand,
     * and a refusal for that shows up nowhere but in that server's log (#601).
     *
     * <p>Bytes, because JSON is UTF-8 while Spring reads {@code text/plain}
     * without a charset as Latin-1.
     *
     * <p>No {@code consumes} here, not even one that only leaves something
     * out: it would rank level with the multipart one above, and Spring
     * answers neither when two are level.
     */
    @PostMapping(path = "/{token}")
    public ResponseEntity<Object> receiveBody(@PathVariable String service,
                                              @PathVariable String token,
                                              @RequestBody(required = false) byte[] payload) {
        return accept(service, token, payload == null ? "" : new String(payload, StandardCharsets.UTF_8));
    }

    /** A web form's encoding, which none of them uses. */
    @PostMapping(path = "/{token}", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Object> refuseWebForm() {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).build();
    }

    /**
     * Always 204 once the token checks out, whatever the delivery turned out
     * to be.
     *
     * <p>None of these servers has a retry worth the name or a dead-letter
     * queue: a non-2xx teaches nobody anything and shows the user a red webhook
     * in their server settings for something that is not their server's fault.
     * What happened to a delivery is recorded against the connection and read
     * back through {@code GET /me/streaming-accounts/servers/{service}}, which
     * is where a person can act on it.
     */
    private ResponseEntity<Object> accept(String service, String token, String payload) {
        try {
            webhooks.receive(service, token, payload);
            return ResponseEntity.noContent().build();
        } catch (IllegalArgumentException e) {
            return problem(e.getMessage());
        }
    }

    private ResponseEntity<Object> problem(String detail) {
        return ResponseEntity.badRequest()
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail));
    }
}

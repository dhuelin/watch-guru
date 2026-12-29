package com.dhuelin.dev.watchguru.security.apple;

import com.dhuelin.dev.watchguru.config.AppleProperties;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * The two calls to Apple's identity service: a code for a token, and that
 * token's end.
 *
 * <p>Failures arrive as Spring's {@code RestClientException}. What Apple says
 * then is a short code such as {@code invalid_grant} (the code was used or is
 * older than five minutes) or {@code invalid_client} (the key, its id, the
 * team or the client id do not belong together).
 */
@Component
public class AppleTokenClient {

    private final RestClient client;
    private final AppleProperties properties;
    private final AppleClientSecret secret;

    public AppleTokenClient(RestClient appleRestClient, AppleProperties properties, AppleClientSecret secret) {
        this.client = appleRestClient;
        this.properties = properties;
        this.secret = secret;
    }

    /** Whether the calls below can be made at all. */
    public boolean isConfigured() {
        return secret.isConfigured();
    }

    /** Turns the authorisation code of a sign-in into the tokens it stands for. */
    public Tokens exchange(String code, String clientId) {
        MultiValueMap<String, String> form = form(clientId);
        form.add("grant_type", "authorization_code");
        form.add("code", code);
        if (clientId.equals(properties.webClientId())) {
            // Wanted exactly when the sign-in's own request had one, which is
            // the web flow and never the iOS app.
            form.add("redirect_uri", properties.webRedirectUri());
        }
        return client.post()
                .uri("/auth/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(Tokens.class);
    }

    /**
     * Ends the authorisation behind a refresh token. The app then leaves the
     * person's list under Settings, and signing in with Apple again starts
     * from the beginning. Apple answers the same for a token already ended.
     */
    public void revoke(String refreshToken, String clientId) {
        MultiValueMap<String, String> form = form(clientId);
        form.add("token", refreshToken);
        form.add("token_type_hint", "refresh_token");
        client.post()
                .uri("/auth/revoke")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .toBodilessEntity();
    }

    private MultiValueMap<String, String> form(String clientId) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", clientId);
        form.add("client_secret", secret.forClient(clientId));
        return form;
    }

    /** What the exchange returns, in the fields read here. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Tokens(
            @JsonProperty("refresh_token") String refreshToken,
            @JsonProperty("id_token") String idToken
    ) {
        /** Leaves the tokens out of any log line. */
        @Override
        public String toString() {
            return "Tokens[refreshToken=" + (refreshToken == null ? "none" : "set") + "]";
        }
    }
}

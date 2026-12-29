package com.dhuelin.dev.watchguru.api;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Where Apple's web sign-in sends the browser back, for Sign in with Apple on
 * Android (#208).
 *
 * <p>Android has no native Sign in with Apple, so the app opens Apple's web
 * flow with the Services ID as client. Apple can return only to an https URL
 * registered on that Services ID, and with the name and email scopes it does so
 * as a form POST. This hands the form on to the app's scheme and nothing more.
 *
 * <p>It verifies nothing and starts no session, so it is unauthenticated to
 * the filter chain like the Trakt callback. The token it passes on is useless
 * on its own: its nonce claim is the hash of a value only the app that started
 * the flow holds, and {@code /api/v1/auth/session} wants that value with it.
 * The code beside it is worth nothing without the developer's key.
 * A token posted here by somebody else ends on their own phone, where no such
 * value exists.
 *
 * <p>Each value is checked against the shape Apple sends before it goes into
 * the redirect, so the endpoint cannot be used to point the app at anything
 * else. Nothing is ever echoed into HTML.
 */
@RestController
@RequestMapping("/api/v1/auth/apple")
@Hidden
public class AppleCallbackController {

    /**
     * The app's callback, as an {@code intent:} link: Chrome opens exactly the
     * named package with {@code watchguru://apple/callback?...} as its data,
     * so another app registering the scheme never sees the token, and with
     * both builds installed there is no chooser.
     */
    static final String APP_CALLBACK = "intent://apple/callback";
    static final String RELEASE_PACKAGE = "dev.huelin.watchguru";
    static final String DEBUG_PACKAGE = "dev.huelin.watchguru.debug";
    static final String DEBUG_SUFFIX = ".debug";

    /** A JWT: three base64url parts. Apple's are about a kilobyte. */
    private static final Pattern ID_TOKEN = Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
    private static final int ID_TOKEN_MAX = 8192;
    /**
     * What the app generates: base64url, at least 128 bits, and ".debug" from
     * a debug build, which names the package the link opens.
     */
    private static final Pattern STATE = Pattern.compile("[A-Za-z0-9_-]{16,128}(\\.debug)?");
    /** Apple's authorization code: dots and base64url, well under 200 characters today. */
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9._-]{1,1024}");
    /** Apple's error codes, such as user_cancelled_authorize. */
    private static final Pattern ERROR = Pattern.compile("[a-z_]{1,64}");
    /** The user's name and email as JSON, sent on the first sign-in only. */
    private static final int USER_MAX = 2048;

    @PostMapping(path = "/callback", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> callback(@RequestParam(name = "id_token", required = false) String idToken,
                                           @RequestParam(required = false) String code,
                                           @RequestParam(required = false) String state,
                                           @RequestParam(required = false) String user,
                                           @RequestParam(required = false) String error) {
        if (state == null || !STATE.matcher(state).matches()) {
            return page(HttpStatus.BAD_REQUEST, "Something is missing",
                    "That sign-in is incomplete. Start again from the app.");
        }

        StringBuilder target = new StringBuilder(APP_CALLBACK).append("?state=").append(state);
        if (error != null && !error.isBlank()) {
            // Cancelling on Apple's page is an answer, not a fault. The app
            // still has to hear it, or its sign-in would wait for ever.
            if (!ERROR.matcher(error).matches()) {
                return page(HttpStatus.BAD_REQUEST, "Something went wrong",
                        "Apple did not complete the sign-in. Start again from the app.");
            }
            target.append("&error=").append(error);
        } else if (idToken != null && idToken.length() <= ID_TOKEN_MAX && ID_TOKEN.matcher(idToken).matches()) {
            target.append("&id_token=").append(idToken);
            // What lets deleting the account end the sign-in at Apple (#419).
            // Left out when it is not in the expected shape: the sign-in
            // itself does not need it.
            if (code != null && CODE.matcher(code).matches()) {
                target.append("&code=").append(code);
            }
            if (user != null && !user.isBlank() && user.length() <= USER_MAX) {
                target.append("&user=").append(URLEncoder.encode(user, StandardCharsets.UTF_8));
            }
        } else {
            return page(HttpStatus.BAD_REQUEST, "Something is missing",
                    "That sign-in is incomplete. Start again from the app.");
        }

        String pkg = state.endsWith(DEBUG_SUFFIX) ? DEBUG_PACKAGE : RELEASE_PACKAGE;
        target.append("#Intent;scheme=watchguru;package=").append(pkg).append(";end");

        // 303, so the browser follows with a GET whatever it posted here.
        return ResponseEntity.status(HttpStatus.SEE_OTHER)
                .location(URI.create(target.toString()))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("Referrer-Policy", "no-referrer")
                .build();
    }

    /** Constant text only: see TraktCallbackController#page. */
    private static ResponseEntity<String> page(HttpStatus status, String heading, String message) {
        String html = """
                <!doctype html>
                <html lang="en"><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>Watch Guru</title>
                <style>body{font:16px/1.5 system-ui,sans-serif;margin:0;padding:2rem;max-width:34rem}
                h1{font-size:1.3rem}</style>
                </head><body><h1>%s</h1><p>%s</p></body></html>
                """.formatted(heading, message);

        return ResponseEntity.status(status).contentType(MediaType.TEXT_HTML).body(html);
    }
}

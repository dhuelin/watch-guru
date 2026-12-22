package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.mail.MailProperties;

import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.config.AdsProperties;
import com.dhuelin.dev.watchguru.config.AppVersionProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the apps check at launch, before signing in (#327): the oldest app
 * version the backend still serves, and the version users are nudged to.
 *
 * <p>Public and the same for everyone, so it may be cached for a few minutes.
 * A version that is not plain {@code MAJOR[.MINOR[.PATCH]]} is ignored rather
 * than sent: an app that cannot read it must never be locked out by a typo.
 */
@RestController
@RequestMapping("/api/v1/app-config")
public class AppConfigController {

    static final Duration CACHE = Duration.ofMinutes(5);
    private static final Pattern VERSION = Pattern.compile("\\d{1,4}(\\.\\d{1,4}){0,2}");

    private final AppVersionProperties versions;
    private final AdsProperties ads;
    private final MailProperties mail;

    public AppConfigController(AppVersionProperties versions, AdsProperties ads, MailProperties mail) {
        this.versions = versions;
        this.ads = ads;
        this.mail = mail;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getAppConfig",
            summary = "Oldest and recommended app version per platform, and whether ads are on; public")
    @SecurityRequirements
    @ApiResponse(responseCode = "200", description = "The versions; a missing value means any version is fine")
    public ResponseEntity<Responses.AppConfigResponse> config() {
        Responses.AppConfigResponse body = new Responses.AppConfigResponse(
                platform(versions.ios()), platform(versions.android()), ads.enabled(),
                // Email sign-in only once its codes can be mailed (#213).
                mail.configured() || mail.logCodes());
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(CACHE).cachePublic()).body(body);
    }

    private static Responses.AppVersionResponse platform(AppVersionProperties.Platform p) {
        return new Responses.AppVersionResponse(version(p.minimum()), version(p.recommended()), storeUrl(p.storeUrl()));
    }

    /** Only an https link to one of the two stores; anything else is left out and the app uses its own. */
    static String storeUrl(String value) {
        String v = blankToNull(value);
        if (v == null) return null;
        try {
            java.net.URI uri = java.net.URI.create(v);
            boolean store = "apps.apple.com".equals(uri.getHost()) || "play.google.com".equals(uri.getHost());
            return "https".equals(uri.getScheme()) && store ? v : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static String version(String value) {
        String v = blankToNull(value);
        return v != null && VERSION.matcher(v).matches() ? v : null;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}

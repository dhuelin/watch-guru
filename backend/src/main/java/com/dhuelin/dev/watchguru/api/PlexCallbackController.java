package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.config.PlexProperties;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

/**
 * Where plex.tv sends the browser once the user has approved Watch Guru.
 *
 * <p>It reads nothing and decides nothing: Plex's sign-in carries no code back
 * through the browser, and the app finishes by asking plex.tv through this
 * service with its own session. All this does is send the browser to the
 * app's scheme, which closes the sign-in sheet the app is waiting in.
 */
@RestController
@RequestMapping("/api/v1/streaming/plex")
@Hidden
public class PlexCallbackController {

    private final PlexProperties properties;

    public PlexCallbackController(PlexProperties properties) {
        this.properties = properties;
    }

    @GetMapping("/callback")
    public ResponseEntity<Void> callback() {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(properties.appCallbackUri()))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("Referrer-Policy", "no-referrer")
                .build();
    }
}

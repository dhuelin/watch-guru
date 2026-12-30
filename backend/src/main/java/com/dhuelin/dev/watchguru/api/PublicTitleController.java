package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ImageUrls;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.common.NotFoundException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import java.time.Duration;
import java.time.LocalDate;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the web page of a shared title shows (#466), for anyone, without
 * signing in.
 *
 * <p>Only what is already in the catalogue: whoever shared a title had it open,
 * so it is there. Nothing is asked of TMDB, so nobody can spend its budget from
 * outside. In the catalogue's own words (English), the same for everyone, and
 * nothing about who shared it or who watches it.
 */
@RestController
@RequestMapping("/api/v1/public/titles")
public class PublicTitleController {

    static final Duration CACHE = Duration.ofHours(1);

    private final TitleRepository titles;
    private final ImageUrls images;

    public PublicTitleController(TitleRepository titles, ImageUrls images) {
        this.titles = titles;
        this.images = images;
    }

    @GetMapping(value = "/{kind}/{providerId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getPublicTitle", summary = "A title as its public web page shows it")
    @SecurityRequirements
    @ApiResponse(responseCode = "200", description = "The title")
    @ApiResponse(responseCode = "404", description = "Not in the catalogue, or not for everyone", content = @Content)
    public ResponseEntity<Responses.PublicTitleResponse> title(@PathVariable String kind,
                                                               @PathVariable long providerId) {
        TitleType type = switch (kind) {
            case "movie" -> TitleType.MOVIE;
            case "tv" -> TitleType.TV_SERIES;
            default -> throw NotFoundException.of("Title", kind);
        };
        Title title = titles.findByTmdbIdAndTitleType(providerId, type)
                .filter(found -> !found.isAdult())
                .orElseThrow(() -> NotFoundException.of("Title", providerId));
        LocalDate began = title.getReleaseDate() != null ? title.getReleaseDate() : title.getFirstAirDate();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(CACHE).cachePublic())
                .body(new Responses.PublicTitleResponse(title.getId(), title.getTitleType(), title.getPrimaryTitle(),
                        began == null ? null : began.getYear(), images.poster(title.getPosterPath()),
                        title.getOverview()));
    }
}

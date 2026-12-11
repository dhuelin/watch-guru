package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ImageUrls;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.catalog.translation.CatalogText;
import com.dhuelin.dev.watchguru.social.SocialService;
import com.dhuelin.dev.watchguru.tracking.domain.WatchEvent;
import com.dhuelin.dev.watchguru.tracking.favourites.FavouriteStore;
import com.dhuelin.dev.watchguru.tracking.service.StatsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public web profiles (#258): what the page at {@code /u/<handle>} shows,
 * for anyone, without signing in.
 *
 * <p>Only a profile whose owner turned the page on; any other handle, and a
 * private, hidden or banned profile, is the same 404 (SocialService). The
 * answer may be cached for a few minutes by the browser and by the page's
 * Worker, which also keeps a burst of visits off the database.
 */
@RestController
@RequestMapping("/api/v1/public/profiles")
public class PublicProfileController {

    static final Duration CACHE = Duration.ofMinutes(5);

    private final SocialService social;
    private final FavouriteStore favourites;
    private final StatsService stats;
    private final ImageUrls images;
    private final CatalogText text;

    public PublicProfileController(SocialService social, FavouriteStore favourites, StatsService stats,
                                   ImageUrls images, CatalogText text) {
        this.social = social;
        this.favourites = favourites;
        this.stats = stats;
        this.images = images;
        this.text = text;
    }

    @GetMapping(value = "/{handle}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getPublicProfile", summary = "A public web profile; 404 unless its owner turned it on")
    @SecurityRequirements
    @ApiResponse(responseCode = "200", description = "The profile")
    @ApiResponse(responseCode = "404", description = "No such page: unknown, switched off, private, hidden or banned",
            content = @Content)
    public ResponseEntity<Responses.PublicProfileResponse> profile(@PathVariable String handle) {
        SocialService.PublicView view = social.publicProfile(handle);
        long userId = view.profile().userId();

        List<FavouriteStore.Favourite> chosen = favourites.listPublic(userId);
        text.prefetchTitleIds(chosen.stream().map(FavouriteStore.Favourite::titleId).toList());
        List<Responses.FavouriteTitleResponse> favouriteTitles = chosen.stream()
                .map(f -> new Responses.FavouriteTitleResponse(
                        f.titleId(),
                        text.titleName(f.titleId(), f.primaryTitle()),
                        f.titleType(),
                        images.poster(f.posterPath()),
                        year(f.releaseDate() != null ? f.releaseDate() : f.firstAirDate())))
                .toList();

        StatsService.Strip figures = stats.strip(userId);
        Responses.PublicStatsResponse strip = new Responses.PublicStatsResponse(
                Math.round(figures.minutesLast365Days() / 60.0),
                figures.episodes(),
                figures.films(),
                figures.currentStreakDays());

        List<Responses.PublicViewingResponse> recent = view.recent().stream()
                .map(v -> viewing(v, view.zone())).toList();

        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(CACHE).cachePublic())
                .body(new Responses.PublicProfileResponse(view.profile().handle(), view.profile().name(),
                        favouriteTitles, strip, recent));
    }

    private Responses.PublicViewingResponse viewing(SocialService.Viewing viewing, ZoneId zone) {
        WatchEvent event = viewing.latest();
        return new Responses.PublicViewingResponse(
                event.getTitle().getTitleType(),
                text.titleName(event.getTitle()),
                images.poster(event.getTitle().getPosterPath()),
                viewing.episodes(),
                event.getEpisode() == null ? null : event.getEpisode().code(),
                event.getEpisode() == null ? null : text.episodeName(event.getEpisode()),
                LocalDate.ofInstant(event.getWatchedAt(), zone));
    }

    private static Integer year(LocalDate date) {
        return date == null ? null : date.getYear();
    }
}

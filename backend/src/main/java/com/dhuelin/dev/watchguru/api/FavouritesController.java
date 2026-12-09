package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ImageUrls;
import com.dhuelin.dev.watchguru.catalog.translation.CatalogText;
import com.dhuelin.dev.watchguru.api.dto.Requests;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.tracking.favourites.FavouriteStore;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;

/**
 * The "favourite four" on the profile: up to four titles that stand for the
 * user's taste, in the order they chose.
 *
 * <p>Only the user's own list for now. Nothing here is shown to anyone else
 * until the Friends profile decides to show it, which would be a separate,
 * opt-in step like sharing what one watches.
 */
@RestController
@RequestMapping("/api/v1/me/favourites")
public class FavouritesController {

    private final CurrentUserService currentUser;
    private final FavouriteStore store;
    private final ImageUrls images;
    private final CatalogText text;

    public FavouritesController(CurrentUserService currentUser, FavouriteStore store, ImageUrls images,
                                CatalogText text) {
        this.currentUser = currentUser;
        this.store = store;
        this.images = images;
        this.text = text;
    }

    @GetMapping
    @Operation(operationId = "getFavourites")
    public List<Responses.FavouriteTitleResponse> list() {
        return toResponses(store.list(currentUser.require().getId()));
    }

    /**
     * Replaces the list as a whole: the apps edit it as one thing (pick,
     * reorder, remove), so a single write avoids a half-saved order.
     */
    @PutMapping
    @Operation(operationId = "setFavourites")
    public List<Responses.FavouriteTitleResponse> replace(@Valid @RequestBody Requests.SetFavourites request) {
        List<Long> ids = request.titleIds();
        if (new HashSet<>(ids).size() != ids.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A title can be a favourite only once");
        }
        if (store.countExisting(ids) != ids.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown title");
        }
        long userId = currentUser.require().getId();
        store.replace(userId, ids);
        return toResponses(store.list(userId));
    }

    /** Names in the request's language, like the library the titles were picked from. */
    private List<Responses.FavouriteTitleResponse> toResponses(List<FavouriteStore.Favourite> favourites) {
        text.prefetchTitleIds(favourites.stream().map(FavouriteStore.Favourite::titleId).toList());
        return favourites.stream()
                .map(f -> new Responses.FavouriteTitleResponse(
                        f.titleId(),
                        text.titleName(f.titleId(), f.primaryTitle()),
                        f.titleType(),
                        images.poster(f.posterPath()),
                        year(f.releaseDate() != null ? f.releaseDate() : f.firstAirDate())))
                .toList();
    }

    private static Integer year(LocalDate date) {
        return date == null ? null : date.getYear();
    }
}

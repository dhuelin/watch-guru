package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ApiMapper;
import com.dhuelin.dev.watchguru.api.dto.Requests;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.api.validation.LanguageTag;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.taste.TasteGenre;
import com.dhuelin.dev.watchguru.taste.TasteService;
import com.dhuelin.dev.watchguru.taste.TasteVerdict;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The swipe-based taste setup (#120).
 *
 * <p>The deck is built on the server so both apps show the same cards and a
 * reinstall picks up where the person left off. Seen and want swipes become
 * ordinary library entries; nothing outside this controller reads the other
 * verdicts, so a title somebody passed on still shows everywhere else.
 */
@RestController
@RequestMapping("/api/v1/me/taste")
public class TasteController {

    private final TasteService taste;
    private final CurrentUserService currentUser;
    private final ContentLanguage contentLanguage;
    private final ApiMapper mapper;

    public TasteController(TasteService taste, CurrentUserService currentUser, ContentLanguage contentLanguage,
                           ApiMapper mapper) {
        this.taste = taste;
        this.currentUser = currentUser;
        this.contentLanguage = contentLanguage;
        this.mapper = mapper;
    }

    @GetMapping
    @Operation(operationId = "getTasteProfile")
    public Responses.TasteProfileResponse profile() {
        TasteService.Summary summary = taste.summary(userId());
        List<Responses.TasteGenreShare> top = summary.topGenres().entrySet().stream()
                .map(e -> new Responses.TasteGenreShare(e.getKey(), e.getValue()))
                .toList();
        return new Responses.TasteProfileResponse(
                summary.profile().onboardedAt(),
                summary.profile().kinds(),
                List.copyOf(summary.profile().genres()),
                summary.counts().get(TasteVerdict.SEEN),
                summary.counts().get(TasteVerdict.WANT),
                summary.counts().get(TasteVerdict.NOT_INTERESTED),
                summary.counts().get(TasteVerdict.SKIP),
                top);
    }

    /** The next cards, best first. Ask again when a few are left. */
    @GetMapping("/deck")
    @Operation(operationId = "getTasteDeck")
    public Responses.TasteDeckResponse deck(@RequestParam(defaultValue = "10") @Min(1) @Max(20) int count,
                                            @RequestParam(required = false) @LanguageTag String language) {
        String providerLanguage = contentLanguage.requestedOrCurrent(language).orElse(null);
        return new Responses.TasteDeckResponse(taste.deck(userId(), count, providerLanguage).stream()
                .map(mapper::toTasteCard)
                .toList());
    }

    @PostMapping("/swipes")
    @Operation(operationId = "recordTasteSwipe")
    public Responses.TasteSwipeResponse swipe(@Valid @RequestBody Requests.TasteSwipe request) {
        return new Responses.TasteSwipeResponse(taste.swipe(userId(), request.titleType(), request.providerId(),
                request.verdict(), request.genreIds(), request.title(),
                Boolean.TRUE.equals(request.stillWatching())));
    }

    /** Undo: forgets the swipe and removes what it added to the library. */
    @DeleteMapping("/swipes/{titleType}/{providerId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "undoTasteSwipe")
    public void undo(@PathVariable TitleType titleType, @PathVariable @Positive long providerId) {
        taste.undo(userId(), titleType, providerId);
    }

    @PutMapping("/preferences")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "updateTastePreferences")
    public void preferences(@Valid @RequestBody Requests.TastePreferences request) {
        Set<TasteGenre> genres = EnumSet.noneOf(TasteGenre.class);
        genres.addAll(request.genres());
        taste.savePreferences(userId(), request.kinds(), genres);
    }

    /** The setup was finished or skipped: the apps stop showing it on sign-in. */
    @PostMapping("/finish")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "finishTasteSetup")
    public void finish() {
        taste.finish(userId());
    }

    private long userId() {
        return currentUser.require().getId();
    }
}

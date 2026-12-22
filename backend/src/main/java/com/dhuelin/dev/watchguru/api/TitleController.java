package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ApiMapper;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.api.validation.CountryCode;
import com.dhuelin.dev.watchguru.api.validation.LanguageTag;
import com.dhuelin.dev.watchguru.catalog.domain.Anime;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.catalog.service.CatalogService;
import com.dhuelin.dev.watchguru.catalog.translation.CatalogText;
import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
import com.dhuelin.dev.watchguru.catalog.translation.TranslationService;
import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.config.TmdbProperties;
import com.dhuelin.dev.watchguru.provider.model.ProviderSearchPage;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import com.dhuelin.dev.watchguru.tracking.service.EpisodeListService;
import com.dhuelin.dev.watchguru.streaming.service.AvailabilityService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Catalog search and title detail. */
@RestController
@RequestMapping("/api/v1/titles")
public class TitleController {

    /**
     * The last page the metadata provider serves. Pages are part of the
     * trending and search cache keys, so an unbounded number is an unbounded
     * cache.
     */
    static final int MAX_PAGE = 500;

    private final CatalogService catalog;
    private final EpisodeListService episodeList;
    private final CurrentUserService currentUser;
    private final AvailabilityService availability;
    private final TitleRepository titles;
    private final WatchlistItemRepository items;
    private final ApiMapper mapper;
    private final TmdbProperties tmdbProperties;
    private final ContentLanguage contentLanguage;
    private final TranslationService translations;
    private final CatalogText text;

    public TitleController(CatalogService catalog,
                           EpisodeListService episodeList,
                           CurrentUserService currentUser,
                           AvailabilityService availability,
                           TitleRepository titles,
                           WatchlistItemRepository items,
                           ApiMapper mapper,
                           TmdbProperties tmdbProperties,
                           ContentLanguage contentLanguage,
                           TranslationService translations,
                           CatalogText text) {
        this.catalog = catalog;
        this.episodeList = episodeList;
        this.currentUser = currentUser;
        this.availability = availability;
        this.titles = titles;
        this.items = items;
        this.mapper = mapper;
        this.tmdbProperties = tmdbProperties;
        this.contentLanguage = contentLanguage;
        this.translations = translations;
        this.text = text;
    }

    /**
     * What people are watching this week.
     *
     * <p>What the search screen shows before anything is typed. An empty box
     * over an empty screen asks a new user to already know what they want to
     * track, which is the opposite of the job.
     *
     * <p>Declared before {@code /{titleId}} for readability only -- Spring
     * matches the literal path first either way -- and nothing is persisted
     * until a row is opened, exactly as with search.
     */
    @GetMapping("/trending")
    @Operation(operationId = "getTrending")
    public Responses.SearchResponse trending(@RequestParam(defaultValue = "1") @Min(1) @Max(MAX_PAGE) int page,
                                             @RequestParam(required = false) @LanguageTag String language) {
        return withLibrary(catalog.trending(page, providerLanguage(language)));
    }

    /**
     * Popular anime series (#263): what Search's Anime filter shows before
     * anything is typed, as trending is without it.
     */
    @GetMapping("/anime")
    @Operation(operationId = "getPopularAnime")
    public Responses.SearchResponse popularAnime(@RequestParam(defaultValue = "1") @Min(1) @Max(MAX_PAGE) int page,
                                                 @RequestParam(required = false) @LanguageTag String language) {
        return withLibrary(catalog.popularAnime(page, providerLanguage(language)));
    }

    /** Live search against the metadata provider; nothing is persisted. */
    @GetMapping("/search")
    @Operation(operationId = "searchTitles")
    public Responses.SearchResponse search(@RequestParam @NotBlank @Size(max = 200) String query,
                                           @RequestParam(defaultValue = "1") @Min(1) @Max(MAX_PAGE) int page,
                                           @RequestParam(required = false) @LanguageTag String language,
                                           @RequestParam(required = false) Boolean anime) {
        String providerLanguage = providerLanguage(language);
        if (!Boolean.TRUE.equals(anime)) {
            return withLibrary(catalog.search(query, page, providerLanguage));
        }
        // Search's Anime filter (#263). Anime is rare in a mixed search, so
        // one provider page narrowed to it often leaves nothing ("Monster"):
        // a few pages are read and only their anime kept, as one page.
        List<ProviderTitleSummary> kept = new java.util.ArrayList<>();
        int read = 0;
        for (int p = 1; p <= ANIME_SEARCH_PAGES && kept.size() < ANIME_SEARCH_TARGET; p++) {
            ProviderSearchPage provider = catalog.search(query, p, providerLanguage);
            provider.results().stream()
                    .filter(s -> Anime.is(s.genreProviderIds(), s.originalLanguage()))
                    .forEach(kept::add);
            read = p;
            if (p >= provider.totalPages()) {
                break;
            }
        }
        return withLibrary(new ProviderSearchPage(kept, 1, read == 0 ? 0 : 1, kept.size()));
    }

    /** Provider pages an anime search reads at most, and the hits it stops at. */
    private static final int ANIME_SEARCH_PAGES = 3;
    private static final int ANIME_SEARCH_TARGET = 20;

    /**
     * A page of provider results, each marked with the caller's entry if they
     * have one. One query for the page; rows nobody has imported cannot be in
     * anyone's library and simply match nothing.
     */
    private Responses.SearchResponse withLibrary(ProviderSearchPage page) {
        List<Long> tmdbIds = page.results().stream()
                .map(ProviderTitleSummary::providerId)
                .distinct()
                .toList();
        List<WatchlistItem> tracked = tmdbIds.isEmpty()
                ? List.of()
                : items.findByUserIdAndTmdbIds(currentUser.require().getId(), tmdbIds);
        return mapper.toSearch(page, tracked);
    }

    /**
     * The language to ask the provider for a search or trending page in.
     *
     * <p>These two are not stored, so they need no translation tables: the
     * provider answers in the language asked for and the result is cached
     * under it. Null means the provider's default, so English stays one cache
     * entry rather than one per spelling of "en".
     */
    private String providerLanguage(String requested) {
        return contentLanguage.requestedOrCurrent(requested).orElse(null);
    }

    /**
     * Imports a provider title into the local catalog and returns it.
     *
     * <p>The stored title is always in the default language; {@code language}
     * (or, without it, the request's {@code Accept-Language}) decides which
     * language the response is in.
     */
    @PostMapping("/import")
    @Operation(operationId = "importTitle")
    public Responses.TitleResponse importTitle(@RequestParam TitleType titleType,
                                               @RequestParam long providerId,
                                               @RequestParam(required = false) @LanguageTag String language) {
        Title title = catalog.importTitle(titleType, providerId);
        Optional<String> requested = contentLanguage.requestedOrCurrent(language);
        translations.ensureTitle(title, requested);
        text.useForThisRequest(requested);
        return mapper.toTitle(title, availability.offersFor(title, region(null)));
    }

    /**
     * One title, with whatever the caller has recorded about it.
     *
     * <p>The library entry travels with the title rather than being fetched
     * beside it, so the screen can say at once whether this is something the
     * user is already tracking. Fetching it separately would render the screen
     * as though nothing were tracked and correct itself a moment later, which
     * is how a user ends up adding something twice.
     */
    @GetMapping("/{titleId}")
    @Operation(operationId = "getTitle")
    public Responses.TitleResponse get(@PathVariable Long titleId,
                                       @RequestParam(required = false) @CountryCode String region) {
        Title title = titles.findById(titleId)
                .orElseThrow(() -> NotFoundException.of("Title", titleId));
        translations.ensureTitle(title, contentLanguage.ofCurrentRequest());
        WatchlistItem item = items
                .findByUserIdAndTitleId(currentUser.require().getId(), titleId)
                .orElse(null);
        return mapper.toTitle(title, availability.offersFor(title, region(region)), item);
    }

    /**
     * Every season of a series with its episodes, and whether the signed-in
     * user has watched each one.
     *
     * <p>Under /titles rather than /me because the bulk of the payload is
     * catalogue data; the watched flags are the caller's own, which every route
     * here already implies. One call rather than two, because an episode list
     * without its ticks is not a screen anyone wants.
     */
    @GetMapping("/{titleId}/seasons")
    @Operation(operationId = "getSeasons")
    public Responses.SeasonsResponse seasons(@PathVariable Long titleId) {
        // The title's own text is usually already there from the detail
        // screen; the episode list is reachable without it, from Up Next.
        // Episodes are translated here and only here, because this is the
        // one screen that shows all of them.
        Optional<String> language = contentLanguage.ofCurrentRequest();
        titles.findById(titleId).ifPresent(title -> {
            translations.ensureTitle(title, language);
            translations.ensureEpisodes(title, language);
        });
        return mapper.toSeasons(episodeList.seasonsFor(currentUser.require().getId(), titleId));
    }

    /**
     * Which country's streaming offers to show.
     *
     * <p>An explicit query parameter wins; otherwise the signed-in user's own
     * region, and only then the configured default. Falling straight through to
     * the default was a real bug: it told everyone outside that one country
     * where to watch something on a service that does not carry it there, which
     * is worse than showing nothing. {@code AppUser.region} has always carried
     * the comment "decides which streaming offers are shown"; now it does.
     */
    private String region(String requested) {
        if (requested != null && !requested.isBlank()) {
            return requested.toUpperCase(Locale.ROOT);
        }
        String userRegion = currentUser.require().getRegion();
        return userRegion == null || userRegion.isBlank()
                ? tmdbProperties.defaultRegion()
                : userRegion.toUpperCase(Locale.ROOT);
    }
}

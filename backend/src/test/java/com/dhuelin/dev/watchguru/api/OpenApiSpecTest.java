package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.catalog.translation.CatalogText;
import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
import com.dhuelin.dev.watchguru.catalog.translation.TranslationService;
import com.dhuelin.dev.watchguru.api.dto.ApiMapper;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.catalog.service.CatalogService;
import com.dhuelin.dev.watchguru.config.AuthProperties;
import com.dhuelin.dev.watchguru.config.OpenApiConfig;
import com.dhuelin.dev.watchguru.config.ImportProperties;
import com.dhuelin.dev.watchguru.config.PublicUrlProperties;
import com.dhuelin.dev.watchguru.config.TmdbProperties;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.security.SecurityConfig;
import com.dhuelin.dev.watchguru.streaming.mediaserver.MediaServerLinkService;
import com.dhuelin.dev.watchguru.streaming.mediaserver.MediaServers;
import com.dhuelin.dev.watchguru.streaming.plex.PlexConnectionService;
import com.dhuelin.dev.watchguru.streaming.plex.PlexSyncService;
import com.dhuelin.dev.watchguru.streaming.trakt.TraktConnectionService;
import com.dhuelin.dev.watchguru.streaming.trakt.TraktSyncService;
import com.dhuelin.dev.watchguru.streaming.trakt.TraktWatchlistSync;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import com.dhuelin.dev.watchguru.streaming.repository.SyncRunRepository;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.imports.service.ImportService;
import com.dhuelin.dev.watchguru.notifications.service.NotificationSettingsService;
import com.dhuelin.dev.watchguru.streaming.service.AvailabilityService;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import com.dhuelin.dev.watchguru.tracking.service.WatchHistoryService;
import com.dhuelin.dev.watchguru.tracking.service.EpisodeListService;
import com.dhuelin.dev.watchguru.tracking.service.StatsService;
import com.dhuelin.dev.watchguru.tracking.service.UpNextService;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.dhuelin.dev.watchguru.security.TrustedIssuers;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.security.session.SessionService;
import com.dhuelin.dev.watchguru.support.TestAuth;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectWriter;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Generates the OpenAPI document and holds the committed copy to it.
 *
 * <p>Both mobile clients are generated from {@code openapi.json}. If it drifts
 * from the code, the apps are built against an API that no longer exists and
 * the first anyone hears of it is a 400 on a device. This test turns that into
 * a failed build.
 *
 * <p>Runs as a web-slice test with every collaborator mocked, deliberately: the
 * document depends only on controller signatures and DTO shapes, so making it
 * depend on a database container as well would be a fragile way to learn
 * nothing extra.
 *
 * <p>To update after an intentional API change:
 * {@code ./mvnw test -Dtest=OpenApiSpecTest -Dopenapi.write=true}
 */
@WebMvcTest(controllers = {
        MeController.class,
        SocialController.class,
        QuizController.class,
        TitleController.class,
        WatchlistController.class,
        WatchHistoryController.class,
        StreamingController.class,
        NotificationController.class,
        ImportController.class,
        MediaServerController.class,
        TraktController.class,
        PlexAccountController.class,
        TasteController.class,
        FavouritesController.class,
        ListsController.class,
        PublicProfileController.class,
        PublicTitleController.class,
        CastController.class,
        AuthController.class,
        AppConfigController.class,
        ExportController.class})
@Import({SecurityConfig.class, TrustedIssuers.class, AccessTokenIssuer.class,
        OpenApiConfig.class, OpenApiSpecTest.SpecTestConfig.class})
// @WebMvcTest applies only a fixed list of auto-configurations, and springdoc
// is not on it, so without this the /v3/api-docs handler is never registered
// and the endpoint 404s with an empty body.
@ImportAutoConfiguration({
        org.springdoc.core.configuration.SpringDocConfiguration.class,
        org.springdoc.core.properties.SpringDocConfigProperties.class,
        org.springdoc.core.configuration.SpringDocSpecPropertiesConfiguration.class,
        org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration.class})
class OpenApiSpecTest {

    private static final Path SPEC = Path.of("src/main/resources/openapi/openapi.json");

    @TestConfiguration(proxyBeanMethods = false)
    static class SpecTestConfig {

        @Bean
        AuthProperties authProperties() {
            return TestAuth.properties();
        }

        /** A record, so it is supplied rather than mocked. */
        @Bean
        TmdbProperties tmdbProperties() {
            return new TmdbProperties(
                    "https://api.themoviedb.org/3",
                    "https://image.tmdb.org/t/p",
                    "",
                    "en-US",
                    "US",
                    Duration.ofSeconds(5),
                    Duration.ofSeconds(10),
                    new TmdbProperties.Retry(3, Duration.ofMillis(250), Duration.ofSeconds(4),
                            Duration.ofSeconds(10)),
                    new TmdbProperties.CircuitBreaker(5, Duration.ofSeconds(30)),
                    new TmdbProperties.Search(Duration.ofSeconds(60), 1000, 2));
        }

        /** Also a record. The value is irrelevant here; the document is not. */
        @Bean
        ImportProperties importProperties() {
            return new ImportProperties(50, java.time.Duration.ofSeconds(20));
        }

        /** ExportController's clock. */
        @Bean
        java.time.Clock clock() {
            return java.time.Clock.systemUTC();
        }

        /** A record, so it is supplied rather than mocked. */
        @Bean
        com.dhuelin.dev.watchguru.config.AppVersionProperties appVersionProperties() {
            var any = new com.dhuelin.dev.watchguru.config.AppVersionProperties.Platform("", "", "");
            return new com.dhuelin.dev.watchguru.config.AppVersionProperties(any, any);
        }

        @Bean
        com.dhuelin.dev.watchguru.config.AdsProperties adsProperties() {
            return new com.dhuelin.dev.watchguru.config.AdsProperties(false);
        }

        @Bean
        com.dhuelin.dev.watchguru.mail.MailProperties mailProperties() {
            return new com.dhuelin.dev.watchguru.mail.MailProperties("", "", false, 100, 500);
        }

        /** Also a record. */
        @Bean
        PublicUrlProperties publicUrlProperties() {
            return new PublicUrlProperties("https://api.watch-guru.test");
        }
    }

    @Autowired
    private MockMvc mvc;

    @MockitoBean private CatalogService catalogService;
    @MockitoBean private SessionService sessionService;
    @MockitoBean private com.dhuelin.dev.watchguru.security.password.PasswordAuthService passwordAuthService;
    @MockitoBean private com.dhuelin.dev.watchguru.security.apple.AppleAuthorizationService appleAuthorizations;
    @MockitoBean private EpisodeListService episodeListService;
    @MockitoBean private UpNextService upNextService;
    @MockitoBean private com.dhuelin.dev.watchguru.tracking.service.ComingUpService comingUpService;
    @MockitoBean private EpisodeRepository episodeRepository;
    @MockitoBean private com.dhuelin.dev.watchguru.tracking.repository.EpisodeWatchRepository episodeWatchRepository;
    @MockitoBean private AvailabilityService availabilityService;
    @MockitoBean private com.dhuelin.dev.watchguru.streaming.service.StreamingServicePicker streamingServicePicker;
    @MockitoBean private TitleRepository titleRepository;
    @MockitoBean private WatchlistItemRepository watchlistItemRepository;
    @MockitoBean private ApiMapper apiMapper;
    @MockitoBean private com.dhuelin.dev.watchguru.tracking.export.DataExport dataExport;
    @MockitoBean private WatchlistService watchlistService;
    @MockitoBean private CurrentUserService currentUserService;
    @MockitoBean private StatsService statsService;
    @MockitoBean private WatchHistoryService watchHistoryService;
    @MockitoBean private StreamingServiceRepository streamingServiceRepository;
    @MockitoBean private LinkedStreamingAccountRepository linkedStreamingAccountRepository;
    @MockitoBean private AppUserRepository appUserRepository;
    @MockitoBean private NotificationSettingsService notificationSettingsService;
    @MockitoBean private MediaServerLinkService mediaServerLinkService;
    @MockitoBean private MediaServers mediaServers;
    @MockitoBean private TraktConnectionService traktConnectionService;
    @MockitoBean private TraktSyncService traktSyncService;
    @MockitoBean private TraktWatchlistSync traktWatchlistSync;
    @MockitoBean private PlexConnectionService plexConnectionService;
    @MockitoBean private PlexSyncService plexSyncService;
    @MockitoBean private com.dhuelin.dev.watchguru.streaming.plex.PlexWatchlistSync plexWatchlistSync;
    @MockitoBean private com.dhuelin.dev.watchguru.streaming.plex.PlexActivitySync plexActivitySync;
    @MockitoBean private SyncRunRepository syncRunRepository;
    @MockitoBean private ImportService importService;
    @MockitoBean private ContentLanguage contentLanguage;
    @MockitoBean private com.dhuelin.dev.watchguru.catalog.service.TitleCast titleCast;
    @MockitoBean private TranslationService translationService;
    @MockitoBean private CatalogText catalogText;
    @MockitoBean private com.dhuelin.dev.watchguru.social.SocialService socialService;
    @MockitoBean private com.dhuelin.dev.watchguru.social.QuizService quizService;
    @MockitoBean private com.dhuelin.dev.watchguru.taste.TasteService tasteService;
    @MockitoBean private com.dhuelin.dev.watchguru.tracking.favourites.FavouriteStore favouriteStore;
    @MockitoBean private com.dhuelin.dev.watchguru.tracking.lists.ListStore listStore;
    @MockitoBean private com.dhuelin.dev.watchguru.social.ContentFilter contentFilter;
    @MockitoBean private com.dhuelin.dev.watchguru.api.dto.ImageUrls imageUrls;

    /**
     * Fetches the document, insisting the endpoint actually served one.
     *
     * <p>The status check is not ceremony. A misconfigured slice returns 404
     * with an empty body, which parses to a JSON null and would happily
     * overwrite the committed spec with the four characters "null".
     */
    private String fetchSpec() throws Exception {
        var response = mvc.perform(get("/v3/api-docs")).andReturn().getResponse();
        assertThat(response.getStatus())
                .as("/v3/api-docs did not serve a document; springdoc is not wired into this slice")
                .isEqualTo(200);
        String body = response.getContentAsString();
        assertThat(body).as("/v3/api-docs returned an empty body").isNotBlank();
        return body;
    }

    @Test
    @DisplayName("the committed OpenAPI spec matches the code")
    void specMatchesTheCode() throws Exception {
        String body = fetchSpec();

        ObjectMapper json = new ObjectMapper();
        ObjectWriter pretty = json.writerWithDefaultPrettyPrinter();
        JsonNode generated = json.readTree(body);
        String rendered = pretty.writeValueAsString(generated) + "\n";

        if (Boolean.getBoolean("openapi.write") || !Files.exists(SPEC)) {
            Files.createDirectories(SPEC.getParent());
            Files.writeString(SPEC, rendered, StandardCharsets.UTF_8);
            // Not a silent pass: writing the file is an explicit action the
            // developer asked for, and the run should say so.
            System.out.println("Wrote " + SPEC.toAbsolutePath());
        }

        // The documents, not their bytes: the order of an object's members
        // means nothing in JSON, and it moves with the library that writes
        // the document (springdoc 3.3 puts a server's description before its
        // url). What an endpoint takes and gives is all compared.
        String committed = Files.readString(SPEC, StandardCharsets.UTF_8);
        assertThat(json.readTree(committed))
                .as("openapi.json is stale. Regenerate with: "
                        + "./mvnw test -Dtest=OpenApiSpecTest -Dopenapi.write=true")
                .isEqualTo(generated);
    }

    @Test
    @DisplayName("the document describes the versioned API and no legacy user-id routes")
    void documentsTheVersionedApi() throws Exception {
        JsonNode paths = new ObjectMapper().readTree(fetchSpec()).get("paths");

        assertThat(paths).isNotNull();
        assertThat(paths.propertyNames())
                .isNotEmpty()
                .allSatisfy(path -> assertThat(path).startsWith("/api/v1/"));

        // The vulnerability this API just removed, asserted as absent so it
        // cannot be reintroduced without a failing test.
        assertThat(paths.propertyNames())
                .noneSatisfy(path -> assertThat(path).contains("{userId}"));
    }
}

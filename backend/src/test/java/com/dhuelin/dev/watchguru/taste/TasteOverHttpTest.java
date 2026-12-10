package com.dhuelin.dev.watchguru.taste;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.catalog.service.CatalogService;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import com.dhuelin.dev.watchguru.provider.model.ProviderSearchPage;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The taste setup end to end, with the provider replaced by fixed lists. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class TasteOverHttpTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;
    @Autowired
    private WatchlistItemRepository items;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private TasteCatalog catalog;
    @MockitoBean
    private CatalogService catalogService;

    private String bearer;
    private AppUser user;
    private long base;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        // Above every other test's made-up ids (they use 7 to 9 million), so
        // the titles this test imports cannot collide with theirs.
        base = 60_000_000L + (seed % 1_000_000) * 50;
        user = users.save(new AppUser("taste-" + seed + "@example.com", "Taste"));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();

        List<ProviderTitleSummary> films = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            films.add(new ProviderTitleSummary(base + i, TitleType.MOVIE, "Film " + i, null, null, "Story",
                    "/poster" + i + ".jpg", null, "en", null, 10_000 - i, null, false, List.of(80L)));
        }
        when(catalog.discover(any(), anyList(), anyBoolean(), anyInt(), any()))
                .thenAnswer(inv -> inv.getArgument(0) == TitleType.MOVIE
                        ? new ProviderSearchPage(films, 1, 1, films.size())
                        : new ProviderSearchPage(List.of(), 1, 0, 0));
        when(catalog.recommendations(any(), anyLong(), any())).thenReturn(List.of());
        ProviderSearchPage allFilms = new ProviderSearchPage(films, 1, 1, films.size());
        when(catalogService.search(any(), anyInt(), any())).thenReturn(allFilms);
        when(catalogService.trending(anyInt(), any())).thenReturn(allFilms);
        when(catalog.genreNames(any(), any())).thenReturn(Map.of(80L, "Crime"));
        when(catalogService.importTitle(any(), anyLong())).thenAnswer(inv -> {
            TitleType type = inv.getArgument(0);
            long id = inv.getArgument(1);
            // Only this test's own titles: the app imports others at start-up
            // (the official quizzes), and those must not be saved under a
            // made-up name into a database other tests read.
            if (id < 7_000_000L) {
                return null;
            }
            return titles.findByTmdbIdAndTitleType(id, type)
                    .orElseGet(() -> titles.save(new Title(id, type, "Film " + id)));
        });
    }

    private String swipe(long id, String verdict) {
        return "{\"titleType\":\"MOVIE\",\"providerId\":" + id + ",\"verdict\":\"" + verdict
                + "\",\"genreIds\":[80],\"title\":\"Film\"}";
    }

    @Test
    @DisplayName("a new account has not done the setup yet")
    void newAccountIsNotOnboarded() throws Exception {
        mvc.perform(get("/api/v1/me/taste").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.onboardedAt").doesNotExist())
                .andExpect(jsonPath("$.kinds").value("BOTH"));

        mvc.perform(post("/api/v1/me/taste/finish").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/me/taste").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.onboardedAt").exists());
    }

    @Test
    @DisplayName("the deck sends cards with genre names, famous first")
    void deckHasCards() throws Exception {
        mvc.perform(get("/api/v1/me/taste/deck?count=5").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cards.length()").value(5))
                .andExpect(jsonPath("$.cards[0].genres[0]").value("Crime"))
                .andExpect(jsonPath("$.cards[0].genreIds[0]").value(80))
                .andExpect(jsonPath("$.cards[0].posterUrl").exists())
                .andExpect(jsonPath("$.cards[0].reason").exists());
    }

    @Test
    @DisplayName("when no provider list answers, the deck is an error, not an empty deck")
    void deckFailsWhenEveryListFails() throws Exception {
        when(catalog.discover(any(), anyList(), anyBoolean(), anyInt(), any()))
                .thenThrow(new MetadataProviderException("TMDB down"));
        mvc.perform(get("/api/v1/me/taste/deck?count=5").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadGateway());
    }

    @Test
    @DisplayName("when some lists answer, even with nothing, the deck is not an error")
    void deckIsNotAnErrorWhenAListAnswers() throws Exception {
        mvc.perform(post("/api/v1/me/taste/swipes").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(swipe(base, "WANT")))
                .andExpect(status().isOk());
        when(catalog.discover(any(), anyList(), anyBoolean(), anyInt(), any()))
                .thenThrow(new MetadataProviderException("TMDB down"));
        mvc.perform(get("/api/v1/me/taste/deck?count=5").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cards.length()").value(0));
    }

    @Test
    @DisplayName("want adds to the watchlist, undo takes it back")
    void wantAndUndo() throws Exception {
        mvc.perform(post("/api/v1/me/taste/swipes").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(swipe(base, "WANT")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.libraryItemId").exists());

        assertThat(items.findByUserIdAndStatus(user.getId(), WatchStatus.WATCHLIST)).hasSize(1);

        mvc.perform(delete("/api/v1/me/taste/swipes/MOVIE/" + base).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());

        assertThat(items.findByUserIdAndStatus(user.getId(), WatchStatus.WATCHLIST)).isEmpty();
        mvc.perform(get("/api/v1/me/taste").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.want").value(0));
    }

    @Test
    @DisplayName("seen adds a completed entry; changing to not interested removes it again")
    void seenThenChangedMind() throws Exception {
        mvc.perform(post("/api/v1/me/taste/swipes").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(swipe(base + 1, "SEEN")))
                .andExpect(status().isOk());
        assertThat(items.findByUserIdAndStatus(user.getId(), WatchStatus.COMPLETED)).hasSize(1);

        mvc.perform(post("/api/v1/me/taste/swipes").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(swipe(base + 1, "NOT_INTERESTED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.libraryItemId").doesNotExist());
        assertThat(items.findByUserIdAndStatus(user.getId(), WatchStatus.COMPLETED)).isEmpty();
    }

    @Test
    @DisplayName("swiped and library titles leave the deck")
    void swipedTitlesLeaveTheDeck() throws Exception {
        mvc.perform(post("/api/v1/me/taste/swipes").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(swipe(base, "NOT_INTERESTED")))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/me/taste/swipes").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(swipe(base + 1, "WANT")))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/me/taste/deck?count=20").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cards[*].providerId", not(hasItem((int) base))))
                .andExpect(jsonPath("$.cards[*].providerId", not(hasItem((int) (base + 1)))));

        mvc.perform(get("/api/v1/me/taste").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.want").value(1))
                .andExpect(jsonPath("$.notInterested").value(1));
    }

    @Test
    @DisplayName("quick picks are kept, and a series-only deck has no films")
    void preferences() throws Exception {
        mvc.perform(put("/api/v1/me/taste/preferences").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kinds\":\"SERIES\",\"genres\":[\"CRIME\",\"SCIFI\"]}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/me/taste").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.kinds").value("SERIES"))
                .andExpect(jsonPath("$.genres.length()").value(2))
                .andExpect(jsonPath("$.topGenres[0].genre").exists());

        mvc.perform(get("/api/v1/me/taste/deck").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.cards.length()").value(0));
    }

    @Test
    @DisplayName("an unknown verdict is refused")
    void unknownVerdict() throws Exception {
        mvc.perform(post("/api/v1/me/taste/swipes").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(swipe(base, "LOVE")))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("not interested never hides a title from Search or Trending")
    void notInterestedStaysInSearch() throws Exception {
        mvc.perform(post("/api/v1/me/taste/swipes").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(swipe(base + 2, "NOT_INTERESTED")))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/titles/search?query=film").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[*].providerId", hasItem((int) (base + 2))));
        mvc.perform(get("/api/v1/titles/trending").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[*].providerId", hasItem((int) (base + 2))));
    }

    @Test
    @DisplayName("a title not wanted comes back once its cool-down is over")
    void rejectedTitleComesBack() throws Exception {
        mvc.perform(post("/api/v1/me/taste/swipes").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(swipe(base + 3, "NOT_INTERESTED")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/me/taste/deck?count=20").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.cards[*].providerId", not(hasItem((int) (base + 3)))));

        // As if the swipe were a day older than the first cool-down.
        Instant longAgo = Instant.now().minus(TasteService.REJECT_COOL_DOWN).minus(Duration.ofDays(1));
        jdbc.update("UPDATE taste_swipe SET swiped_at = ? WHERE user_id = ? AND tmdb_id = ?",
                Timestamp.from(longAgo), user.getId(), base + 3);

        mvc.perform(get("/api/v1/me/taste/deck?count=20").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.cards[*].providerId", hasItem((int) (base + 3))));
    }

    @Test
    @DisplayName("undo brings the card back but remembers earlier rejections")
    void undoKeepsEarlierRejections() throws Exception {
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/api/v1/me/taste/swipes").header(HttpHeaders.AUTHORIZATION, bearer)
                            .contentType(MediaType.APPLICATION_JSON).content(swipe(base + 4, "NOT_INTERESTED")))
                    .andExpect(status().isOk());
        }
        mvc.perform(delete("/api/v1/me/taste/swipes/MOVIE/" + (base + 4)).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());

        Integer rejected = jdbc.queryForObject(
                "SELECT times_rejected FROM taste_swipe WHERE user_id = ? AND tmdb_id = ?",
                Integer.class, user.getId(), base + 4);
        assertThat(rejected).isEqualTo(1);
        mvc.perform(get("/api/v1/me/taste/deck?count=20").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.cards[*].providerId", hasItem((int) (base + 4))));
        mvc.perform(get("/api/v1/me/taste").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.notInterested").value(0))
                .andExpect(jsonPath("$.skipped").value(0));
    }

    @Test
    @DisplayName("an oversized genre id is a 400, not a server error")
    void oversizedGenreId() throws Exception {
        mvc.perform(post("/api/v1/me/taste/swipes").header(HttpHeaders.AUTHORIZATION, bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"titleType\":\"MOVIE\",\"providerId\":" + base
                                + ",\"verdict\":\"SKIP\",\"genreIds\":[9223372036854775807]}"))
                .andExpect(status().isBadRequest());
    }
}

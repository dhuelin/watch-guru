package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Genre;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.GenreRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.model.ProviderOffer;
import com.dhuelin.dev.watchguru.streaming.domain.OfferType;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * That a response can be rendered from entities loaded in a previous request.
 *
 * <p>The mapper reads a watchlist item's title and a title's genres, both lazy.
 * Every other test maps entities it has just saved, which are fully populated in
 * memory, so none of them noticed that a real request -- which loads them fresh
 * -- failed with a {@code LazyInitializationException} once the repository's
 * transaction had closed. The library, the title screen, Up Next and marking an
 * episode all returned 500. These go through the whole HTTP stack with a real
 * session token, the way an app does.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class LazyAssociationsOverHttpTest {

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

    @MockitoBean
    private MetadataProvider provider;

    @Autowired
    private GenreRepository genres;
    @Autowired
    private EntityManagerFactory entityManagers;

    private AppUser user;
    private String bearer;
    private Title film;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        user = users.save(new AppUser("lazy-" + seed + "@example.com", "Lazy"));
        film = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Arrival " + seed));
        items.save(new WatchlistItem(user, film, WatchStatus.WATCHLIST));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();
    }

    @Test
    @DisplayName("the library renders its titles")
    void libraryRenders() throws Exception {
        mvc.perform(get("/api/v1/me/watchlist").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].title.primaryTitle").value(film.getPrimaryTitle()));
    }

    @Test
    @DisplayName("Up Next renders")
    void upNextRenders() throws Exception {
        mvc.perform(get("/api/v1/me/up-next").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("the title page renders when its streaming offers could not be stored (#708)")
    void titleRendersWithoutItsOffers() throws Exception {
        // The same offer twice breaks a unique key, as two people do who open
        // the same title at once.
        ProviderOffer offer = new ProviderOffer(TestIds.next(), "Service " + film.getId(), null,
                OfferType.FLATRATE, "https://example.test/watch");
        when(provider.fetchOffers(any(), anyLong(), any())).thenReturn(List.of(offer, offer));

        mvc.perform(get("/api/v1/titles/" + film.getId()).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.primaryTitle").value(film.getPrimaryTitle()))
                .andExpect(jsonPath("$.availabilityCheckedAt").doesNotExist());
    }

    @Test
    @DisplayName("a longer library costs no more queries, and every title keeps its own genres (#712)")
    void genresTogether() throws Exception {
        long one = queriesOfTheLibrary(1);
        for (int i = 0; i < 9; i++) {
            Genre genre = genres.save(new Genre(TestIds.next(), "Genre " + i));
            Title title = new Title(TestIds.next(), TitleType.MOVIE, "With genre " + i);
            title.getGenres().add(genre);
            items.save(new WatchlistItem(user, titles.save(title), WatchStatus.WATCHLIST));
        }

        assertThat(queriesOfTheLibrary(10)).isEqualTo(one);
        for (int i = 0; i < 9; i++) {
            mvc.perform(get("/api/v1/me/watchlist").header(HttpHeaders.AUTHORIZATION, bearer))
                    .andExpect(jsonPath("$[?(@.title.primaryTitle == 'With genre " + i + "')].title.genres[*].name")
                            .value("Genre " + i));
        }
    }

    private long queriesOfTheLibrary(int titles) throws Exception {
        Statistics statistics = entityManagers.unwrap(SessionFactory.class).getStatistics();
        boolean before = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            long start = statistics.getPrepareStatementCount();
            mvc.perform(get("/api/v1/me/watchlist").header(HttpHeaders.AUTHORIZATION, bearer))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(titles));
            return statistics.getPrepareStatementCount() - start;
        } finally {
            statistics.setStatisticsEnabled(before);
        }
    }
}

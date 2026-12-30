package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.taste.TasteStore;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A change that waits behind a session that never lets go ends, and says "try again" (#500). */
@SpringBootTest(properties = "spring.datasource.hikari.connection-init-sql=SET lock_timeout = '300ms'")
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class LockWaitOverHttpTest {

    @Autowired private MockMvc mvc;
    @Autowired private AccessTokenIssuer tokens;
    @Autowired private AppUserRepository users;
    @Autowired private TitleRepository titles;
    @Autowired private WatchlistItemRepository items;
    @Autowired private TasteStore taste;
    @Autowired private TransactionTemplate transaction;

    private AppUser user;
    private Title film;
    private Long entry;

    @BeforeEach
    void setUp() {
        long id = TestIds.next();
        user = users.save(new AppUser("lock-wait-" + id + "@example.com", "Viewer"));
        film = titles.save(new Title(id, TitleType.MOVIE, "Film " + id));
        entry = items.save(new WatchlistItem(user, film, WatchStatus.WATCHLIST)).getId();
    }

    @Test
    @Timeout(60)
    @DisplayName("a rating behind a held library entry is a 503 with a wait, and goes through afterwards")
    void heldEntry() throws Exception {
        MockHttpServletRequestBuilder rating = patch("/api/v1/me/watchlist/{id}", entry).content("{\"rating\":8}");
        whileHeld(() -> items.lockAndRefresh(items.findById(entry).orElseThrow()), rating);
        send(rating).andExpect(status().isOk()).andExpect(jsonPath("$.userRating").value(8));
    }

    @Test
    @Timeout(60)
    @DisplayName("a mark behind another writer of the same title too")
    void heldPlace() throws Exception {
        MockHttpServletRequestBuilder mark = post("/api/v1/me/watch-events/movie")
                .content("{\"titleId\":" + film.getId() + "}");
        whileHeld(() -> items.lockPlace(user.getId(), film.getId()), mark);
        send(mark).andExpect(status().isCreated());
    }

    @Test
    @Timeout(60)
    @DisplayName("a swipe behind another one of the same card too, which waits in plain SQL")
    void heldCard() throws Exception {
        MockHttpServletRequestBuilder swipe = post("/api/v1/me/taste/swipes").content("""
                {"titleType":"MOVIE","providerId":%d,"verdict":"NOT_INTERESTED","genreIds":[80],"title":"Film"}
                """.formatted(film.getTmdbId()));
        whileHeld(() -> taste.takeTurn(user.getId(), TitleType.MOVIE, film.getTmdbId()), swipe);
        send(swipe).andExpect(status().isOk());
    }

    private void whileHeld(Runnable lock, MockHttpServletRequestBuilder request) throws Exception {
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch asked = new CountDownLatch(1);
        CompletableFuture<Void> stuck = CompletableFuture.runAsync(() -> transaction.executeWithoutResult(tx -> {
            lock.run();
            held.countDown();
            try {
                asked.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        try {
            held.await();
            send(request)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string(HttpHeaders.RETRY_AFTER, "5"))
                    .andExpect(jsonPath("$.code").value("busy"))
                    .andExpect(jsonPath("$.status").value(503));
        } finally {
            asked.countDown();
            stuck.join();
        }
    }

    private org.springframework.test.web.servlet.ResultActions send(MockHttpServletRequestBuilder request)
            throws Exception {
        return mvc.perform(request
                .with(sent -> {
                    // Set, not added: a request here is sent twice.
                    sent.removeHeader(HttpHeaders.AUTHORIZATION);
                    sent.addHeader(HttpHeaders.AUTHORIZATION,
                            "Bearer " + tokens.issue(user, Instant.now()).token());
                    return sent;
                })
                .contentType(MediaType.APPLICATION_JSON));
    }
}

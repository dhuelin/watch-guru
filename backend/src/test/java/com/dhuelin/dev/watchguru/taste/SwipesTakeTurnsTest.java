package com.dhuelin.dev.watchguru.taste;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Two requests about one card at the same moment (#591): the first is held
 * just before it ends, until the second waits for it. Whichever is last, the
 * library is what the last swipe says.
 */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
@Timeout(60)
class SwipesTakeTurnsTest {

    @Autowired private TasteService taste;
    @Autowired private TasteStore store;
    @Autowired private WatchlistService watchlist;
    @Autowired private WatchlistItemRepository items;
    @Autowired private AppUserRepository users;
    @Autowired private TitleRepository titles;
    @Autowired private TransactionTemplate transaction;
    @Autowired private JdbcTemplate jdbc;

    private AppUser user;
    private Title film;

    @BeforeEach
    void setUp() {
        user = users.save(new AppUser("turns-" + TestIds.next() + "@example.com", "Viewer"));
        long id = TestIds.next();
        film = new Title(id, TitleType.MOVIE, "Film " + id);
        film.setDetailFetchedAt(Instant.now());
        film = titles.save(film);
    }

    private void swipe(TasteVerdict verdict) {
        taste.swipe(user.getId(), TitleType.MOVIE, film.getTmdbId(), verdict, List.of(), film.getPrimaryTitle(), false);
    }

    private void undo() {
        taste.undo(user.getId(), TitleType.MOVIE, film.getTmdbId());
    }

    private Optional<WatchStatus> inLibrary() {
        return items.findByUserIdAndTitleId(user.getId(), film.getId()).map(WatchlistItem::getStatus);
    }

    private Optional<TasteStore.Swipe> kept() {
        return store.swipe(user.getId(), TitleType.MOVIE, film.getTmdbId());
    }

    /** Runs the first, and the second from the moment the first has done everything but end. */
    private void meet(Runnable first, Runnable second) throws Exception {
        CompletableFuture<Void> other = transaction.execute(status -> {
            first.run();
            // What waits for the database until the end is sent now.
            items.flush();
            int mine = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
            CompletableFuture<Void> started = CompletableFuture.runAsync(second);
            Instant deadline = Instant.now().plusSeconds(20);
            while (!started.isDone() && !blockedBy(mine)) {
                assertThat(Instant.now()).as("the second waits for the first").isBefore(deadline);
            }
            return started;
        });
        other.get(30, TimeUnit.SECONDS);
    }

    private boolean blockedBy(int process) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted AND ? = ANY (pg_blocking_pids(pid)))",
                Boolean.class, process));
    }

    @Test
    @DisplayName("not interested, or an undo, while Want to watch is still being saved takes the entry out")
    void takenBackWhileBeingAdded() throws Exception {
        meet(() -> swipe(TasteVerdict.WANT), () -> swipe(TasteVerdict.NOT_INTERESTED));
        assertThat(inLibrary()).isEmpty();
        assertThat(kept().orElseThrow().verdict()).isEqualTo(TasteVerdict.NOT_INTERESTED);

        meet(() -> swipe(TasteVerdict.WANT), this::undo);
        assertThat(inLibrary()).isEmpty();
    }

    @Test
    @DisplayName("Want to watch or Seen while the swipe before is being taken back adds the title again")
    void addedWhileBeingTakenBack() throws Exception {
        swipe(TasteVerdict.WANT);
        meet(this::undo, () -> swipe(TasteVerdict.SEEN));
        assertThat(inLibrary()).contains(WatchStatus.COMPLETED);
        assertThat(kept().orElseThrow().createdItemId()).isNotNull();

        meet(() -> swipe(TasteVerdict.NOT_INTERESTED), () -> swipe(TasteVerdict.WANT));
        assertThat(inLibrary()).contains(WatchStatus.WATCHLIST);
        assertThat(kept().orElseThrow().createdItemId()).isNotNull();
    }

    @Test
    @DisplayName("Seen while Want to watch of a new title is being saved: the entry says Watched")
    void seenBesideWant() throws Exception {
        meet(() -> swipe(TasteVerdict.WANT), () -> swipe(TasteVerdict.SEEN));
        assertThat(inLibrary()).contains(WatchStatus.COMPLETED);
        assertThat(kept().orElseThrow().verdict()).isEqualTo(TasteVerdict.SEEN);
    }

    @Test
    @DisplayName("two requests that both take the entry out: neither fails")
    void bothTakeItOut() throws Exception {
        swipe(TasteVerdict.WANT);
        meet(this::undo, () -> swipe(TasteVerdict.NOT_INTERESTED));
        assertThat(inLibrary()).isEmpty();

        swipe(TasteVerdict.WANT);
        Long entry = kept().orElseThrow().createdItemId();
        meet(() -> watchlist.remove(user.getId(), entry), this::undo);
        assertThat(inLibrary()).isEmpty();
    }

    @Test
    @DisplayName("a swipe while the title is being taken out by hand adds it again")
    void addedWhileTakenOutByHand() throws Exception {
        for (TasteVerdict verdict : List.of(TasteVerdict.WANT, TasteVerdict.SEEN)) {
            swipe(TasteVerdict.WANT);
            Long entry = kept().orElseThrow().createdItemId();
            meet(() -> watchlist.remove(user.getId(), entry), () -> swipe(verdict));
            assertThat(inLibrary()).contains(verdict == TasteVerdict.WANT ? WatchStatus.WATCHLIST : WatchStatus.COMPLETED);
            assertThat(kept().orElseThrow().createdItemId()).isNotNull().isNotEqualTo(entry);
        }
    }

    @Test
    @DisplayName("taking a title out by hand that an undo is taking out is answered as gone")
    void takenOutByHandBesideAnUndo() throws Exception {
        swipe(TasteVerdict.WANT);
        Long entry = kept().orElseThrow().createdItemId();
        assertThatThrownBy(() -> meet(this::undo, () -> watchlist.remove(user.getId(), entry)))
                .hasCauseInstanceOf(NotFoundException.class);
        assertThat(inLibrary()).isEmpty();
    }
}

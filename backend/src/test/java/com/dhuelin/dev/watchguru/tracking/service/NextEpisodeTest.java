package com.dhuelin.dev.watchguru.tracking.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which episode is next, as a table and without a database (#442). Episodes
 * are written "1x02"; a watch is given as a day, or as null for an undated
 * tick.
 */
class NextEpisodeTest {

    private static final List<Ep> TWO_SEASONS = aired("1x01", "1x02", "1x03", "2x01", "2x02");

    private record Ep(long id, Integer season, String code) {
    }

    @Test
    @DisplayName("nothing watched: the first episode, not the special before it")
    void startsAtTheFirst() {
        assertThat(next(TWO_SEASONS, watched())).isEqualTo("1x01");
        assertThat(next(aired("0x01", "1x01"), watched())).isEqualTo("1x01");
        assertThat(next(withoutSeason("1x01"), watched())).isEqualTo("1x01");
    }

    @Test
    @DisplayName("nothing aired, or nothing but specials: nothing next")
    void nothingAired() {
        assertThat(next(List.of(), watched())).isNull();
        assertThat(next(aired("0x01", "0x02"), watched())).isNull();
        assertThat(next(aired("0x01", "0x02"), watched("0x01", 1))).isNull();
    }

    @Test
    @DisplayName("the one after the latest watch, across a season's end")
    void goesOn() {
        assertThat(next(TWO_SEASONS, watched("1x01", 1))).isEqualTo("1x02");
        assertThat(next(TWO_SEASONS, watched("1x01", 1, "1x02", 2, "1x03", 3))).isEqualTo("2x01");
    }

    @Test
    @DisplayName("a history that begins late goes on from there, not from the start")
    void incompleteHistory() {
        assertThat(next(TWO_SEASONS, watched("2x01", 1))).isEqualTo("2x02");
    }

    @Test
    @DisplayName("the finale watched last: caught up, whatever is missing before it")
    void caughtUp() {
        assertThat(next(TWO_SEASONS, watched("2x02", 5))).isNull();
        assertThat(next(TWO_SEASONS, watched("1x01", 1, "1x02", 2, "1x03", 3, "2x01", 4, "2x02", 5))).isNull();
    }

    @Test
    @DisplayName("caught up, and then an episode airs: that one")
    void newEpisodeAirs() {
        Map<Long, Instant> history = watched("2x02", 5);
        assertThat(next(TWO_SEASONS, history)).isNull();
        assertThat(next(aired("1x01", "1x02", "1x03", "2x01", "2x02", "3x01"), history)).isEqualTo("3x01");
    }

    @Test
    @DisplayName("a special aired after the finale is not next, and watching one moves nothing")
    void specials() {
        List<Ep> episodes = aired("0x01", "1x01", "1x02", "0x02");
        assertThat(next(episodes, watched("1x02", 1))).isNull();
        assertThat(next(episodes, watched("1x01", 1, "0x02", 9))).isEqualTo("1x02");
    }

    @Test
    @DisplayName("an old episode watched again: on from there, past what is already watched")
    void rewatch() {
        assertThat(next(TWO_SEASONS, watched("1x01", 9, "1x02", 2, "1x03", 3))).isEqualTo("2x01");
    }

    @Test
    @DisplayName("everything after the latest watch is watched: the first gap before it")
    void gapBefore() {
        assertThat(next(TWO_SEASONS, watched("1x01", 1, "1x03", 9, "2x01", 3, "2x02", 4))).isEqualTo("1x02");
    }

    @Test
    @DisplayName("a season marked at one moment counts the later episode as where they are")
    void markedAtOnce() {
        assertThat(next(TWO_SEASONS, watched("1x01", 1, "1x02", 1, "1x03", 1))).isEqualTo("2x01");
        assertThat(next(TWO_SEASONS, watched("1x01", 1, "1x03", 1))).isEqualTo("2x01");
    }

    @Test
    @DisplayName("undated ticks count as long ago")
    void undated() {
        assertThat(next(TWO_SEASONS, watched("1x01", null, "1x02", null))).isEqualTo("1x03");
        assertThat(next(TWO_SEASONS, watched("1x01", null, "1x03", null))).isEqualTo("2x01");
        assertThat(next(TWO_SEASONS, watched("1x01", 1, "2x01", null))).isEqualTo("1x02");
    }

    @Test
    @DisplayName("of several watches of one episode the latest counts, in whatever order they are read")
    void latestWatchCounts() {
        Map<Long, Instant> watchedAt = new HashMap<>();
        NextEpisode.noteWatch(watchedAt, 1L, day(4));
        NextEpisode.noteWatch(watchedAt, 1L, null);
        NextEpisode.noteWatch(watchedAt, 1L, day(2));
        assertThat(watchedAt).containsExactly(Map.entry(1L, day(4)));
    }

    @Test
    @DisplayName("what follows: the next ones in order, at most as many as asked for")
    void following() {
        assertThat(following(TWO_SEASONS, watched("1x01", 1), "1x02", 2)).containsExactly("1x03", "2x01");
        assertThat(following(TWO_SEASONS, watched("1x03", 1), "2x01", 5)).containsExactly("2x02");
        assertThat(following(TWO_SEASONS, watched("2x01", 1), "2x02", 5)).isEmpty();
        assertThat(following(TWO_SEASONS, watched("1x01", 1), "1x02", 0)).isEmpty();
    }

    @Test
    @DisplayName("what follows goes on from the next one, even before the latest watch, and changes no history")
    void followingAGap() {
        Map<Long, Instant> history = watched("2x01", 1);
        assertThat(following(TWO_SEASONS, history, "1x02", 1)).containsExactly("1x03");
        assertThat(history).isEqualTo(watched("2x01", 1));
    }

    /**
     * Whatever the history, what is offered is an aired, unwatched episode of
     * the main run, and somebody who marks what is offered always gets to the
     * end: no episode comes twice.
     */
    @Test
    @DisplayName("any history: the next is unwatched, and marking what is next always ends")
    void anyHistory() {
        Random random = new Random(442);
        for (int round = 0; round < 2_000; round++) {
            List<Ep> episodes = new ArrayList<>();
            for (int i = 0, count = random.nextInt(9); i < count; i++) {
                episodes.add(new Ep(i + 1, random.nextInt(4), "e" + i));
            }
            Map<Long, Instant> watchedAt = new HashMap<>();
            for (Ep episode : episodes) {
                if (random.nextBoolean()) {
                    NextEpisode.noteWatch(watchedAt, episode.id(), random.nextInt(5) == 0 ? null : day(random.nextInt(4)));
                }
            }
            Instant now = day(100);
            for (int marks = 0; ; marks++) {
                assertThat(marks).isLessThanOrEqualTo(episodes.size());
                Ep next = NextEpisode.of(episodes, Ep::id, Ep::season, watchedAt);
                if (next == null) {
                    break;
                }
                assertThat(next.season()).isPositive();
                assertThat(watchedAt).doesNotContainKey(next.id());
                now = now.plusSeconds(1);
                NextEpisode.noteWatch(watchedAt, next.id(), now);
            }
        }
    }

    private static String next(List<Ep> aired, Map<Long, Instant> watchedAt) {
        Ep next = NextEpisode.of(aired, Ep::id, Ep::season, watchedAt);
        return next == null ? null : next.code();
    }

    private static List<String> following(List<Ep> aired, Map<Long, Instant> watchedAt, String next, int count) {
        Ep from = aired.stream().filter(e -> e.code().equals(next)).findFirst().orElseThrow();
        return NextEpisode.after(aired, Ep::id, Ep::season, watchedAt, from, count).stream().map(Ep::code).toList();
    }

    private static List<Ep> aired(String... codes) {
        List<Ep> episodes = new ArrayList<>();
        for (String code : codes) {
            episodes.add(new Ep(idOf(code), Integer.valueOf(code.substring(0, code.indexOf('x'))), code));
        }
        return episodes;
    }

    /** An episode the catalogue gave no season, and then the one named. */
    private static List<Ep> withoutSeason(String code) {
        List<Ep> episodes = new ArrayList<>(List.of(new Ep(99, null, "none")));
        episodes.addAll(aired(code));
        return episodes;
    }

    /** Pairs of an episode and the day it was watched. */
    private static Map<Long, Instant> watched(Object... pairs) {
        Map<Long, Instant> watchedAt = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            NextEpisode.noteWatch(watchedAt, idOf((String) pairs[i]),
                    pairs[i + 1] == null ? null : day((Integer) pairs[i + 1]));
        }
        return watchedAt;
    }

    private static long idOf(String code) {
        String[] parts = code.split("x");
        return Long.parseLong(parts[0]) * 100 + Long.parseLong(parts[1]);
    }

    private static Instant day(int day) {
        return Instant.parse("2026-01-01T20:00:00Z").plusSeconds(day * 86_400L);
    }
}

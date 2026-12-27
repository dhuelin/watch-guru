package com.dhuelin.dev.watchguru.streaming.trakt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What a link keeps about how far it has read, and what an older value means. */
class TraktCursorTest {

    private static final Instant FROM = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant BEFORE = Instant.parse("2024-05-01T08:30:01Z");

    @Test
    @DisplayName("nothing stored is nothing read, and stores nothing")
    void nothingRead() {
        assertThat(TraktCursor.parse(null)).isEqualTo(TraktCursor.NOTHING_READ);
        assertThat(TraktCursor.parse("  ")).isEqualTo(TraktCursor.NOTHING_READ);
        assertThat(TraktCursor.NOTHING_READ.write()).isNull();
    }

    @Test
    @DisplayName("a history read to its beginning keeps only where to ask for what is new")
    void readToTheBeginning() {
        TraktCursor cursor = new TraktCursor(FROM, null, null);

        assertThat(cursor.write()).isEqualTo("v2;from=2026-12-01T10:00:00Z");
        assertThat(TraktCursor.parse(cursor.write())).isEqualTo(cursor);
    }

    @Test
    @DisplayName("an older stretch still to read, a title waited for and the titles given up come back as they were written")
    void roundTrip() {
        TraktCursor cursor = new TraktCursor(FROM,
                new TraktCursor.Older(Instant.parse("2020-01-01T00:00:00Z"), BEFORE),
                new TraktCursor.Held("1a2b3c", Instant.parse("2026-12-01T09:00:00Z")),
                List.of("-7f00aa01", "4c26369a"));

        String stored = cursor.write();

        assertThat(stored).isEqualTo("v2;from=2026-12-01T10:00:00Z;since=2020-01-01T00:00:00Z"
                + ";before=2024-05-01T08:30:01Z;held=1a2b3c@2026-12-01T09:00:00Z;gave=-7f00aa01,4c26369a");
        assertThat(TraktCursor.parse(stored)).isEqualTo(cursor);
    }

    @Test
    @DisplayName("the longest value there can be fits the column")
    void fitsTheColumn() {
        // Five titles given up, each mark at its longest, and every other part.
        TraktCursor cursor = new TraktCursor(FROM,
                new TraktCursor.Older(Instant.parse("2020-01-01T00:00:00Z"), BEFORE),
                new TraktCursor.Held("ffffffff", Instant.parse("2026-12-01T09:00:00Z")),
                List.of("ffffffff", "ffffffff", "ffffffff", "ffffffff", "ffffffff"));

        // linked_streaming_account.last_sync_cursor is 255 characters.
        assertThat(cursor.write().length()).isLessThan(200);
    }

    @Test
    @DisplayName("a first sync that has not finished has no cursor yet, only what is left")
    void firstSyncUnderWay() {
        TraktCursor cursor = new TraktCursor(null, new TraktCursor.Older(null, BEFORE), null);

        assertThat(cursor.write()).isEqualTo("v2;before=2024-05-01T08:30:01Z");
        assertThat(TraktCursor.parse(cursor.write())).isEqualTo(cursor);
    }

    @Test
    @DisplayName("the whole history still to read is not mistaken for all of it read")
    void wholeHistoryStillToRead() {
        TraktCursor cursor = new TraktCursor(FROM, new TraktCursor.Older(null, null), null);

        assertThat(TraktCursor.parse(cursor.write())).isEqualTo(cursor);
        assertThat(TraktCursor.parse(cursor.write()).older()).isNotNull();
    }

    @Test
    @DisplayName("no page number is kept: the next run reads a crowded second from its first page")
    void noPageKept() {
        // Even where one is written, by whatever wrote it.
        assertThat(TraktCursor.parse("v2;before=2024-05-01T08:30:01Z;page=3").older())
                .isEqualTo(new TraktCursor.Older(null, BEFORE));
    }

    @Test
    @DisplayName("a value from before this format means: the newest part was read, the older part may not have been")
    void aValueFromBefore() {
        TraktCursor cursor = TraktCursor.parse("2026-09-11T18:59:00Z");

        assertThat(cursor.from()).isEqualTo(Instant.parse("2026-09-11T18:59:00Z"));
        // Those links read at most their newest 2,000 viewings (#410).
        assertThat(cursor.older()).isEqualTo(
                new TraktCursor.Older(null, Instant.parse("2026-09-11T18:59:01Z")));
        assertThat(cursor.held()).isNull();
        assertThat(cursor.gaveUp()).isEmpty();
    }

    @Test
    @DisplayName("what is new and not read yet joins the older stretch below it")
    void joined() {
        TraktCursor.Older fresh = new TraktCursor.Older(FROM, Instant.parse("2026-12-20T00:00:01Z"));
        TraktCursor.Older below = new TraktCursor.Older(null, BEFORE);

        assertThat(fresh.joinedWith(below))
                .isEqualTo(new TraktCursor.Older(null, Instant.parse("2026-12-20T00:00:01Z")));
        assertThat(fresh.joinedWith(null)).isEqualTo(fresh);
    }

    @Test
    @DisplayName("a value nobody can read is said to be so, not guessed at")
    void unreadable() {
        assertThatThrownBy(() -> TraktCursor.parse("yesterday")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> TraktCursor.parse("v2;from=soon")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> TraktCursor.parse("v2;held=nothing")).isInstanceOf(RuntimeException.class);
    }

    @Test
    @DisplayName("every viewing of one title has the same mark, whatever the episode")
    void oneMarkPerTitle() {
        assertThat(TraktCursor.keyOf("tt0903747", "TV_SERIES", "Breaking Bad", 2008))
                .isEqualTo(TraktCursor.keyOf("tt0903747", "TV_SERIES", "Breaking Bad (US)", null))
                .doesNotContain("@").doesNotContain(";");
        assertThat(TraktCursor.keyOf(null, "MOVIE", "Heat", 1995))
                .isNotEqualTo(TraktCursor.keyOf(null, "MOVIE", "Heat", 1986));
    }
}

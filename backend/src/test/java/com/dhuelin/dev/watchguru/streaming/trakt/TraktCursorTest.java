package com.dhuelin.dev.watchguru.streaming.trakt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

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
    @DisplayName("an older stretch still to read, and a title waited for, come back as they were written")
    void roundTrip() {
        TraktCursor cursor = new TraktCursor(FROM,
                new TraktCursor.Older(Instant.parse("2020-01-01T00:00:00Z"), BEFORE, 3),
                new TraktCursor.Held("1a2b3c", Instant.parse("2026-12-01T09:00:00Z")));

        String stored = cursor.write();

        assertThat(stored).isEqualTo("v2;from=2026-12-01T10:00:00Z;since=2020-01-01T00:00:00Z"
                + ";before=2024-05-01T08:30:01Z;page=3;held=1a2b3c@2026-12-01T09:00:00Z");
        assertThat(TraktCursor.parse(stored)).isEqualTo(cursor);
        // The column is 255 characters.
        assertThat(stored.length()).isLessThan(200);
    }

    @Test
    @DisplayName("a first sync that has not finished has no cursor yet, only what is left")
    void firstSyncUnderWay() {
        TraktCursor cursor = new TraktCursor(null, new TraktCursor.Older(null, BEFORE, 1), null);

        assertThat(cursor.write()).isEqualTo("v2;before=2024-05-01T08:30:01Z;page=1");
        assertThat(TraktCursor.parse(cursor.write())).isEqualTo(cursor);
    }

    @Test
    @DisplayName("a value from before this format means: the newest part was read, the older part may not have been")
    void aValueFromBefore() {
        TraktCursor cursor = TraktCursor.parse("2026-09-11T18:59:00Z");

        assertThat(cursor.from()).isEqualTo(Instant.parse("2026-09-11T18:59:00Z"));
        // Those links read at most their newest 2,000 viewings (#410).
        assertThat(cursor.older()).isEqualTo(
                new TraktCursor.Older(null, Instant.parse("2026-09-11T18:59:01Z"), 1));
        assertThat(cursor.held()).isNull();
    }

    @Test
    @DisplayName("what is new and not read yet joins the older stretch below it")
    void joined() {
        TraktCursor.Older fresh = new TraktCursor.Older(FROM, Instant.parse("2026-12-20T00:00:01Z"), 2);
        TraktCursor.Older below = new TraktCursor.Older(null, BEFORE, 1);

        assertThat(fresh.joinedWith(below))
                .isEqualTo(new TraktCursor.Older(null, Instant.parse("2026-12-20T00:00:01Z"), 2));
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

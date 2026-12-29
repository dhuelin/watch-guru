package com.dhuelin.dev.watchguru.support;

import java.util.concurrent.atomic.AtomicLong;

/**
 * TMDB ids for titles that tests save.
 *
 * <p>The suite shares a database, and {@code title} is unique on
 * (tmdb_id, title_type). Tests used to take ids from
 * {@code nanoTime() % 100_000}, which can repeat, and did: it failed CI
 * twice and once stopped a production deploy. One counter for the whole run
 * cannot repeat. It starts from the clock so that a local database kept
 * between runs does not collide with the last one either.
 */
public final class TestIds {

    private static final AtomicLong NEXT =
            new AtomicLong(200_000_000L + System.currentTimeMillis() / 1000 % 1_000_000 * 1_000);

    private TestIds() {
    }

    public static long next() {
        return NEXT.getAndIncrement();
    }

    /** The first of {@code count} consecutive ids that nobody else gets. */
    public static long block(int count) {
        return NEXT.getAndAdd(count);
    }
}

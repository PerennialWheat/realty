package io.github.md5sha256.realty.neoforge;

import java.util.ArrayDeque;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SharedReadTest {
    @Test
    void sharesOnlyFreshResultsFromTheSameSource() {
        var work = new ArrayDeque<Runnable>();
        var cache = new SharedRead<String>();
        var db = new Object();
        var first = cache.get(db, 0, work::add, () -> "first");
        assertSame(first, cache.get(db, 2_000_000_000L, work::add, () -> "busy"));
        assertFalse(first.isDone());
        work.remove().run();
        assertEquals("first", first.join());
        var fresh = cache.get(db, 2_000_000_000L, Runnable::run, () -> "fresh");
        assertEquals("fresh", fresh.join());
        assertSame(fresh, cache.get(db, 2_000_000_001L, Runnable::run, () -> "unused"));
        var next = new Object();
        assertTrue(cache.get(next, 2_000_000_002L, Runnable::run, () -> {
            throw new IllegalStateException();
        }).isCompletedExceptionally());
        assertEquals("retry", cache.get(next, 2_000_000_003L, Runnable::run, () -> "retry").join());
    }
}

package io.github.md5sha256.realty.neoforge;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OrderedDbWorkTest {
    @Test
    void sameBlockWaitsForMainThreadCompletionButOtherBlocksProceed() {
        var db = new ArrayDeque<Runnable>();
        var main = new ArrayDeque<Runnable>();
        var work = new OrderedDbWork<String>(db::add, main::add);
        var results = new ArrayList<String>();
        work.submit("a", () -> "placed", (value, error) -> results.add(value));
        work.submit("a", () -> "broken", (value, error) -> results.add(value));
        work.submit("b", () -> "other", (value, error) -> results.add(value));
        assertTrue(work.busy("a"));
        assertEquals(2, db.size());
        db.remove().run();
        db.remove().run();
        assertTrue(results.isEmpty());
        assertTrue(db.isEmpty());
        main.remove().run();
        assertEquals(1, db.size());
        db.remove().run();
        main.remove().run();
        main.remove().run();
        assertFalse(work.busy("a"));
        assertEquals(List.of("placed", "other", "broken"), results);
    }

    @Test
    void failedWriteDoesNotBlockNextRequest() {
        var db = new ArrayDeque<Runnable>();
        var work = new OrderedDbWork<String>(db::add, Runnable::run);
        var results = new ArrayList<Boolean>();
        work.submit("a", () -> { throw new IllegalStateException(); }, (value, error) -> results.add(error != null));
        work.submit("a", () -> true, (value, error) -> results.add(value));
        db.remove().run();
        db.remove().run();
        assertEquals(List.of(true, true), results);
    }
}

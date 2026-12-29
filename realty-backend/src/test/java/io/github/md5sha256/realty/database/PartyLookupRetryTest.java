package io.github.md5sha256.realty.database;

import org.apache.ibatis.exceptions.PersistenceException;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PartyLookupRetryTest {
    private static PersistenceException conflict() {
        return new PersistenceException(new SQLException("Record changed", "HY000", 1020));
    }

    @Test
    void winnerCanBecomeVisibleAfterSeveralConflicts() {
        AtomicInteger calls = new AtomicInteger();
        int id = RealtyBackendImpl.retryPartyLookup(() -> {
            if (calls.incrementAndGet() <= 2) throw conflict();
            return 42;
        });
        assertEquals(42, id);
        assertEquals(3, calls.get());
    }

    @Test
    void persistentConflictIsBoundedAndOtherFailuresAreNotRetried() {
        assertAttempts(conflict(), 10);
        assertAttempts(new PersistenceException(new SQLException("Duplicate entry", "23000", 1062)), 10);
        assertAttempts(new PersistenceException(new SQLException("Deadlock", "40001", 1213)), 10);
        assertAttempts(new PersistenceException(new SQLException("Connection lost", "08006", 0)), 1);
        assertAttempts(new PersistenceException("Mapper failure"), 1);
    }

    @Test
    void interruptedWorkerStopsAndKeepsInterruptFlag() {
        Thread.currentThread().interrupt();
        try {
            assertAttempts(conflict(), 1);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private static void assertAttempts(PersistenceException failure, int expected) {
        AtomicInteger calls = new AtomicInteger();
        assertSame(failure, assertThrows(PersistenceException.class, () ->
                RealtyBackendImpl.retryPartyLookup(() -> {
                    calls.incrementAndGet();
                    throw failure;
                })));
        assertEquals(expected, calls.get());
    }
}

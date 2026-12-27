package io.github.md5sha256.realty.neoforge;

import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ReservationTest {
    @Test void failedReadRestoresExactlyOnce() {
        var attempts = new AtomicInteger();
        var offline = new IllegalStateException("offline");
        assertSame(offline, assertThrows(IllegalStateException.class,
                () -> Reservation.balance(() -> { throw offline; }, attempts::incrementAndGet)));
        assertEquals(1, attempts.get());
    }

    @Test void rollbackFailureDoesNotHideOriginalFailure() {
        var rollback = new IllegalStateException("restore");
        var error = assertThrows(IllegalStateException.class,
                () -> Reservation.balance(() -> Double.NaN, () -> { throw rollback; }));
        assertArrayEquals(new Throwable[] {rollback}, error.getSuppressed());
    }

    @Test void validBalanceLeavesReservationToPayment() {
        assertEquals(42, Reservation.balance(() -> 42, () -> fail("Unexpected rollback")));
    }
}

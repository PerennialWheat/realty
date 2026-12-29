package io.github.md5sha256.realty.neoforge;

import org.junit.jupiter.api.Test;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.*;

class ReservationTest {
    private final ExecutorService workers = Executors.newSingleThreadExecutor();

    @AfterEach void stop() {
        workers.shutdownNow();
    }

    @Test void stoppedWorkerRestoresWithoutReadingTheWallet() {
        AtomicInteger restores = new AtomicInteger();
        workers.shutdown();
        assertThrows(CancellationException.class, () -> Reservation.balance(workers,
                () -> fail("Unexpected balance query"), restores::incrementAndGet));
        assertEquals(1, restores.get());
    }

    @Test void stopDuringBalanceCheckRestoresBeforeWorkerExits() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicInteger restores = new AtomicInteger();
        var task = workers.submit(() -> assertThrows(CancellationException.class, () ->
                Reservation.balance(workers, () -> {
                    reading.countDown();
                    await(resume);
                    return 42;
                }, restores::incrementAndGet)));
        assertTrue(reading.await(5, TimeUnit.SECONDS));
        workers.shutdown();
        resume.countDown();
        task.get(5, TimeUnit.SECONDS);
        assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(1, restores.get());
    }

    @Test void stopAfterHandoffAllowsPaymentToFinishWithoutCompensation() throws Exception {
        CountDownLatch paying = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        var task = workers.submit(() -> {
            double balance = Reservation.balance(workers, () -> 42, () -> fail("Unexpected rollback"));
            paying.countDown();
            await(finish);
            return balance;
        });
        assertTrue(paying.await(5, TimeUnit.SECONDS));
        workers.shutdown();
        assertFalse(workers.isTerminated());
        finish.countDown();
        assertEquals(42.0, task.get(5, TimeUnit.SECONDS).doubleValue());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fail(interrupted);
        }
    }

    @Test void failedReadRestoresExactlyOnce() {
        var attempts = new AtomicInteger();
        var offline = new IllegalStateException("offline");
        assertSame(offline, assertThrows(IllegalStateException.class,
                () -> Reservation.balance(workers, () -> { throw offline; }, attempts::incrementAndGet)));
        assertEquals(1, attempts.get());
    }

    @Test void rollbackFailureDoesNotHideOriginalFailure() {
        var rollback = new IllegalStateException("restore");
        var error = assertThrows(IllegalStateException.class,
                () -> Reservation.balance(workers, () -> Double.NaN, () -> { throw rollback; }));
        assertArrayEquals(new Throwable[] {rollback}, error.getSuppressed());
    }

    @Test void validBalanceLeavesReservationToPayment() {
        assertEquals(42, Reservation.balance(workers, () -> 42, () -> fail("Unexpected rollback")));
    }
}

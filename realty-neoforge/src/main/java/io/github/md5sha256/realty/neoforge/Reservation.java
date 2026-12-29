package io.github.md5sha256.realty.neoforge;

import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.function.DoubleSupplier;

/** A failed balance read is known to precede any debit. Never use this guard around payment. */
final class Reservation {
    private Reservation() {}

    static void checkOpen(ExecutorService workers) {
        if (workers.isShutdown()) throw new CancellationException("Realty stopping before payment");
    }

    static double balance(ExecutorService workers, DoubleSupplier read, Runnable rollback) {
        try {
            checkOpen(workers);
            double balance = read.getAsDouble();
            if (!Double.isFinite(balance)) throw new IllegalStateException("Invalid wallet balance");
            // This is the handoff to payment. Shutdown waits for the rest of the worker task.
            checkOpen(workers);
            return balance;
        } catch (RuntimeException failure) {
            try {
                rollback.run();
            } catch (RuntimeException restoreFailure) {
                failure.addSuppressed(restoreFailure);
            }
            throw failure;
        }
    }
}

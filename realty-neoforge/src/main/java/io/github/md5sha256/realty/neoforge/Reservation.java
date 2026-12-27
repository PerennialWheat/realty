package io.github.md5sha256.realty.neoforge;

import java.util.function.DoubleSupplier;

/** A failed balance read is known to precede any debit. Never use this guard around payment. */
final class Reservation {
    private Reservation() {}

    static double balance(DoubleSupplier read, Runnable rollback) {
        try {
            double balance = read.getAsDouble();
            if (!Double.isFinite(balance)) throw new IllegalStateException("Invalid wallet balance");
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

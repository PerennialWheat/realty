package io.github.md5sha256.realty.neoforge;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/** Share an in-flight or recent display query, never across backend replacements. */
final class SharedRead<T> {
    private Object source;
    private long started;
    private CompletableFuture<T> result;

    synchronized CompletableFuture<T> get(Object source, long now, Executor worker, Supplier<T> read) {
        if (result == null || this.source != source || result.isCompletedExceptionally()
                || (result.isDone() && now - started >= 1_000_000_000L)) {
            result = CompletableFuture.supplyAsync(read, worker);
            this.source = source;
            started = now;
        }
        return result;
    }
}

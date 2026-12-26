package io.github.md5sha256.realty.neoforge;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/** Server-thread queue. A break must follow an earlier registration, even on a multi-worker pool. */
final class OrderedDbWork<K> {
    private final Executor database;
    private final Executor main;
    private final Map<K, ArrayDeque<Runnable>> queues = new HashMap<>();

    OrderedDbWork(Executor database, Executor main) {
        this.database = database;
        this.main = main;
    }

    boolean busy(K key) {
        return queues.containsKey(key);
    }

    <T> void submit(K key, Supplier<T> work, BiConsumer<T, Throwable> complete) {
        var queue = queues.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        queue.add(() -> {
            CompletableFuture<T> result;
            try {
                result = CompletableFuture.supplyAsync(work, database);
            } catch (RuntimeException failure) {
                result = CompletableFuture.failedFuture(failure);
            }
            result.whenComplete((value, failure) -> main.execute(() -> {
                try {
                    complete.accept(value, failure);
                } finally {
                    queue.removeFirst();
                    if (queue.isEmpty()) queues.remove(key);
                    else queue.getFirst().run();
                }
            }));
        });
        if (queue.size() == 1) queue.getFirst().run();
    }
}

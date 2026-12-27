package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.api.SignCache.RegionKey;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** Only in-flight reads need tombstones. A sale must not invalidate other plots in a bulk sync. */
final class AccessReads {
    static final class Snapshot {
        private final Set<RegionKey> invalid = ConcurrentHashMap.newKeySet();

        boolean current(String id, UUID world) {
            return !invalid.contains(key(id, world));
        }
    }

    private final Set<Snapshot> active = ConcurrentHashMap.newKeySet();

    private static RegionKey key(String id, UUID world) {
        return new RegionKey(id.toLowerCase(Locale.ROOT), world);
    }

    void invalidate(String id, UUID world) {
        var key = key(id, world);
        for (var snapshot : active) snapshot.invalid.add(key);
    }

    <T> CompletableFuture<T> track(Function<Snapshot, CompletableFuture<T>> action) {
        var snapshot = new Snapshot();
        active.add(snapshot);
        try {
            var result = action.apply(snapshot);
            result.whenComplete((ignored, failure) -> active.remove(snapshot));
            return result;
        } catch (RuntimeException failure) {
            active.remove(snapshot);
            throw failure;
        }
    }
}

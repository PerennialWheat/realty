package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.database.ChunkBounds;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Main-thread queue matching Paper ChunkSignBatcher. Tickets distinguish unload/reload at the same position. */
final class ChunkSignBatcher {
    private static final int MAX_CHUNKS_PER_QUERY = 64;

    static final class Ticket {
        private final ChunkBounds bounds;
        private boolean ready;
        private Map<UUID, Runnable> clicks;

        Ticket(ChunkBounds bounds) {
            this.bounds = bounds;
        }

        ChunkBounds bounds() {
            return bounds;
        }
    }

    private final Executor later;
    private final BiConsumer<UUID, List<Ticket>> submit;
    private final Map<UUID, Map<ChunkBounds, Ticket>> pending = new LinkedHashMap<>();
    private final Map<UUID, Map<ChunkBounds, Ticket>> loading = new HashMap<>();

    ChunkSignBatcher(Executor later, BiConsumer<UUID, List<Ticket>> submit) {
        this.later = later;
        this.submit = submit;
    }

    static void forEachQuery(List<Ticket> tickets, Consumer<List<ChunkBounds>> read) {
        for (int i = 0; i < tickets.size(); i += MAX_CHUNKS_PER_QUERY) {
            var slice = tickets.subList(i, Math.min(i + MAX_CHUNKS_PER_QUERY, tickets.size()));
            read.accept(slice.stream().map(Ticket::bounds).toList());
        }
    }

    void load(UUID world, int x, int z) {
        if (pending.isEmpty()) later.execute(this::flush);
        ChunkBounds bounds = ChunkBounds.ofChunk(x, z);
        Ticket ticket = pending.computeIfAbsent(world, ignored -> new LinkedHashMap<>())
                .computeIfAbsent(bounds, Ticket::new);
        loading.computeIfAbsent(world, ignored -> new HashMap<>()).put(bounds, ticket);
    }

    void invalidate(UUID world, int x, int z) {
        var tickets = loading.get(world);
        if (tickets != null) tickets.remove(ChunkBounds.ofChunk(x, z));
    }

    boolean ready(UUID world, int x, int z) {
        var tickets = loading.get(world);
        var current = tickets == null ? null : tickets.get(ChunkBounds.ofChunk(x, z));
        return current != null && current.ready;
    }

    /** Keep only the latest interaction per player during a load, including held-click repeats. */
    void afterLoad(UUID world, int x, int z, UUID player, Runnable action) {
        var bounds = ChunkBounds.ofChunk(x, z);
        var ticket = loading.getOrDefault(world, Map.of()).get(bounds);
        if (ticket == null) {
            load(world, x, z);
            ticket = loading.get(world).get(bounds);
        }
        if (ticket.ready) {
            action.run();
            return;
        }
        if (ticket.clicks == null) ticket.clicks = new LinkedHashMap<>();
        ticket.clicks.put(player, action);
    }

    boolean finish(UUID world, Ticket ticket) {
        var tickets = loading.get(world);
        if (ticket.ready || tickets == null || tickets.get(ticket.bounds()) != ticket) return false;
        ticket.ready = true;
        if (ticket.clicks != null) {
            // Let the rest of this batch populate the cache before resolving the click.
            var callbacks = ticket.clicks;
            ticket.clicks = null;
            later.execute(() -> {
                if (loading.get(world) == tickets && tickets.get(ticket.bounds()) == ticket) {
                    callbacks.values().forEach(Runnable::run);
                }
            });
        }
        return true;
    }

    void failed(UUID world, List<Ticket> batch) {
        var tickets = loading.get(world);
        if (tickets == null) return;
        for (Ticket ticket : batch) {
            if (tickets.get(ticket.bounds()) == ticket) tickets.remove(ticket.bounds());
        }
    }

    void retryPending() {
        loading.forEach((world, tickets) -> tickets.forEach((bounds, ticket) -> {
            if (!ticket.ready) load(world, bounds.minX() >> 4, bounds.minZ() >> 4);
        }));
    }

    void reload() {
        var worlds = new LinkedHashMap<>(loading);
        reset();
        worlds.forEach((world, tickets) -> tickets.keySet().forEach(bounds ->
                load(world, bounds.minX() >> 4, bounds.minZ() >> 4)));
    }

    void reset() {
        loading.clear();
        pending.clear();
    }

    private void flush() {
        var batch = new LinkedHashMap<>(pending);
        pending.clear();
        batch.forEach((world, tickets) -> {
            var active = loading.get(world);
            if (active == null) return;
            var work = tickets.values().stream().filter(t -> active.get(t.bounds()) == t).toList();
            if (!work.isEmpty()) submit.accept(world, work);
        });
    }
}

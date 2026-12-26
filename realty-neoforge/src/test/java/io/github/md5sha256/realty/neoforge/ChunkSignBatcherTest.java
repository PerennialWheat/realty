package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.database.ChunkBounds;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkSignBatcherTest {
    private final ArrayDeque<Runnable> later = new ArrayDeque<>();
    private final Map<UUID, List<ChunkSignBatcher.Ticket>> batches = new LinkedHashMap<>();
    private final ChunkSignBatcher queue = new ChunkSignBatcher(later::add, batches::put);
    private final UUID world = UUID.randomUUID();

    @Test
    void clicksJoinInFlightReadAndExpireWithTheirTicket() {
        var clicks = new java.util.ArrayList<Integer>();
        var player = UUID.randomUUID();
        queue.load(world, 1, 2);
        later.remove().run();
        queue.afterLoad(world, 1, 2, player, () -> clicks.add(1));
        queue.afterLoad(world, 1, 2, player, () -> clicks.add(2));
        assertTrue(later.isEmpty());
        assertTrue(queue.finish(world, batches.get(world).getFirst()));
        assertTrue(clicks.isEmpty());
        later.remove().run();
        assertEquals(List.of(2), clicks);
        queue.invalidate(world, 1, 2);
        queue.afterLoad(world, 1, 2, player, () -> clicks.add(3));
        later.remove().run();
        assertTrue(queue.finish(world, batches.get(world).getFirst()));
        queue.reload();
        later.remove().run();
        assertEquals(List.of(2), clicks);
    }

    @Test
    void deduplicatesWithinWorldAndDropsUnloadedChunks() {
        var other = UUID.randomUUID();
        for (int i = 0; i < 65; i++) queue.load(world, i, -1);
        queue.load(world, 0, -1);
        queue.load(other, 0, -1);
        queue.load(other, 1, 1);
        queue.invalidate(other, 1, 1);
        assertEquals(1, later.size());
        later.remove().run();
        assertEquals(65, batches.get(world).size());
        var queries = new java.util.ArrayList<List<ChunkBounds>>();
        ChunkSignBatcher.forEachQuery(batches.get(world), queries::add);
        assertEquals(2, queries.size());
        assertEquals(64, queries.getFirst().size());
        assertEquals(List.of(ChunkBounds.ofChunk(64, -1)), queries.getLast());
        assertEquals(1, batches.get(other).size());
        assertEquals(ChunkBounds.ofChunk(0, -1), batches.get(other).getFirst().bounds());
    }

    @Test
    void failedWorkCanRetryAndReloadRebuildsOnlyLoadedChunks() {
        queue.load(world, -2, 5);
        queue.load(world, -3, 5);
        later.remove().run();
        queue.failed(world, batches.get(world));
        assertFalse(queue.ready(world, -2, 5));
        queue.load(world, -2, 5);
        later.remove().run();
        var work = batches.get(world).getFirst();
        assertTrue(queue.finish(world, work));
        assertTrue(queue.ready(world, -2, 5));
        queue.reload();
        assertFalse(queue.ready(world, -2, 5));
        later.remove().run();
        assertEquals(1, batches.get(world).size());
        assertTrue(queue.finish(world, batches.get(world).getFirst()));
        queue.invalidate(world, -2, 5);
        assertFalse(queue.ready(world, -2, 5));
    }

    @Test
    void lateResultsCannotReplaceANewerLoadOrSurviveDatabaseSwitch() {
        queue.load(world, 0, 0);
        later.remove().run();
        var first = batches.get(world).getFirst();
        queue.invalidate(world, 0, 0);
        queue.load(world, 0, 0);
        later.remove().run();
        var second = batches.get(world).getFirst();
        assertFalse(queue.finish(world, first));
        assertTrue(queue.finish(world, second));
        assertFalse(queue.finish(world, second));
        queue.load(world, 0, 0);
        later.remove().run();
        queue.reset();
        assertFalse(queue.finish(world, batches.get(world).getFirst()));
    }
}

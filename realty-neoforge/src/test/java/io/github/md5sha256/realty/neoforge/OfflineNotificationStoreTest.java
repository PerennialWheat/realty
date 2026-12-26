package io.github.md5sha256.realty.neoforge;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OfflineNotificationStoreTest {
    @Test
    void coalescesBurstsAndFlushSupersedesQueuedWrites(@TempDir Path dir) {
        var tasks = new ArrayDeque<Runnable>();
        var file = dir.resolve("pending.json");
        var store = new OfflineNotificationStore(file, Logger.getAnonymousLogger(), tasks::add);
        var player = UUID.randomUUID();
        for (int i = 0; i < 150; i++) store.enqueue(player, Component.text("notice " + i));
        assertEquals(1, tasks.size());
        tasks.remove().run();
        assertEquals(100, new OfflineNotificationStore(file, Logger.getAnonymousLogger(), Runnable::run).count(player));
        store.drain(player);
        store.flush();
        store.enqueue(player, Component.text("latest"));
        tasks.remove().run();
        assertEquals(1, new OfflineNotificationStore(file, Logger.getAnonymousLogger(), Runnable::run).count(player));
    }

    @Test
    void reloadPreservesPendingWritesAndDoesNotResurrectDrainedMessages(@TempDir Path dir) {
        var tasks = new ArrayDeque<Runnable>();
        var file = dir.resolve("pending.json");
        var store = new OfflineNotificationStore(file, Logger.getAnonymousLogger(), tasks::add);
        var player = UUID.randomUUID();
        store.enqueue(player, Component.text("first"));
        store.reload();
        assertEquals(1, store.drain(player).size());
        store.reload();
        while (!tasks.isEmpty()) tasks.remove().run();
        assertEquals(0, store.count(player));
        assertEquals(0, new OfflineNotificationStore(file, Logger.getAnonymousLogger(), Runnable::run).count(player));
    }
}

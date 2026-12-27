package io.github.md5sha256.realty.neoforge;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import static org.junit.jupiter.api.Assertions.*;

class AccessReadsTest {
    @Test void oldReadCannotReapplyFormerHoldersAfterSale() {
        var reads = new AccessReads();
        var world = UUID.randomUUID();
        var loaded = new CompletableFuture<Void>();
        var bulk = reads.track(view -> loaded.thenRun(() -> {
            assertFalse(view.current("Plot", world));
            assertTrue(view.current("other", world));
            assertTrue(view.current("Plot", UUID.randomUUID()));
        }));
        var single = reads.track(view -> loaded.thenApply(value -> view.current("plot", world)));
        reads.invalidate("PLOT", world);
        assertTrue(reads.track(view -> CompletableFuture.completedFuture(view.current("Plot", world))).join());
        loaded.complete(null);
        bulk.join();
        assertFalse(single.join());
    }
}

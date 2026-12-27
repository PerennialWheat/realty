package io.github.md5sha256.realty.schematic;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CaptureRegistryTest {
    @Test
    void redrawReservesOnlyItsRegionUntilCompletionOrShutdown() {
        var registry = new CaptureRegistry();
        var world = UUID.randomUUID();
        assertTrue(registry.beginRedraw("plot", world));
        assertTrue(registry.isInFlight("plot", world));
        assertFalse(registry.beginRedraw("plot", world));
        assertTrue(registry.beginRedraw("plot", UUID.randomUUID()));
        assertTrue(registry.beginRedraw("other", world));
        registry.finish("plot", world);
        assertTrue(registry.beginRedraw("plot", world));
        registry.cancelAll();
        assertFalse(registry.isInFlight("plot", world));
        assertFalse(registry.isInFlight("other", world));
    }
}

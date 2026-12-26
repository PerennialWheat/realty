package io.github.md5sha256.realty.neoforge;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RegistryIndexTest {
    @Test
    void ordinarySignsAndDifferentWorldsPassThroughWhileRegisteredPositionsSurviveRenames() {
        var index = new RegistryIndex();
        var world = UUID.randomUUID();
        var other = UUID.randomUUID();
        index.add("plot", world);
        index.add("plot", other);
        index.signs.put(world, 4, 63, -1, 7, "plot", world);
        assertNull(index.signs.get(other, 4, 63, -1));
        assertNull(index.signs.get(world, 4, 64, -1));
        assertTrue(index.contains("PLOT", world));
        assertEquals(List.of("plot"), index.names());
        index.rename("plot", "renamed", world);
        assertEquals(List.of("plot", "renamed"), index.names());
        assertFalse(index.contains("plot", world));
        assertEquals("renamed", index.signs.get(world, 4, 63, -1).worldGuardRegionId());
        index.remove("renamed", world);
        assertNull(index.signs.get(world, 4, 63, -1));
        assertEquals(List.of("plot"), index.names());
    }
}

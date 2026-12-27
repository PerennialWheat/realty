package io.github.md5sha256.realty.neoforge;

import com.sk89q.worldedit.math.BlockVector2;
import com.sk89q.worldedit.regions.Polygonal2DRegion;
import com.sk89q.worldguard.protection.regions.ProtectedPolygonalRegion;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RegionCreationTest {
    @Test
    void requiresASelectionAndPreservesItsFootprint() {
        assertNull(WorldGuardBridge.Creation.from("plot", null));
        var points = List.of(BlockVector2.at(0, 0), BlockVector2.at(10, 0), BlockVector2.at(0, 10));
        var selection = new Polygonal2DRegion(null, points, 50, 64);
        var created = WorldGuardBridge.Creation.from("plot", selection);
        var polygon = assertInstanceOf(ProtectedPolygonalRegion.class, created.region());
        assertEquals(points, polygon.getPoints());
        assertTrue(polygon.contains(1, 55, 1));
        assertFalse(polygon.contains(9, 55, 9));
    }
}

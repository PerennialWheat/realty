package io.github.md5sha256.realty.database;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.UUID;

class RealtySchematicBackendTest extends AbstractDatabaseTest {

    private static final UUID WORLD_ID = UUID.fromString("8f4d1c2e-0000-0000-0000-0000000000dd");

    @Test
    void storeThenGetReturnsTheBytes() {
        try (SqlSessionWrapper session = database.openSession(true)) {
            session.realtyRegionMapper().registerWorldGuardRegion("plot_b", WORLD_ID);
        }
        Assertions.assertTrue(logic.storeSchematic("plot_b", WORLD_ID, new byte[]{4, 5}));
        Assertions.assertArrayEquals(new byte[]{4, 5}, logic.getSchematic("plot_b", WORLD_ID));
    }

    @Test
    void getReturnsNullWhenNothingWasCaptured() {
        try (SqlSessionWrapper session = database.openSession(true)) {
            session.realtyRegionMapper().registerWorldGuardRegion("plot_b", WORLD_ID);
        }
        Assertions.assertNull(logic.getSchematic("plot_b", WORLD_ID));
    }

    @Test
    void storeReportsFailureForAnUnregisteredRegion() {
        Assertions.assertFalse(logic.storeSchematic("nope", WORLD_ID, new byte[]{1}));
    }

    @Test
    void aReCaptureReportsSuccessAndReplacesTheBytes() {
        // MariaDB reports two affected rows for an ON DUPLICATE KEY UPDATE that
        // updates, so a "== 1" check here would call a successful re-capture a
        // failure and skip recording the cooldown.
        try (SqlSessionWrapper session = database.openSession(true)) {
            session.realtyRegionMapper().registerWorldGuardRegion("plot_b", WORLD_ID);
        }
        Assertions.assertTrue(logic.storeSchematic("plot_b", WORLD_ID, new byte[]{1}));
        Assertions.assertTrue(logic.storeSchematic("plot_b", WORLD_ID, new byte[]{2, 2}));
        Assertions.assertArrayEquals(new byte[]{2, 2}, logic.getSchematic("plot_b", WORLD_ID));
    }

    @Test
    void deleteRemovesTheCapture() {
        register("plot_b", WORLD_ID);
        Assertions.assertTrue(logic.storeSchematic("plot_b", WORLD_ID, new byte[]{1}));

        Assertions.assertTrue(logic.deleteSchematic("plot_b", WORLD_ID));
        Assertions.assertNull(logic.getSchematic("plot_b", WORLD_ID));
    }

    @Test
    void deleteReportsFalseWhenNothingWasCaptured() {
        register("plot_b", WORLD_ID);
        Assertions.assertFalse(logic.deleteSchematic("plot_b", WORLD_ID));
    }

    @Test
    void deleteReportsFalseForAnUnregisteredRegion() {
        Assertions.assertFalse(logic.deleteSchematic("nope", WORLD_ID));
    }

    @Test
    void deleteLeavesTheSameNameInAnotherWorld() {
        UUID otherWorld = UUID.fromString("8f4d1c2e-0000-0000-0000-0000000000ee");
        register("plot_b", WORLD_ID);
        register("plot_b", otherWorld);
        Assertions.assertTrue(logic.storeSchematic("plot_b", WORLD_ID, new byte[]{1}));
        Assertions.assertTrue(logic.storeSchematic("plot_b", otherWorld, new byte[]{7}));

        Assertions.assertTrue(logic.deleteSchematic("plot_b", WORLD_ID));
        Assertions.assertArrayEquals(new byte[]{7}, logic.getSchematic("plot_b", otherWorld));
    }

    @Test
    void deletionRemovesBytesAndLateCaptureCannotOverwriteReplacement() {
        register("plot_b", WORLD_ID);
        int old = logic.schematicTarget("plot_b", WORLD_ID);
        Assertions.assertTrue(logic.storeSchematicIfCurrent("plot_b", WORLD_ID, old, new byte[]{1}));
        Assertions.assertEquals(1, logic.deleteRegion("plot_b", WORLD_ID));
        Assertions.assertNull(logic.schematicTarget("plot_b", WORLD_ID));
        try (SqlSessionWrapper session = database.openSession(true);
             var query = session.session().getConnection().prepareStatement(
                     "SELECT COUNT(*) FROM RealtySchematic WHERE realtyRegionId = ?")) {
            query.setInt(1, old);
            try (var result = query.executeQuery()) {
                Assertions.assertTrue(result.next());
                Assertions.assertEquals(0, result.getInt(1));
            }
        } catch (java.sql.SQLException failure) {
            throw new AssertionError(failure);
        }
        register("plot_b", WORLD_ID);
        Assertions.assertTrue(logic.storeSchematic("plot_b", WORLD_ID, new byte[]{2}));
        Assertions.assertFalse(logic.storeSchematicIfCurrent("plot_b", WORLD_ID, old, new byte[]{3}));
        Assertions.assertArrayEquals(new byte[]{2}, logic.getSchematic("plot_b", WORLD_ID));
    }

    @Test
    void rollingBackDeletionRestoresRegistrationAndPreviewTogether() {
        register("plot_b", WORLD_ID);
        Assertions.assertTrue(logic.storeSchematic("plot_b", WORLD_ID, new byte[]{1}));
        try (SqlSessionWrapper session = database.openSession()) {
            Assertions.assertEquals(1, session.realtyRegionMapper().deleteByRealtyRegionId(
                    logic.schematicTarget("plot_b", WORLD_ID)));
            session.session().rollback();
        }
        Assertions.assertArrayEquals(new byte[]{1}, logic.getSchematic("plot_b", WORLD_ID));
    }

    private void register(String regionId, UUID worldId) {
        try (SqlSessionWrapper session = database.openSession(true)) {
            session.realtyRegionMapper().registerWorldGuardRegion(regionId, worldId);
        }
    }
}

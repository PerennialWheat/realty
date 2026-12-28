package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.api.AccountKind;
import io.github.md5sha256.realty.api.Party;
import io.github.md5sha256.realty.api.RegionState;
import io.github.md5sha256.realty.api.SignProfile;
import io.github.md5sha256.realty.party.FirmStaff;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class PlotResolutionTest {
    @Test void oneReadPerSourceEvenOnFailureButNextPassRetries() {
        var reads = new AtomicInteger();
        var party = Party.account(7, AccountKind.GOVERNMENT);
        for (int pass = 1; pass <= 2; pass++) {
            var lookups = new PlotAccessService.Lookups(ignored -> {
                reads.incrementAndGet();
                return new PlotAccessService.OwnersResult(Set.of(), Set.of(), "offline");
            }, ignored -> {
                reads.incrementAndGet();
                return new FirmStaff.Result.Unavailable("offline");
            });
            for (int i = 0; i < 2000; i++) {
                assertEquals("offline", lookups.owners(party).problem());
                assertInstanceOf(FirmStaff.Result.Unavailable.class, lookups.firm(3));
            }
            assertEquals(2 * pass, reads.get());
        }
    }

    @Test void roleFiltersAndWholeFirmGrantsStaySeparate() {
        var owner = UUID.randomUUID();
        var employee = UUID.randomUUID();
        var firm = new FirmStaff.Result.Staff(1, false, owner, Map.of(employee, "Manager"), "Firm");
        var lookups = new PlotAccessService.Lookups(ignored -> fail(), ignored -> firm);
        assertEquals(Set.of(employee), lookups.granted(3, firm, "manager"));
        assertTrue(lookups.granted(3, firm, "Employee").isEmpty());
        assertEquals(Set.of(owner, employee), lookups.granted(3, firm, ""));
    }

    @Test void staticProfilesOnlyNeedStateButDynamicFlagsAndSignsNeedDetails() {
        var profiles = new RegionProfileService(Logger.getAnonymousLogger());
        profiles.setGlobalFlagProfile(RegionState.ALL, 3, Map.of("build", "deny"));
        assertFalse(profiles.needsPlaceholders());
        profiles.addGroupedFlagProfile(Set.of("plot"), Map.of(RegionState.SOLD,
                new RegionProfileService.FlagProfile(null, Map.of("greeting", "<title_holder>"))));
        assertTrue(profiles.needsPlaceholders());
        profiles.clearGroupedFlagProfiles();
        assertFalse(profiles.needsPlaceholders());
        profiles.setGlobalSignProfile(RegionState.ALL, new SignProfile(List.of("<price>"), null, null));
        assertTrue(profiles.needsPlaceholders());
    }
}

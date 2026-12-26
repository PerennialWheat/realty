package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.api.ActorContext;
import io.github.md5sha256.realty.api.Party;
import io.github.md5sha256.realty.database.entity.FreeholdContractEntity;
import io.github.md5sha256.realty.database.entity.LeaseholdContractEntity;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static io.github.md5sha256.realty.neoforge.RegionRights.Owner.*;
import static io.github.md5sha256.realty.neoforge.RegionRights.mayManage;
import static org.junit.jupiter.api.Assertions.*;

class RegionRightsTest {
    private final UUID player = UUID.randomUUID();
    private final ActorContext actor = ActorContext.player(player, false);
    private final Party other = Party.personal(UUID.randomUUID());

    @Test
    void parentBuildRightsOnlyManageUnregisteredLand() {
        var open = new FreeholdContractEntity(1, other, null, null, false);
        assertTrue(mayManage(actor, null, null, INHERITED));
        assertFalse(mayManage(actor, open, null, INHERITED));
        assertTrue(mayManage(actor, open, null, DIRECT));
        assertFalse(mayManage(actor, null, null, NONE));
    }

    @Test
    void titleOverridesWorldGuardOwners() {
        var held = new FreeholdContractEntity(1, Party.personal(player), other, null, false);
        assertFalse(mayManage(actor, held, null, DIRECT));
        assertTrue(mayManage(actor, new FreeholdContractEntity(2, other, Party.personal(player), null, false), null, NONE));
    }

    @Test
    void vacantLeaseIgnoresStaleOwnersAndOccupiedLeaseIgnoresInheritedOwners() {
        var vacant = lease(null);
        var occupied = lease(player);
        assertFalse(mayManage(actor, null, vacant, DIRECT));
        assertFalse(mayManage(actor, null, occupied, INHERITED));
        assertTrue(mayManage(actor, null, occupied, DIRECT));
        assertTrue(mayManage(ActorContext.player(Party.playerUuidOf(other).orElseThrow(), false), null, vacant, NONE));
    }

    private LeaseholdContractEntity lease(UUID tenant) {
        return new LeaseholdContractEntity(2, other, tenant, 10, 600, null, null, null, null, null, null, true);
    }
}

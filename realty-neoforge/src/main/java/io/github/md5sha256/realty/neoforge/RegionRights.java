package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.api.ActorContext;
import io.github.md5sha256.realty.database.entity.FreeholdContractEntity;
import io.github.md5sha256.realty.database.entity.LeaseholdContractEntity;
import org.jetbrains.annotations.Nullable;

/** Mirrors Paper RegionRights. Building rights inherited from a parent do not grant lease management. */
final class RegionRights {
    enum Owner { DIRECT, INHERITED, NONE }

    private RegionRights() {
    }

    static boolean mayManage(ActorContext actor, @Nullable FreeholdContractEntity freehold,
                             @Nullable LeaseholdContractEntity lease, Owner owner) {
        if (freehold != null) {
            return freehold.titleHolderParty() != null ? actor.mayManage(freehold.titleHolderParty())
                    : owner == Owner.DIRECT || actor.mayDispose(freehold);
        }
        if (lease != null) {
            return (lease.tenantId() != null && owner == Owner.DIRECT) || actor.mayManage(lease.landlord());
        }
        return owner != Owner.NONE;
    }
}

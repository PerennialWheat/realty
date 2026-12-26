package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.Realty;
import io.github.md5sha256.realty.api.Party;
import io.github.md5sha256.realty.api.RealtyBackend;
import io.github.md5sha256.realty.api.SignCache.RegionKey;
import net.minecraft.server.level.ServerLevel;

import java.util.List;
import java.util.UUID;

/** One queue per server, shared across aliases, command tree reloads and sweeps. */
public final class RegionWork {
    private final Realty realty;
    final OrderedDbWork<RegionKey> writes;

    public RegionWork(Realty realty) {
        this.realty = realty;
        writes = new OrderedDbWork<>(realty.executors().dbExec(), realty.mainThread());
    }

    void updateChildLandlords(ServerLevel level, String parentId, RealtyBackend backend, Party newLandlord) {
        if (!RegionOps.worldGuardAvailable()) {
            return;
        }
        try {
            List<String> children = WorldGuardBridge.childRegionIds(level, parentId);
            if (!children.isEmpty()) {
                UUID world = RegionOps.worldId(level);
                var key = new io.github.md5sha256.realty.api.SignCache.RegionKey(parentId.toLowerCase(java.util.Locale.ROOT), world);
                writes.submit(key, () -> {
                    if (backend == realty.backend()) backend.updateSubregionLandlords(children, world, newLandlord);
                    return true;
                }, (ignored, error) -> {
                    if (error != null) realty.logger().log(java.util.logging.Level.WARNING,
                            "Could not update subregion landlords for '" + parentId + "'", error);
                });
            }
        } catch (Throwable failure) {
            realty.logger().log(java.util.logging.Level.WARNING,
                    "Could not update subregion landlords for '" + parentId + "'", failure);
        }
    }
}

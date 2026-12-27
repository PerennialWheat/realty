package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.Realty;
import io.github.md5sha256.realty.api.Party;
import io.github.md5sha256.realty.api.RealtyBackend;
import io.github.md5sha256.realty.api.RegionState;
import io.github.md5sha256.realty.api.SignCache.RegionKey;
import net.minecraft.server.level.ServerLevel;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One queue per server, shared across aliases, command tree reloads and sweeps. */
public final class RegionWork {
    private final Realty realty;
    final OrderedDbWork<RegionKey> writes;

    public RegionWork(Realty realty) {
        this.realty = realty;
        writes = new OrderedDbWork<>(realty.executors().dbExec(), realty.mainThread());
    }

    <T> void submit(RegionOps.RegionRef ref, RealtyBackend backend, Supplier<T> mutation,
                    BiConsumer<T, Throwable> complete) {
        var key = new RegionKey(ref.id().toLowerCase(java.util.Locale.ROOT), ref.worldId());
        writes.submit(key, () -> {
            if (backend != realty.backend()) throw new IllegalStateException("Realty backend changed");
            return mutation.get();
        }, complete);
    }

    void mutate(RegionOps.RegionRef ref, RealtyBackend backend, Runnable mutation, Consumer<Throwable> failed) {
        submit(ref, backend, () -> {
            mutation.run();
            return null;
        }, (ignored, failure) -> {
            if (failure != null) failed.accept(failure);
        });
    }

    // Live sales, recovered sales and staff assignments must project the same party.
    void applyTitle(ServerLevel level, String id, RealtyBackend backend, @Nullable Party holder) {
        if (backend != realty.backend()) return;
        applyTitleOwners(level, id, holder);
        if (holder != null) updateChildLandlords(level, id, backend, holder);
    }

    private void applyTitleOwners(ServerLevel level, String id, @Nullable Party holder) {
        if (!RegionOps.worldGuardAvailable()) return;
        try {
            if (holder instanceof Party.Group group) {
                WorldGuardBridge.setOwners(level, id, Set.of(), Set.of(group.groupName()));
                WorldGuardBridge.setMembers(level, id, Set.of(), Set.of());
            } else {
                // Drop the previous domain immediately. Expand an account through the
                // normal off-thread access reader, never through its submitting player.
                RegionOps.syncOwner(level, id, holder instanceof Party.Personal person ? person.playerUuid() : null);
                if (holder instanceof Party.Account) realty.plotAccess().syncRegion(id, RegionOps.worldId(level));
            }
        } catch (Exception failure) {
            realty.logger().log(java.util.logging.Level.WARNING, "Could not apply title for " + id, failure);
        }
    }

    private void updateChildLandlords(ServerLevel level, String parentId, RealtyBackend backend, Party newLandlord) {
        if (!RegionOps.worldGuardAvailable()) {
            return;
        }
        try {
            List<String> children = WorldGuardBridge.childRegionIds(level, parentId);
            if (!children.isEmpty()) {
                UUID world = RegionOps.worldId(level);
                var key = new RegionKey(parentId.toLowerCase(java.util.Locale.ROOT), world);
                writes.submit(key, () -> {
                    if (backend != realty.backend()) return false;
                    backend.updateSubregionLandlords(children, world, newLandlord);
                    return true;
                }, (updated, error) -> {
                    if (error != null) realty.logger().log(java.util.logging.Level.WARNING,
                            "Could not update subregion landlords for '" + parentId + "'", error);
                    else if (updated && backend == realty.backend()) {
                        for (String child : children) clearVacantChild(level, child, world, backend);
                    }
                });
            }
        } catch (Throwable failure) {
            realty.logger().log(java.util.logging.Level.WARNING,
                    "Could not update subregion landlords for '" + parentId + "'", failure);
        }
    }

    private void clearVacantChild(ServerLevel level, String child, UUID world, RealtyBackend backend) {
        // Queue with the child's tenancy changes, not with the parent sale.
        var key = new RegionKey(child.toLowerCase(java.util.Locale.ROOT), world);
        writes.submit(key, () -> {
            if (backend != realty.backend()) return false;
            var stored = backend.getRegionWithState(child, world);
            if (stored == null || stored.state() != RegionState.FOR_LEASE) return false;
            realty.plotAccess().clear(backend, child, world);
            return true;
        }, (vacant, error) -> {
            if (error != null) realty.logger().log(java.util.logging.Level.WARNING,
                    "Could not check tenancy of " + child, error);
            else if (vacant && backend == realty.backend()) RegionOps.syncOwner(level, child, null);
        });
    }
}

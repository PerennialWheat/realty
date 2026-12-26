package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.Realty;
import io.github.md5sha256.realty.api.RealtyBackend;
import io.github.md5sha256.realty.api.SignCache;
import io.github.md5sha256.realty.api.SignCache.BlockPosition;
import io.github.md5sha256.realty.api.SignCache.SignCacheEntry;
import io.github.md5sha256.realty.neoforge.RegionProfileService.ResolvedSignProfile;
import io.github.md5sha256.realty.database.ChunkBounds;
import io.github.md5sha256.realty.database.Database;
import io.github.md5sha256.realty.database.SqlSessionWrapper;
import io.github.md5sha256.realty.database.entity.RealtySignEntity;
import io.github.md5sha256.realty.database.entity.RealtySignRegionEntity;
import io.github.md5sha256.realty.event.RealtyEvents;
import net.kyori.adventure.text.Component;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Realty signs on NeoForge: rows in {@code RealtySign} link a physical sign to a region; the sign's
 * front text is driven by the region's sign profile (profiles.yml) and refreshed when the region's
 * state changes or its chunk loads. Click interactions are handled by {@link RealtyListeners}.
 */
public final class SignService {

    private final Realty realty;
    private final ChunkSignBatcher chunks;
    private final OrderedDbWork<BlockPosition> writes;
    private volatile RegistryIndex index = new RegistryIndex();

    public void install(RegistryIndex next) {
        index = next;
    }

    RegistryIndex index() {
        return index;
    }

    private SignCache cache = new SignCache();

    public SignService(@NotNull Realty realty) {
        this.realty = realty;
        writes = new OrderedDbWork<>(realty.executors().dbExec(), realty.mainThread());
        this.chunks = new ChunkSignBatcher(realty.mainThread()::executeLater, this::readChunks);
        realty.events().on(RealtyEvents.RegionDeleted.class, event -> {
            var ref = event.region();
            if (ref != null) realty.mainThread().execute(() -> delete(ref.id(), ref.worldId()));
        });
        realty.events().on(RealtyEvents.ScheduledSubregionDeleted.class, event -> {
            if (event.worldId() != null) {
                realty.mainThread().execute(() -> delete(event.regionId(), event.worldId()));
            }
        });
    }

    enum Change { PLACED, ALREADY_REGISTERED, UNKNOWN_REGION, DENIED, REMOVED, MISSING, FAILED }

    void place(ServerLevel level, BlockPos pos, RegionOps.RegionRef ref, UUID player, boolean bypass,
               java.util.function.Consumer<Change> done) {
        var world = RegionOps.worldId(level);
        var backend = realty.backend();
        var actors = realty.actors();
        var inserted = new int[1];
        mutate(level, pos, db -> {
            if (!bypass) {
                var lease = backend.getLeaseholdContract(ref.id(), ref.worldId());
                if (lease == null || !actors.forContracts(player, false, null, lease).mayManage(lease.landlord())) {
                    return Change.DENIED;
                }
            }
            try (var session = db.openSession(true)) {
                var mapper = session.realtySignMapper();
                if (mapper.selectByPosition(world, pos.getX(), pos.getY(), pos.getZ()) != null) {
                    return Change.ALREADY_REGISTERED;
                }
                var region = session.realtyRegionMapper().selectByWorldGuardRegion(ref.id(), ref.worldId());
                if (region == null) return Change.UNKNOWN_REGION;
                inserted[0] = region.realtyRegionId();
                return mapper.insert(world, pos.getX(), pos.getY(), pos.getZ(), ref.id(), ref.worldId()) == 1
                        ? Change.PLACED : Change.UNKNOWN_REGION;
            }
        }, change -> {
            if (change == Change.PLACED) {
                index.signs.put(world, pos.getX(), pos.getY(), pos.getZ(), inserted[0], ref.id(), ref.worldId());
            }
            done.accept(change);
        });
    }

    void remove(ServerLevel level, BlockPos pos, boolean clear, java.util.function.Consumer<Change> done) {
        var world = RegionOps.worldId(level);
        if (!clear && index.signs.get(world, pos.getX(), pos.getY(), pos.getZ()) == null
                && cache.get(world, pos.getX(), pos.getY(), pos.getZ()) == null
                && !writes.busy(new BlockPosition(world, pos.getX(), pos.getY(), pos.getZ()))) {
            done.accept(Change.MISSING);
            return;
        }
        var original = level.getBlockEntity(pos);
        mutate(level, pos, db -> {
            try (var session = db.openSession(true)) {
                return session.realtySignMapper().deleteByPosition(world, pos.getX(), pos.getY(), pos.getZ()) > 0
                        ? Change.REMOVED : Change.MISSING;
            }
        }, result -> {
            if (clear && result == Change.REMOVED && level.isLoaded(pos) && level.getBlockEntity(pos) == original) {
                clearSign(level, pos);
            }
            done.accept(result);
        });
    }

    private void mutate(ServerLevel level, BlockPos pos, java.util.function.Function<Database, Change> action,
                        java.util.function.Consumer<Change> done) {
        var db = realty.database();
        var key = new BlockPosition(RegionOps.worldId(level), pos.getX(), pos.getY(), pos.getZ());
        writes.submit(key, () -> db != null && db == realty.database() ? action.apply(db) : Change.FAILED,
                (result, failure) -> {
                    if (failure != null) realty.logger().log(Level.WARNING, "Sign update failed at " + key, failure);
                    if (db != realty.database() || failure != null) {
                        done.accept(Change.FAILED);
                        return;
                    }
                    if (result == Change.PLACED || result == Change.REMOVED || result == Change.MISSING) {
                        invalidate(key.worldId(), key.x(), key.y(), key.z());
                    }
                    done.accept(result);
                });
    }

    public @NotNull List<RealtySignEntity> listSigns(@NotNull String regionId, @NotNull UUID regionWorldId) {
        try (SqlSessionWrapper session = realty.database().openSession(true)) {
            return session.realtySignMapper().selectByRegion(regionId, regionWorldId);
        }
    }

    /** A cold click waits for the existing chunk read without blocking the tick or exposing a linked sign. */
    boolean handleClick(UUID world, BlockPos pos, UUID player, java.util.function.Consumer<SignCacheEntry> linked) {
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        if (writes.busy(new BlockPosition(world, x, y, z))) return true;
        var hit = cache.get(world, x, y, z);
        if (hit != null) {
            linked.accept(hit);
            return true;
        }
        if (chunks.ready(world, x >> 4, z >> 4) || realty.database() == null) return false;
        if (index.signs.get(world, x, y, z) == null) return false;
        chunks.afterLoad(world, x >> 4, z >> 4, player, () -> {
            var sign = cache.get(world, x, y, z);
            if (sign != null) linked.accept(sign);
        });
        return true;
    }

    boolean matches(UUID world, BlockPos pos, SignCacheEntry sign) {
        return !writes.busy(new BlockPosition(world, pos.getX(), pos.getY(), pos.getZ()))
                && sign.equals(cache.get(world, pos.getX(), pos.getY(), pos.getZ()));
    }

    void rename(String oldId, String newId, UUID world) {
        index.rename(oldId, newId, world);
        cache.renameRegion(oldId, newId, world);
        chunks.retryPending();
    }

    private void delete(String id, UUID world) {
        index.remove(id, world);
        cache.removeRegion(id, world);
        chunks.retryPending();
    }

    private void invalidate(UUID world, int x, int y, int z) {
        index.signs.remove(world, x, y, z);
        cache.remove(world, x, y, z);
        var level = levelFor(world);
        if (level != null && level.hasChunk(x >> 4, z >> 4)) chunks.load(world, x >> 4, z >> 4);
    }

    void unload(UUID world, int x, int z) {
        chunks.invalidate(world, x, z);
        cache.evictChunk(world, x, z);
    }

    /** Discard in-flight reads when region identities or the database change. */
    public void reset() {
        chunks.reload();
        cache = new SignCache();
    }

    void updateRegionSigns(RealtyBackend.RegionWithState region) {
        var id = region.region().worldGuardRegionId();
        var positions = cache.getSignsByRegion(id, region.region().worldId());
        if (positions.isEmpty()) return;
        var profile = realty.regionProfiles().resolveSignProfile(id, region.state(), region.placeholders());
        if (profile == null) return;
        for (var pos : positions) {
            var level = levelFor(pos.worldId());
            if (level != null) applySign(level, new BlockPos(pos.x(), pos.y(), pos.z()), profile);
        }
    }

    private void applySign(ServerLevel level, BlockPos pos, ResolvedSignProfile profile) {
        if (!level.isLoaded(pos)) return;
        if (!(level.getBlockEntity(pos) instanceof SignBlockEntity sign)) {
            return;
        }
        SignText text = sign.getFrontText();
        boolean changed = false;
        for (int i = 0; i < 4; i++) {
            Component wanted = i < profile.lines().size() ? profile.lines().get(i) : Component.empty();
            net.minecraft.network.chat.Component vanilla = AdventureSupport.toVanilla(wanted);
            if (!text.getMessage(i, false).equals(vanilla)) {
                text = text.setMessage(i, vanilla);
                changed = true;
            }
        }
        if (changed) {
            sign.setText(text, true);
            sign.setChanged();
            level.sendBlockUpdated(pos, level.getBlockState(pos), level.getBlockState(pos), 3);
        }
    }

    public void clearSign(@NotNull ServerLevel level, @NotNull BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof SignBlockEntity sign)) {
            return;
        }
        SignText text = sign.getFrontText();
        boolean changed = false;
        for (int i = 0; i < 4; i++) {
            if (!text.getMessage(i, false).getString().isEmpty()) {
                text = text.setMessage(i, net.minecraft.network.chat.Component.empty());
                changed = true;
            }
        }
        if (changed) {
            sign.setText(text, true);
            sign.setChanged();
            level.sendBlockUpdated(pos, level.getBlockState(pos), level.getBlockState(pos), 3);
        }
    }

    void chunkLoaded(ServerLevel level, int x, int z) {
        chunks.load(RegionOps.worldId(level), x, z);
    }

    private void readChunks(UUID world, List<ChunkSignBatcher.Ticket> tickets) {
        var backend = realty.backend();
        var database = realty.database();
        if (backend == null || database == null) {
            chunks.failed(world, tickets);
            return;
        }
        realty.executors().dbExec().execute(() -> {
            try {
                var signs = new ArrayList<RealtySignRegionEntity>();
                try (var session = database.openSession(true)) {
                    ChunkSignBatcher.forEachQuery(tickets,
                            bounds -> signs.addAll(session.realtySignMapper().selectByChunks(world, bounds)));
                }
                var profiles = new HashMap<Integer, Optional<ResolvedSignProfile>>();
                for (var sign : signs) {
                    profiles.computeIfAbsent(sign.realtyRegionId(), ignored -> {
                        var state = backend.getRegionWithState(sign.worldGuardRegionId(), sign.regionWorldId());
                        if (state == null || state.region().realtyRegionId() != sign.realtyRegionId()) {
                            return Optional.empty();
                        }
                        return Optional.ofNullable(realty.regionProfiles().resolveSignProfile(
                                sign.worldGuardRegionId(), state.state(), state.placeholders()));
                    });
                }
                realty.mainThread().execute(() -> {
                    if (database != realty.database() || backend != realty.backend()) {
                        chunks.failed(world, tickets);
                        return;
                    }
                    applyLoaded(world, tickets, signs, profiles);
                });
            } catch (RuntimeException failure) {
                realty.mainThread().execute(() -> chunks.failed(world, tickets));
                realty.logger().log(Level.WARNING, "Could not load Realty signs", failure);
            }
        });
    }

    private void applyLoaded(UUID world, List<ChunkSignBatcher.Ticket> tickets,
                             List<RealtySignRegionEntity> signs, Map<Integer, Optional<ResolvedSignProfile>> profiles) {
        var level = levelFor(world);
        if (level == null) {
            chunks.failed(world, tickets);
            return;
        }
        var accepted = new HashSet<ChunkBounds>();
        for (var ticket : tickets) {
            if (!chunks.finish(world, ticket)) continue;
            var bounds = ticket.bounds();
            cache.evictChunk(world, bounds.minX() >> 4, bounds.minZ() >> 4);
            if (!signs.isEmpty()) accepted.add(bounds);
        }
        for (var sign : signs) {
            int x = sign.blockX(), y = sign.blockY(), z = sign.blockZ();
            if (!accepted.contains(ChunkBounds.ofChunk(x >> 4, z >> 4))) continue;
            var pos = new BlockPos(x, y, z);
            if (!level.isLoaded(pos) || !(level.getBlockEntity(pos) instanceof SignBlockEntity)) continue;
            index.signs.put(world, x, y, z, sign.realtyRegionId(), sign.worldGuardRegionId(), sign.regionWorldId());
            cache.put(world, x, y, z, sign.realtyRegionId(), sign.worldGuardRegionId(), sign.regionWorldId());
            profiles.get(sign.realtyRegionId()).ifPresent(profile -> applySign(level, pos, profile));
        }
    }

    private @Nullable ServerLevel levelFor(@NotNull UUID worldId) {
        return realty.currentServer() == null ? null : RegionOps.levelForWorldId(realty.currentServer(), worldId);
    }
}

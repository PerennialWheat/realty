package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.Realty;
import io.github.md5sha256.realty.api.RealtyBackend;
import io.github.md5sha256.realty.api.SignCache;
import io.github.md5sha256.realty.api.SignCache.SignCacheEntry;
import io.github.md5sha256.realty.neoforge.RegionProfileService.ResolvedSignProfile;
import io.github.md5sha256.realty.database.ChunkBounds;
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
    private SignCache cache = new SignCache();

    public SignService(@NotNull Realty realty) {
        this.realty = realty;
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

    /** Inserts a sign row for a registered region and applies its profile text. Main thread. */
    public boolean placeSign(@NotNull String regionId, @NotNull UUID regionWorldId, @NotNull ServerLevel signLevel,
                             int x, int y, int z) {
        RealtyBackend backend = realty.backend();
        if (backend == null) {
            return false;
        }
        UUID signWorldId = RegionOps.worldId(signLevel);
        try (SqlSessionWrapper session = realty.database().openSession(true)) {
            var region = session.realtyRegionMapper().selectByWorldGuardRegion(regionId, regionWorldId);
            if (region == null) {
                return false;
            }
            session.realtySignMapper().insert(signWorldId, x, y, z, regionId, regionWorldId);
            cache.put(signWorldId, x, y, z, region.realtyRegionId(), regionId, regionWorldId);
        } catch (RuntimeException failure) {
            realty.logger().log(Level.WARNING, "Could not register Realty sign at " + x + "," + y + "," + z, failure);
            return false;
        }
        chunks.load(signWorldId, x >> 4, z >> 4);
        return true;
    }

    public boolean removeSign(@NotNull UUID signWorldId, int x, int y, int z) {
        try (SqlSessionWrapper session = realty.database().openSession(true)) {
            int deleted = session.realtySignMapper().deleteByPosition(signWorldId, x, y, z);
            if (deleted > 0) {
                realty.mainThread().execute(() -> {
                    removed(signWorldId, x, y, z);
                    ServerLevel level = levelFor(signWorldId);
                    if (level != null && level.isLoaded(new BlockPos(x, y, z))) {
                        clearSign(level, new BlockPos(x, y, z));
                    }
                });
                return true;
            }
            return false;
        } catch (RuntimeException failure) {
            realty.logger().log(Level.WARNING, "Could not remove Realty sign at " + x + "," + y + "," + z, failure);
            return false;
        }
    }

    public @NotNull List<RealtySignEntity> listSigns(@NotNull String regionId, @NotNull UUID regionWorldId) {
        try (SqlSessionWrapper session = realty.database().openSession(true)) {
            return session.realtySignMapper().selectByRegion(regionId, regionWorldId);
        } catch (RuntimeException failure) {
            realty.logger().log(Level.WARNING, "Could not list Realty signs for " + regionId, failure);
            return List.of();
        }
    }

    /** Looks up the region linked to a sign position, or null when it is not a Realty sign. */
    public @Nullable RealtySignEntity signAt(@NotNull UUID worldId, int x, int y, int z) {
        try (SqlSessionWrapper session = realty.database().openSession(true)) {
            return session.realtySignMapper().selectByPosition(worldId, x, y, z);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    /** Synchronous cancellation uses the loaded-chunk index. Only a cold or failed load needs SQL. */
    @Nullable SignCacheEntry signRegionAt(UUID worldId, int x, int y, int z) {
        var hit = cache.get(worldId, x, y, z);
        if (hit != null || chunks.ready(worldId, x >> 4, z >> 4)) return hit;
        chunks.load(worldId, x >> 4, z >> 4);
        try (SqlSessionWrapper session = realty.database().openSession(true)) {
            var sign = session.realtySignMapper().selectByPosition(worldId, x, y, z);
            if (sign == null) return null;
            var region = session.realtyRegionMapper().selectById(sign.realtyRegionId());
            if (region == null) return null;
            cache.put(worldId, x, y, z, sign.realtyRegionId(), region.worldGuardRegionId(), region.worldId());
            return cache.get(worldId, x, y, z);
        } catch (RuntimeException failure) {
            realty.logger().log(Level.WARNING, "Could not look up Realty sign", failure);
            return null;
        }
    }

    boolean matches(UUID world, BlockPos pos, SignCacheEntry sign) {
        return sign.equals(cache.get(world, pos.getX(), pos.getY(), pos.getZ()));
    }

    void rename(String oldId, String newId, UUID world) {
        cache.renameRegion(oldId, newId, world);
        chunks.retryPending();
    }

    private void delete(String id, UUID world) {
        cache.removeRegion(id, world);
        chunks.retryPending();
    }

    void removed(UUID world, int x, int y, int z) {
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
            cache.put(world, x, y, z, sign.realtyRegionId(), sign.worldGuardRegionId(), sign.regionWorldId());
            profiles.get(sign.realtyRegionId()).ifPresent(profile -> applySign(level, pos, profile));
        }
    }

    private @Nullable ServerLevel levelFor(@NotNull UUID worldId) {
        return realty.currentServer() == null ? null : RegionOps.levelForWorldId(realty.currentServer(), worldId);
    }
}

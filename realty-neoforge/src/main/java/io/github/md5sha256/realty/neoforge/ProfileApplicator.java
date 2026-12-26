package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.Realty;
import io.github.md5sha256.realty.api.RealtyBackend;
import io.github.md5sha256.realty.api.RegionState;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Applies the flag/priority profiles from profiles.yml to realty regions and refreshes their signs
 * when a region's state changes, on startup/reload and after every lifecycle action.
 */
public final class ProfileApplicator {

    private final Realty realty;

    public ProfileApplicator(@NotNull Realty realty) {
        this.realty = realty;
    }

    /** Applies profiles to every registered region, in small batches on the server thread. */
    public void applyAll() {
        RealtyBackend backend = realty.backend();
        if (backend == null) {
            return;
        }
        // Upstream applyAll always clears each region's flags and priority before applying profiles,
        // so removing every profile from profiles.yml clears what the previous configuration set.
        realty.executors().dbExec().execute(() -> {
            List<RealtyBackend.RegionWithState> regions;
            try {
                regions = backend.getAllRegionsWithState();
            } catch (RuntimeException failure) {
                realty.logger().log(Level.WARNING, "Could not list regions for profile application", failure);
                return;
            }
            for (RealtyBackend.RegionWithState region : regions) {
                UUID worldId = region.region().worldId();
                String regionId = region.region().worldGuardRegionId();
                realty.mainThread().execute(() -> {
                    if (realty.backend() != backend) return;
                    applyFlags(regionId, worldId, region.state(), region.placeholders(), true);
                    realty.signs().updateRegionSigns(region);
                });
            }
        });
    }

    /** Re-applies flags and signs for one region after its state or placeholders changed. */
    public void redrawRegion(@NotNull String regionId, @NotNull UUID worldId) {
        RealtyBackend backend = realty.backend();
        if (backend == null) {
            return;
        }
        realty.executors().dbExec().execute(() -> {
            var region = backend.getRegionWithState(regionId, worldId);
            if (region == null) return;
            realty.mainThread().execute(() -> {
                if (realty.backend() != backend) return;
                applyFlags(regionId, worldId, region.state(), region.placeholders(), false);
                realty.signs().updateRegionSigns(region);
            });
        });
    }

    /** Applies flags/priority now; must run on the server thread. */
    public void applyFlags(@NotNull String regionId, @NotNull UUID worldId, @NotNull RegionState state,
                           @NotNull Map<String, String> placeholders) {
        applyFlags(regionId, worldId, state, placeholders, false);
    }

    /**
     * Applies flags now; must run on the server thread. {@code clearPriority} resets the region's
     * priority to 0 when no profile names one (as the full apply on startup/reload does); a state
     * change only sets priority when a profile names it, matching upstream applyFlags.
     */
    public void applyFlags(@NotNull String regionId, @NotNull UUID worldId, @NotNull RegionState state,
                           @NotNull Map<String, String> placeholders, boolean clearPriority) {
        if (!RegionOps.worldGuardAvailable()) {
            return;
        }
        ServerLevel level = realty.currentServer() == null ? null
                : RegionOps.levelForWorldId(realty.currentServer(), worldId);
        if (level == null) {
            return;
        }
        RegionProfileService.ResolvedFlags resolved = realty.regionProfiles().resolveFlags(regionId, state, placeholders);
        Integer priority = resolved.priority() != null ? resolved.priority() : (clearPriority ? 0 : null);
        try {
            WorldGuardBridge.applyFlags(level, regionId, priority, resolved.flags(), realty.logger());
        } catch (Throwable failure) {
            realty.logger().log(Level.WARNING, "Could not apply WorldGuard flags to region '" + regionId + "'", failure);
        }
    }
}

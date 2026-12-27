package io.github.md5sha256.realty.neoforge;

import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.neoforge.NeoForgeAdapter;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Reads a player's WorldEdit selection. Only loaded when the WorldEdit mod is present.
 */
public final class WorldEditBridge {

    private static final Logger LOG = Logger.getLogger("Realty");

    private WorldEditBridge() {
    }

    /** The player's full WorldEdit selection (cuboid or polygon), or null when none is defined. */
    public static com.sk89q.worldedit.regions.@Nullable Region region(ServerPlayer player) {
        try {
            LocalSession session = WorldEdit.getInstance().getSessionManager()
                    .get(NeoForgeAdapter.adaptPlayer(player));
            com.sk89q.worldedit.world.World world = NeoForgeAdapter.adapt(player.serverLevel());
            if (!session.isSelectionDefined(world)) {
                return null;
            }
            return session.getSelection(world);
        } catch (Throwable failure) {
            LOG.log(Level.FINE, "Could not read WorldEdit selection", failure);
            return null;
        }
    }
}

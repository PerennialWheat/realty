package io.github.md5sha256.realty.event;

import io.github.md5sha256.realty.api.Party;
import io.github.md5sha256.realty.neoforge.RegionOps;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.ICancellableEvent;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** Main-thread command preflight on the NeoForge game bus. Cancellation prevents the mutation. */
public final class RegionActionEvent extends Event implements ICancellableEvent {
    public enum Action { CREATE, REGISTER, DELETE, BUY, RENT, UNRENT, EXTEND }

    private final Action action;
    private final RegionOps.RegionRef region;
    private final @Nullable UUID actor;
    private final @Nullable Party buyer;

    public RegionActionEvent(Action action, RegionOps.RegionRef region, @Nullable UUID actor, @Nullable Party buyer) {
        this.action = action;
        this.region = region;
        this.actor = actor;
        this.buyer = buyer;
    }

    public Action action() { return action; }
    public RegionOps.RegionRef region() { return region; }
    /** Null for console actions. */
    public @Nullable UUID actor() { return actor; }
    /** The resolved paying party for BUY. */
    public @Nullable Party buyer() { return buyer; }
}

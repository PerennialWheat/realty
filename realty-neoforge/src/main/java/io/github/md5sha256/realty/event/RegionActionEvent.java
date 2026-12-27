package io.github.md5sha256.realty.event;

import io.github.md5sha256.realty.api.FeeSide;
import io.github.md5sha256.realty.api.Party;
import io.github.md5sha256.realty.neoforge.WorldGuardBridge;
import io.github.md5sha256.realty.neoforge.RegionOps;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.ICancellableEvent;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** Main-thread command preflight on the NeoForge game bus. Cancellation prevents the mutation. */
public final class RegionActionEvent extends Event implements ICancellableEvent {
    public enum Action {
        CREATE, REGISTER, DELETE, BUY, RENT, UNRENT, EXTEND,
        TITLE_TRANSFER, PRICE_SET, LEASE_MODIFY_PROPOSE, LEASE_TERMINATE, RENAME, REDEFINE,
        OFFER_PLACE, OFFER_ACCEPT, AUCTION_CREATE, AUCTION_BID, AGENT_INVITE, FEE_CHANGE, LEVY_CHANGE
    }

    /** Proposed terms, before any backend or world mutation. */
    public sealed interface Proposal {
        default Action action() {
            return switch (this) {
                case Transfer ignored -> Action.TITLE_TRANSFER;
                case Price ignored -> Action.PRICE_SET;
                case Modification ignored -> Action.LEASE_MODIFY_PROPOSE;
                case Termination ignored -> Action.LEASE_TERMINATE;
                case Rename ignored -> Action.RENAME;
                case Redefine ignored -> Action.REDEFINE;
                case Offer ignored -> Action.OFFER_PLACE;
                case Accept ignored -> Action.OFFER_ACCEPT;
                case Auction ignored -> Action.AUCTION_CREATE;
                case Bid ignored -> Action.AUCTION_BID;
                case Invite ignored -> Action.AGENT_INVITE;
                case Fee ignored -> Action.FEE_CHANGE;
                case Levy ignored -> Action.LEVY_CHANGE;
            };
        }
    }

    public record Transfer(Party holder) implements Proposal {}
    public record Price(double amount) implements Proposal {}
    public record Modification(@Nullable Double price, @Nullable Long durationSeconds,
                               @Nullable Integer maxExtensions) implements Proposal {}
    public record Termination(boolean immediate) implements Proposal {}
    public record Rename(String name) implements Proposal {}
    public record Redefine(WorldGuardBridge.RegionBounds bounds) implements Proposal {}
    public record Offer(Party offerer, double price) implements Proposal {}
    public record Accept(Party offerer) implements Proposal {}
    public record Auction(double minimum, double step, long bidSeconds, long paymentSeconds) implements Proposal {}
    public record Bid(Party bidder, double amount) implements Proposal {}
    public record Invite(UUID invitee) implements Proposal {}
    public record Fee(FeeSide side, double percent, boolean authority) implements Proposal {}
    public record Levy(@Nullable String name, boolean all) implements Proposal {}

    private final @Nullable Proposal proposal;

    private final Action action;
    private final RegionOps.RegionRef region;
    private final @Nullable UUID actor;
    private final @Nullable Party buyer;

    public RegionActionEvent(Action action, RegionOps.RegionRef region, @Nullable UUID actor, @Nullable Party buyer) {
        this(action, region, actor, buyer, null);
    }

    public RegionActionEvent(RegionOps.RegionRef region, @Nullable UUID actor, Proposal proposal) {
        this(proposal.action(), region, actor, null, proposal);
    }

    private RegionActionEvent(Action action, RegionOps.RegionRef region, @Nullable UUID actor,
                              @Nullable Party buyer, @Nullable Proposal proposal) {
        this.proposal = proposal;
        this.action = action;
        this.region = region;
        this.actor = actor;
        this.buyer = buyer;
    }

    public @Nullable Proposal proposal() { return proposal; }
    public Action action() { return action; }
    public RegionOps.RegionRef region() { return region; }
    /** Null for console actions. */
    public @Nullable UUID actor() { return actor; }
    /** The resolved paying party for BUY. */
    public @Nullable Party buyer() { return buyer; }
}

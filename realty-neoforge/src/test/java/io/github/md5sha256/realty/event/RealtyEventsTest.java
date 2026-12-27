package io.github.md5sha256.realty.event;

import io.github.md5sha256.realty.api.Party;
import net.neoforged.bus.api.BusBuilder;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RealtyEventsTest {
    @Test
    void upstreamCancellableFamiliesHaveAnAction() throws Exception {
        var directory = Path.of("../realty-paper-api/src/main/java/io/github/md5sha256/realty/api/event");
        var upstream = new HashSet<String>();
        try (var files = Files.list(directory)) {
            for (var file : files.filter(f -> f.toString().endsWith("Event.java")).toList()) {
                if (Files.readString(file).contains("implements Cancellable")) {
                    upstream.add(file.getFileName().toString().replace("Event.java", ""));
                }
            }
        }
        var mapped = new HashSet<String>();
        for (var action : RegionActionEvent.Action.values()) {
            mapped.add(switch (action) {
                case CREATE, REGISTER -> "RegionCreate";
                case DELETE -> "RegionDelete";
                case BUY -> "RegionBuy";
                case RENT -> "RegionRent";
                case UNRENT -> "RegionUnrent";
                case EXTEND -> "LeaseExtend";
                case TITLE_TRANSFER -> "TitleTransfer";
                case PRICE_SET -> "PriceSet";
                case LEASE_MODIFY_PROPOSE -> "LeaseModifyPropose";
                case LEASE_TERMINATE -> "LeaseTerminate";
                case RENAME -> "RegionRename";
                case REDEFINE -> "RegionRedefine";
                case OFFER_PLACE -> "OfferPlace";
                case OFFER_ACCEPT -> "OfferAccept";
                case AUCTION_CREATE -> "AuctionCreate";
                case AUCTION_BID -> "AuctionBid";
                case AGENT_INVITE -> "AgentInvite";
                case FEE_CHANGE -> "FeeChange";
                case LEVY_CHANGE -> "LevyChange";
            });
        }
        assertEquals(upstream, mapped);
    }

    @Test
    void listenersCanVetoTheResolvedBidWithoutChangingBuyEvents() {
        var bus = BusBuilder.builder().build();
        UUID actor = UUID.randomUUID();
        var payer = Party.personal(actor);
        bus.addListener(RegionActionEvent.class, event -> {
            if (event.proposal() instanceof RegionActionEvent.Bid bid
                    && payer.equals(bid.bidder()) && bid.amount() > 50) event.setCanceled(true);
        });

        var bid = new RegionActionEvent(null, actor, new RegionActionEvent.Bid(payer, 51));
        assertTrue(bus.post(bid).isCanceled());
        assertEquals(RegionActionEvent.Action.AUCTION_BID, bid.action());
        assertEquals(actor, bid.actor());
        assertNull(bid.buyer());
        assertFalse(bus.post(new RegionActionEvent(null, actor, new RegionActionEvent.Bid(payer, 50))).isCanceled());
        var buy = new RegionActionEvent(RegionActionEvent.Action.BUY, null, actor, payer);
        assertFalse(bus.post(buy).isCanceled());
        assertSame(payer, buy.buyer());
        assertNull(buy.proposal());
    }

    @Test
    void lifecycleEventsReachTheBusOnceEvenWithoutLocalSubscribers() {
        var bus = BusBuilder.builder().build();
        var observed = new ArrayList<Object>();
        bus.addListener(RealtyLifecycleEvent.class, event -> observed.add(event.payload()));
        var events = new RealtyEvents(bus::post);
        var first = new RealtyEvents.PriceChanged(null, 25);
        events.fire(first);
        events.on(RealtyEvents.PriceChanged.class, event -> observed.add("local"));
        var second = new RealtyEvents.PriceChanged(null, 30);
        events.fire(second);
        assertEquals(List.of(first, "local", second), observed);
    }

    @Test
    void aBrokenObserverCannotFailTheCompletedAction() {
        var events = new RealtyEvents(event -> { throw new IllegalStateException("observer"); });
        assertDoesNotThrow(() -> events.fire(new RealtyEvents.PriceChanged(null, 25)));
    }
}

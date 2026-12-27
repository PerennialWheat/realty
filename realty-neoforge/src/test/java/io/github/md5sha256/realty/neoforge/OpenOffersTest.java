package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.api.AccountKind;
import io.github.md5sha256.realty.api.Party;
import io.github.md5sha256.realty.localisation.MessageKeys;
import io.github.md5sha256.realty.party.PartyName;
import io.github.md5sha256.realty.party.PartyRefusal;
import io.github.md5sha256.realty.party.PartyResolver.Resolution;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class OpenOffersTest {
    private final Party main = Party.account(7, AccountKind.BUSINESS);
    private final Party savings = Party.account(8, AccountKind.BUSINESS);
    private final Party player = Party.personal(UUID.randomUUID());

    private Resolution find(String typed, Party... parties) {
        return OpenOffers.find((PartyName) PartyName.parse(typed), List.of(parties), p -> "Acme").orElseThrow();
    }

    @Test
    void requiresPrefixForNonPlayersAndDisambiguatesCollisions() {
        var group = Party.group("Acme", 7, AccountKind.BUSINESS);
        for (var party : List.of(main, group)) {
            assertEquals(MessageKeys.PARTY_OFFERER_NEEDS_PREFIX,
                    assertInstanceOf(PartyRefusal.class, find("Acme", party)).messageKey());
        }
        assertEquals(MessageKeys.PARTY_AMBIGUOUS_NAME,
                assertInstanceOf(PartyRefusal.class, find("Acme", player, main)).messageKey());
        assertEquals(player, assertInstanceOf(Resolution.Resolved.class, find("plr:Acme", player, main)).party());
    }

    @Test
    void selectsTheActualOfferingAccountAndNeverGuessesAmongAccounts() {
        assertEquals(savings, assertInstanceOf(Resolution.Resolved.class, find("bus:Acme", savings, savings)).party());
        var ambiguous = assertInstanceOf(PartyRefusal.class, find("bus:Acme", main, savings));
        assertEquals("bus:#7, bus:#8", ambiguous.placeholders().get("choices"));
        var selected = OpenOffers.find((PartyName) PartyName.parse("bus:#8"), List.of(main, savings),
                p -> fail("id selection should not resolve display names")).orElseThrow();
        assertEquals(savings, assertInstanceOf(Resolution.Resolved.class, selected).party());
        assertTrue(OpenOffers.find((PartyName) PartyName.parse("unknown"), List.of(main), p -> "Acme").isEmpty());
    }
}

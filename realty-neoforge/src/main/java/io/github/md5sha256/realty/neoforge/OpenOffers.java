package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.api.Party;
import io.github.md5sha256.realty.localisation.MessageKeys;
import io.github.md5sha256.realty.party.PartyName;
import io.github.md5sha256.realty.party.PartyPlaceholders;
import io.github.md5sha256.realty.party.PartyRefusal;
import io.github.md5sha256.realty.party.PartyResolver.Resolution;
import io.github.md5sha256.realty.party.PartyType;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Mirrors Paper OffererFinder. Only pass the offers visible to the current seller. */
final class OpenOffers {
    private OpenOffers() {}

    static Optional<Resolution> find(PartyName name, List<Party> offers, Function<Party, String> shown) {
        boolean byId = name instanceof PartyName.Id || name instanceof PartyName.TypedId;
        var matches = offers.stream().distinct()
                .filter(party -> name.fits(party, byId ? "" : shown.apply(party))).toList();
        if (matches.isEmpty()) return Optional.empty();
        boolean needsPrefix = name instanceof PartyName.Bare && matches.stream().noneMatch(Party.Personal.class::isInstance);
        if (!needsPrefix && matches.size() == 1) {
            return Optional.of(new Resolution.Resolved(matches.getFirst(), name));
        }
        String choices = matches.stream().map(party -> typed(party, shown)).collect(Collectors.joining(", "));
        return Optional.of(new PartyRefusal(needsPrefix ? MessageKeys.PARTY_OFFERER_NEEDS_PREFIX
                : MessageKeys.PARTY_AMBIGUOUS_NAME, name.shown(), Map.of(PartyPlaceholders.CHOICES, choices)));
    }

    static String typed(Party party, Function<Party, String> shown) {
        return switch (party) {
            case Party.Personal player -> PartyType.PLAYER.typed(shown.apply(player));
            case Party.Account account -> PartyType.of(account.kind()).typedId(account.accountId());
            case Party.Group group -> PartyType.GROUP.typed(group.groupName());
        };
    }
}

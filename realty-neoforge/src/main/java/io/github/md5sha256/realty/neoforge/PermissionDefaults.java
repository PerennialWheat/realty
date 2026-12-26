package io.github.md5sha256.realty.neoforge;

import java.util.Set;

/** Paper command defaults with explicit LuckPerms decisions taking precedence. */
final class PermissionDefaults {
    // Keep in sync with realty-paper/src/main/resources/paper-plugin.yml.
    static final Set<String> DEFAULT_TRUE = Set.of(
            "realty.command.agent.invite.accept",
            "realty.command.agent.invite.reject",
            "realty.command.help",
            "realty.command.history",
            "realty.command.info",
            "realty.command.list",
            "realty.command.offer.send",
            "realty.command.offer.inbox",
            "realty.command.offer.outbox",
            "realty.command.offer.pay",
            "realty.command.offer.withdraw",
            "realty.command.offer.reject",
            "realty.command.offer.toggle",
            "realty.command.fee.set",
            "realty.command.fee.remove",
            "realty.command.fee.list",
            "realty.command.fee.approve",
            "realty.command.fee.reject",
            "realty.command.levy.set",
            "realty.command.levy.clear",
            "realty.command.levy.list",
            "realty.command.auction.info",
            "realty.command.auction.bid",
            "realty.command.buy",
            "realty.command.auction.paybid",
            "realty.command.extend",
            "realty.command.rent",
            "realty.command.unrent",
            "realty.command.set.price",
            "realty.command.set.duration",
            "realty.command.set.maxextensions",
            "realty.command.unset.price",
            "realty.command.search",
            "realty.command.tag.add",
            "realty.command.tag.remove",
            "realty.command.tag.list",
            "realty.command.modify.accept",
            "realty.command.modify.reject",
            "realty.command.modify.withdraw",
            "realty.command.modify.inbox",
            "realty.command.modify.outbox",
            "realty.command.terminate");

    private PermissionDefaults() {
    }

    static boolean allowed(String node, Boolean explicit, boolean operator, boolean player) {
        return explicit != null ? explicit : operator || (player && DEFAULT_TRUE.contains(node));
    }
}

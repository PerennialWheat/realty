package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.Realty;
import io.github.md5sha256.realty.localisation.MessageKeys;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.context.ContextManager;
import net.luckperms.api.model.user.User;
import net.luckperms.api.query.QueryOptions;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.util.Locale;
import java.util.UUID;

/**
 * Permission checks matching Paper's command nodes: operators (permission level 2+) pass by default.
 * Other players need the LuckPerms node (realty.command.*,
 * realty.bypass.*, realty.tag.*). Unregistered nodes default to OP, as they do on Paper.
 */
public final class Permissions {

    // Keep in sync with realty-paper/src/main/resources/paper-plugin.yml.
    private static final java.util.Set<String> DEFAULT_TRUE = java.util.Set.of(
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

    private static volatile LuckPerms luckPerms;

    private Permissions() {
    }

    public static boolean isAdmin(CommandSourceStack source) {
        return has(source, "realty.admin");
    }

    /** An explicit player permission overrides the vanilla operator default. */
    public static boolean has(CommandSourceStack source, String node) {
        ServerPlayer player = source.getPlayer();
        Boolean explicit = player == null ? null : luckPermsValue(player.getUUID(), node);
        return explicit != null ? explicit : source.hasPermission(2)
                || (player != null && DEFAULT_TRUE.contains(node));
    }

    /** A tag permission with its configured default (OP, TRUE or FALSE). */
    public static boolean hasWithDefault(CommandSourceStack source, String node,
                                         io.github.md5sha256.realty.settings.TagPermission.PermissionDefault fallback) {
        ServerPlayer player = source.getPlayer();
        if (player == null) return source.hasPermission(2);
        Boolean explicit = luckPermsValue(player.getUUID(), node);
        if (explicit != null) return explicit;
        return switch (fallback) {
            case TRUE -> true;
            case FALSE -> false;
            case OP -> source.hasPermission(2);
        };
    }

    /** For command nodes with default OP: true for operators/console, else the LuckPerms value. */
    public static boolean node(CommandSourceStack source, String node) {
        return has(source, node);
    }

    /** Sends a failure and returns false when the source does not hold the node. */
    public static boolean require(CommandSourceStack source, String node, String what) {
        if (has(source, node)) {
            return true;
        }
        fail(source, MessageKeys.COMMON_NO_PERMISSION_ACTION, what);
        return false;
    }

    public static boolean requireAdmin(CommandSourceStack source, String what) {
        if (isAdmin(source)) {
            return true;
        }
        fail(source, MessageKeys.COMMON_NEED_OPERATOR, what);
        return false;
    }

    private static void fail(CommandSourceStack source, String key, String action) {
        Realty realty = Realty.instance();
        if (realty != null) {
            source.sendFailure(AdventureSupport.toVanilla(realty.messages().messageFor(key,
                    Placeholder.unparsed("action", action))));
            return;
        }
        String text = MessageKeys.COMMON_NEED_OPERATOR.equals(key)
                ? "You need operator permission to " + action + "."
                : "You do not have permission to " + action + ".";
        source.sendFailure(net.minecraft.network.chat.Component.literal(text));
    }

    public static boolean luckPermsHas(UUID uuid, String permission) {
        Boolean value = luckPermsValue(uuid, permission);
        return value != null && value;
    }

    /** The explicit LuckPerms value for the node, or null when LuckPerms is unavailable. */
    public static Boolean luckPermsValue(UUID uuid, String permission) {
        LuckPerms lp = luckPerms();
        if (lp == null || uuid == null || permission == null || permission.isBlank()) {
            return null;
        }
        try {
            User user = lp.getUserManager().getUser(uuid);
            if (user == null) {
                return null;
            }
            QueryOptions options = user.getQueryOptions();
            ServerPlayer player = onlinePlayer(uuid);
            ContextManager contextManager = lp.getContextManager();
            if (player != null && contextManager != null) {
                QueryOptions contextual = contextManager.getQueryOptions(player);
                if (contextual != null) {
                    options = contextual;
                }
            }
            var result = user.getCachedData().getPermissionData(options)
                    .checkPermission(permission.toLowerCase(Locale.ROOT));
            return result == net.luckperms.api.util.Tristate.UNDEFINED ? null : result.asBoolean();
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }

    private static LuckPerms luckPerms() {
        LuckPerms current = luckPerms;
        if (current != null) {
            return current;
        }
        synchronized (Permissions.class) {
            if (luckPerms == null) {
                try {
                    if (ModList.get() != null && ModList.get().isLoaded("luckperms")) {
                        luckPerms = LuckPermsProvider.get();
                    }
                } catch (RuntimeException | LinkageError notReady) {
                    return null;
                }
            }
            return luckPerms;
        }
    }

    private static ServerPlayer onlinePlayer(UUID uuid) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        return server == null ? null : server.getPlayerList().getPlayer(uuid);
    }
}

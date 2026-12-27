package io.github.md5sha256.realty.neoforge;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.extension.platform.Capability;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.neoforge.NeoForgeAdapter;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.regions.Region;
import com.sk89q.worldguard.protection.managers.RegionManager;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import io.github.md5sha256.realty.event.RegionActionEvent;
import io.github.md5sha256.realty.Realty;
import io.github.md5sha256.realty.api.ActorContext;
import io.github.md5sha256.realty.api.LeaseholdRoles;
import io.github.md5sha256.realty.api.Party;
import io.github.md5sha256.realty.api.RealtyBackend;
import io.github.md5sha256.realty.command.util.SubregionSelectionValidator;
import io.github.md5sha256.realty.database.SqlSessionWrapper;
import io.github.md5sha256.realty.database.entity.FreeholdContractEntity;
import io.github.md5sha256.realty.database.entity.LeaseholdContractEntity;
import io.github.md5sha256.realty.database.entity.RealtySignEntity;
import io.github.md5sha256.realty.event.RealtyEvents;
import io.github.md5sha256.realty.localisation.MessageKeys;
import io.github.md5sha256.realty.schematic.CaptureEncoding;
import io.github.md5sha256.realty.schematic.Occlusion;
import io.github.md5sha256.realty.schematic.TickSlicedCopy;
import io.github.md5sha256.realty.settings.ConfigRegionTag;
import io.github.md5sha256.realty.settings.Settings;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * World-facing feature groups attached to {@code /realty}: tags, cleanup, signs, schematics and
 * subregions (wand selection, creation, scheduled deletion, redefinition).
 */
final class RealtyWorldCommands {

    private final Realty realty;
    private final RealtyCommandSupport sup;
    private final OrderedDbWork<String> tagWrites;

    RealtyWorldCommands(@NotNull Realty realty, @NotNull RealtyCommandSupport sup) {
        this.realty = realty;
        this.sup = sup;
        this.tagWrites = new OrderedDbWork<>(realty.executors().dbExec(), realty.mainThread());
    }

    void attach(LiteralArgumentBuilder<CommandSourceStack> root) {
        root.then(tagNode());
        root.then(Commands.literal("cleanup")
                .then(Commands.literal("tags").executes(this::cleanupTags)));
        root.then(signNode());
        root.then(Commands.literal("schematic")
                .then(Commands.literal("capture")
                        .executes(ctx -> schematicCapture(ctx, ""))
                        .then(RealtyCommandSupport.greedyArg("args")
                                .executes(ctx -> schematicCapture(ctx, RealtyCommandSupport.s(ctx, "args"))))));
        root.then(subregionNode());
    }

    // =============================================================================================
    // tags
    // =============================================================================================

    private LiteralArgumentBuilder<CommandSourceStack> tagNode() {
        return Commands.literal("tag")
                .then(Commands.literal("add")
                        .then(Commands.argument("tag", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .executes(ctx -> tagAdd(ctx, RealtyCommandSupport.s(ctx, "tag"), ""))
                                .then(RealtyCommandSupport.greedyArg("args")
                                        .executes(ctx -> tagAdd(ctx, RealtyCommandSupport.s(ctx, "tag"),
                                                RealtyCommandSupport.s(ctx, "args"))))))
                .then(Commands.literal("remove")
                        .then(Commands.argument("tag", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .executes(ctx -> tagRemove(ctx, RealtyCommandSupport.s(ctx, "tag"), ""))
                                .then(RealtyCommandSupport.greedyArg("args")
                                        .executes(ctx -> tagRemove(ctx, RealtyCommandSupport.s(ctx, "tag"),
                                                RealtyCommandSupport.s(ctx, "args"))))))
                .then(Commands.literal("clear")
                        .executes(ctx -> tagClear(ctx, ""))
                        .then(RealtyCommandSupport.greedyArg("args")
                                .executes(ctx -> tagClear(ctx, RealtyCommandSupport.s(ctx, "args")))))
                .then(Commands.literal("list").executes(this::tagList));
    }

    private boolean tagAllowed(CommandSourceStack source, ConfigRegionTag tag) {
        if (tag.permission() == null) {
            return true;
        }
        return Permissions.hasWithDefault(source, tag.permission().node(), tag.permission().permissionDefault());
    }

    private @Nullable RegionOps.RegionRef tagRegion(CommandSourceStack source, @Nullable String regionArg) {
        return sup.resolveRegion(source, regionArg == null || regionArg.isBlank() ? null : regionArg, false);
    }

    // Global cleanup must stay ordered relative to add, remove and clear.
    private <T> void updateTags(CommandSourceStack source, String error,
                                java.util.function.Function<SqlSessionWrapper, T> update,
                                java.util.function.Consumer<T> reply) {
        var database = realty.database();
        tagWrites.submit("tags", () -> {
            if (database == null || database != realty.database()) throw new IllegalStateException("Database changed");
            try (var session = database.openSession(true)) {
                return update.apply(session);
            }
        }, (result, failure) -> {
            if (failure != null) sup.failError(source, error, failure);
            else if (database != realty.database()) sup.fail(source, MessageKeys.COMMON_BACKEND_UNAVAILABLE);
            else reply.accept(result);
        });
    }

    private int tagAdd(CommandContext<CommandSourceStack> ctx, String tagId, String rawArgs) {
        CommandSourceStack source = ctx.getSource();
        if (!Permissions.require(source, "realty.command.tag.add", "tag regions")) {
            return 0;
        }
        RealtyCommandSupport.Opts opts = RealtyCommandSupport.opts(rawArgs);
        RegionOps.RegionRef ref = tagRegion(source, opts.region());
        if (ref == null) {
            return 0;
        }
        ConfigRegionTag tag = realty.config().realtyTags().get(tagId);
        if (tag == null) {
            sup.fail(source, MessageKeys.TAG_UNKNOWN, Placeholder.unparsed("tag", tagId));
            return 0;
        }
        if (!tagAllowed(source, tag)) {
            sup.fail(source, MessageKeys.COMMON_NO_PERMISSION);
            return 0;
        }
        updateTags(source, MessageKeys.TAG_ERROR, session -> {
            if (session.realtyRegionMapper().selectByWorldGuardRegion(ref.id(), ref.worldId()) == null) {
                return MessageKeys.TAG_ADD_NOT_REGISTERED;
            }
            if (session.regionTagMapper().exists(tagId, ref.id(), ref.worldId())) {
                return MessageKeys.TAG_ADD_ALREADY_TAGGED;
            }
            return session.regionTagMapper().insert(tagId, ref.id(), ref.worldId()) > 0
                    ? MessageKeys.TAG_ADD_SUCCESS : MessageKeys.TAG_ADD_FAILED;
        }, key -> {
            if (MessageKeys.TAG_ADD_SUCCESS.equals(key)) {
                sup.info(source, key, Placeholder.unparsed("tag", tagId), Placeholder.unparsed("region", ref.id()));
                realty.profiles().redrawRegion(ref.id(), ref.worldId());
            } else {
                sup.fail(source, key, Placeholder.unparsed("tag", tagId), Placeholder.unparsed("region", ref.id()));
            }
        });
        return 1;
    }

    private int tagRemove(CommandContext<CommandSourceStack> ctx, String tagId, String rawArgs) {
        CommandSourceStack source = ctx.getSource();
        if (!Permissions.require(source, "realty.command.tag.remove", "untag regions")) {
            return 0;
        }
        RealtyCommandSupport.Opts opts = RealtyCommandSupport.opts(rawArgs);
        RegionOps.RegionRef ref = tagRegion(source, opts.region());
        if (ref == null) {
            return 0;
        }
        ConfigRegionTag tag = realty.config().realtyTags().get(tagId);
        if (tag == null) {
            sup.fail(source, MessageKeys.TAG_UNKNOWN, Placeholder.unparsed("tag", tagId));
            return 0;
        }
        if (!tagAllowed(source, tag)) {
            sup.fail(source, MessageKeys.COMMON_NO_PERMISSION);
            return 0;
        }
        updateTags(source, MessageKeys.TAG_ERROR,
                session -> session.regionTagMapper().deleteByTagAndRegion(tagId, ref.id(), ref.worldId()), deleted -> {
            if (deleted > 0) {
                sup.info(source, MessageKeys.TAG_REMOVE_SUCCESS,
                        Placeholder.unparsed("tag", tagId), Placeholder.unparsed("region", ref.id()));
                realty.profiles().redrawRegion(ref.id(), ref.worldId());
            } else {
                sup.fail(source, MessageKeys.TAG_REMOVE_NOT_FOUND,
                        Placeholder.unparsed("tag", tagId), Placeholder.unparsed("region", ref.id()));
            }
        });
        return 1;
    }

    private int tagClear(CommandContext<CommandSourceStack> ctx, String rawArgs) {
        CommandSourceStack source = ctx.getSource();
        if (!Permissions.require(source, "realty.command.tag.clear", "clear region tags")) {
            return 0;
        }
        RealtyCommandSupport.Opts opts = RealtyCommandSupport.opts(rawArgs);
        RegionOps.RegionRef ref = tagRegion(source, opts.region());
        if (ref == null) {
            return 0;
        }
        updateTags(source, MessageKeys.TAG_ERROR,
                session -> session.regionTagMapper().deleteByRegionId(ref.id(), ref.worldId()), deleted -> {
            if (deleted > 0) {
                sup.info(source, MessageKeys.TAG_CLEAR_SUCCESS,
                        Placeholder.unparsed("count", String.valueOf(deleted)),
                        Placeholder.unparsed("region", ref.id()));
                realty.profiles().redrawRegion(ref.id(), ref.worldId());
            } else {
                sup.fail(source, MessageKeys.TAG_CLEAR_NONE, Placeholder.unparsed("region", ref.id()));
            }
        });
        return 1;
    }

    private int tagList(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!Permissions.require(source, "realty.command.tag.list", "list tags")) {
            return 0;
        }
        List<ConfigRegionTag> permitted = realty.config().realtyTags().values().stream()
                .filter(tag -> tagAllowed(source, tag)).toList();
        if (permitted.isEmpty()) {
            sup.info(source, MessageKeys.TAG_LIST_NONE);
            return 1;
        }
        Component output = realty.messages().messageFor(MessageKeys.TAG_LIST_HEADER);
        for (ConfigRegionTag tag : permitted) {
            output = output.append(Component.newline()).append(realty.messages().messageFor(MessageKeys.TAG_LIST_ENTRY,
                    Placeholder.unparsed("tag", tag.tagId()),
                    Placeholder.component("display", tag.tagDisplayName())));
        }
        sup.info(source, output);
        return 1;
    }

    private int cleanupTags(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!Permissions.require(source, "realty.command.cleanup.tags", "clean up tags")) {
            return 0;
        }
        Set<String> configTagIds = Set.copyOf(realty.config().realtyTags().tagIds());
        updateTags(source, MessageKeys.CLEANUP_TAGS_ERROR,
                session -> configTagIds.isEmpty()
                        ? session.regionTagMapper().deleteAll()
                        : session.regionTagMapper().deleteByTagIdNotIn(configTagIds), deleted -> {
            if (deleted == 0) {
                sup.info(source, MessageKeys.CLEANUP_TAGS_NONE);
            } else {
                sup.info(source, MessageKeys.CLEANUP_TAGS_SUCCESS, Placeholder.unparsed("count", String.valueOf(deleted)));
            }
        });
        return 1;
    }

    // =============================================================================================
    // signs
    // =============================================================================================

    private LiteralArgumentBuilder<CommandSourceStack> signNode() {
        return Commands.literal("sign")
                .then(Commands.literal("place")
                        .then(Commands.argument("region", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .executes(ctx -> signPlace(ctx, RealtyCommandSupport.s(ctx, "region")))))
                .then(Commands.literal("remove").executes(this::signRemove))
                .then(Commands.literal("list")
                        .executes(ctx -> signList(ctx, null))
                        .then(Commands.argument("region", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .executes(ctx -> signList(ctx, RealtyCommandSupport.s(ctx, "region")))));
    }

    private int signPlace(CommandContext<CommandSourceStack> ctx, String regionArg) {
        CommandSourceStack source = ctx.getSource();
        if (!Permissions.require(source, "realty.command.sign.place", "place Realty signs")) {
            return 0;
        }
        ServerPlayer player = sup.player(source);
        if (player == null) {
            return 0;
        }
        RealtyBackend backend = sup.backend(source);
        if (backend == null) {
            return 0;
        }
        RegionOps.RegionRef ref = sup.resolveRegion(source, regionArg, true);
        if (ref == null) {
            return 0;
        }
        BlockPos target = targetBlock(player);
        if (target == null || !(player.serverLevel().getBlockEntity(target) instanceof SignBlockEntity)) {
            sup.fail(source, MessageKeys.SIGN_PLACE_NOT_A_SIGN);
            return 0;
        }
        if (!RegionOps.worldGuardAvailable() || !WorldGuardBridge.canBuildAt(player, target)) {
            sup.fail(source, MessageKeys.SIGN_PLACE_NO_BUILD_ACCESS);
            return 0;
        }
        boolean bypass = Permissions.has(source, "realty.command.sign.place.bypass");
        realty.signs().place(player.serverLevel(), target, ref, player.getUUID(), bypass, result -> {
            if (player.isRemoved()) return;
            var region = Placeholder.unparsed("region", ref.id());
            switch (result) {
                case PLACED -> sup.info(source, MessageKeys.SIGN_PLACE_SUCCESS, region);
                case ALREADY_REGISTERED -> sup.fail(source, MessageKeys.SIGN_PLACE_ALREADY_REGISTERED, region);
                case UNKNOWN_REGION -> sup.fail(source, MessageKeys.SIGN_PLACE_NOT_REGISTERED, region);
                case DENIED -> sup.fail(source, MessageKeys.SIGN_PLACE_NOT_LANDLORD, region);
                default -> sup.fail(source, MessageKeys.SIGN_PLACE_ERROR,
                        Placeholder.unparsed("error", "Sign registration failed."));
            }
        });
        return 1;
    }

    private int signRemove(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!Permissions.require(source, "realty.command.sign.remove", "remove Realty signs")) {
            return 0;
        }
        ServerPlayer player = sup.player(source);
        if (player == null) {
            return 0;
        }
        BlockPos target = targetBlock(player);
        if (target == null || !(player.serverLevel().getBlockEntity(target) instanceof SignBlockEntity)) {
            sup.fail(source, MessageKeys.SIGN_REMOVE_NOT_A_SIGN);
            return 0;
        }
        realty.signs().remove(player.serverLevel(), target, true, result -> {
            if (player.isRemoved()) return;
            switch (result) {
                case REMOVED -> sup.info(source, MessageKeys.SIGN_REMOVE_SUCCESS);
                case MISSING -> sup.fail(source, MessageKeys.SIGN_REMOVE_NOT_REGISTERED);
                default -> sup.fail(source, MessageKeys.SIGN_REMOVE_ERROR,
                        Placeholder.unparsed("error", "Sign row was not removed."));
            }
        });
        return 1;
    }

    private int signList(CommandContext<CommandSourceStack> ctx, @Nullable String regionArg) {
        CommandSourceStack source = ctx.getSource();
        if (!Permissions.require(source, "realty.command.sign.list", "list Realty signs")) {
            return 0;
        }
        ServerPlayer player = sup.player(source);
        if (player == null) {
            return 0;
        }
        RegionOps.RegionRef ref = sup.resolveRegion(source, regionArg, false);
        if (ref == null) {
            return 0;
        }
        var database = realty.database();
        sup.async(source, () -> realty.signs().listSigns(ref.id(), ref.worldId()), signs -> {
            if (database != realty.database() || player.isRemoved()) return;
            if (signs.isEmpty()) {
                sup.fail(source, MessageKeys.SIGN_LIST_NO_SIGNS, Placeholder.unparsed("region", ref.id()));
                return;
            }
            sup.info(source, MessageKeys.SIGN_LIST_HEADER, Placeholder.unparsed("region", ref.id()));
            for (RealtySignEntity sign : signs) {
                ServerLevel level = realty.currentServer() == null ? null
                        : RegionOps.levelForWorldId(realty.currentServer(), sign.worldId());
                String worldName = level != null ? level.dimension().location().toString() : sign.worldId().toString();
                sup.info(source, MessageKeys.SIGN_LIST_ENTRY,
                        Placeholder.unparsed("world", worldName),
                        Placeholder.unparsed("x", String.valueOf(sign.blockX())),
                        Placeholder.unparsed("y", String.valueOf(sign.blockY())),
                        Placeholder.unparsed("z", String.valueOf(sign.blockZ())));
            }
        });
        return 1;
    }

    private static @Nullable BlockPos targetBlock(ServerPlayer player) {
        HitResult hit = player.pick(5.0, 1.0F, false);
        if (!(hit instanceof BlockHitResult blockHit)) {
            return null;
        }
        return blockHit.getBlockPos();
    }

    // =============================================================================================
    // schematics
    // =============================================================================================

    private int schematicCapture(CommandContext<CommandSourceStack> ctx, String rawArgs) {
        CommandSourceStack source = ctx.getSource();
        if (!Permissions.require(source, "realty.command.schematic.capture", "capture region schematics")) {
            return 0;
        }
        ServerPlayer player = sup.player(source);
        if (player == null) {
            return 0;
        }
        RealtyBackend backend = sup.backend(source);
        if (backend == null) {
            return 0;
        }
        if (!RegionOps.worldEditAvailable()) {
            sup.fail(source, MessageKeys.SCHEMATIC_WORLDEDIT_REQUIRED);
            return 0;
        }
        RealtyCommandSupport.Opts opts = RealtyCommandSupport.opts(rawArgs);
        RegionOps.RegionRef ref = sup.resolveRegion(source, opts.region(), true);
        if (ref == null) {
            return 0;
        }
        boolean force = opts.force;
        if (force && !Permissions.has(source, "realty.command.schematic.capture.force")) {
            sup.fail(source, MessageKeys.SCHEMATIC_FORCE_NO_PERMISSION);
            return 0;
        }
        int floor = Math.max(ref.bounds().minY(), Math.min(ref.bounds().maxY(), player.blockPosition().getY() - 1));
        Settings settings = realty.config().settings();
        long width = (long) ref.bounds().maxX() - ref.bounds().minX() + 1;
        long height = (long) ref.bounds().maxY() - floor + 1;
        long length = (long) ref.bounds().maxZ() - ref.bounds().minZ() + 1;
        long volume = width * height * length;
        if (settings.schematicMaxVolume() > 0 && volume > settings.schematicMaxVolume()) {
            sup.fail(source, MessageKeys.SCHEMATIC_TOO_LARGE,
                    Placeholder.unparsed("region", ref.id()),
                    Placeholder.unparsed("volume", String.valueOf(volume)),
                    Placeholder.unparsed("cap", String.valueOf(settings.schematicMaxVolume())));
            return 0;
        }
        if (!force) {
            Duration remaining = realty.captureCooldown().remaining(ref.id(), ref.worldId(),
                    Duration.ofSeconds(settings.schematicCaptureCooldownSeconds()));
            if (remaining != null) {
                sup.fail(source, MessageKeys.SCHEMATIC_COOLDOWN,
                        Placeholder.unparsed("region", ref.id()),
                        Placeholder.unparsed("remaining", io.github.md5sha256.realty.api.DurationFormatter.format(remaining)));
                return 0;
            }
        }
        // Membership gate: region members, owners, or the capture.others permission.
        boolean allowed = Permissions.has(source, "realty.command.schematic.capture.others")
                || WorldGuardBridge.hasPlayer(ref.level(), ref.id(), player.getUUID());
        var owner = allowed ? RegionRights.Owner.NONE : WorldGuardBridge.ownership(ref.level(), ref.id(), player);
        var playerId = player.getUUID();
        var actors = realty.actors();
        record Authorization(Integer target, String error) {}
        sup.async(source, () -> {
            Integer target = backend.schematicTarget(ref.id(), ref.worldId());
            if (target == null) return new Authorization(null, MessageKeys.SCHEMATIC_NOT_REGISTERED);
            if (!allowed) {
                var lease = backend.getLeaseholdContract(ref.id(), ref.worldId());
                var freehold = backend.getFreeholdContract(ref.id(), ref.worldId());
                var actor = actors.forContracts(playerId, false, freehold, lease);
                if (!RegionRights.mayManage(actor, freehold, lease, owner)) {
                    return new Authorization(null, MessageKeys.SCHEMATIC_NO_PERMISSION);
                }
            }
            return new Authorization(target, null);
        }, authorization -> {
            if (backend != realty.backend() || player.isRemoved()) return;
            if (authorization.error() != null) {
                sup.fail(source, authorization.error(), Placeholder.unparsed("region", ref.id()));
                return;
            }
            if (!ref.equals(RegionOps.regionInLevel(ref.level(), ref.id()))) {
                sup.fail(source, MessageKeys.SCHEMATIC_ABORTED, Placeholder.unparsed("region", ref.id()),
                        Placeholder.unparsed("reason", "Region changed during authorization"));
                return;
            }
            String regionId = ref.id();
            UUID worldId = ref.worldId();
            com.sk89q.worldedit.world.World weWorld = NeoForgeAdapter.adapt(ref.level());
            CuboidRegion weRegion = new CuboidRegion(weWorld,
                    BlockVector3.at(ref.bounds().minX(), floor, ref.bounds().minZ()),
                    BlockVector3.at(ref.bounds().maxX(), ref.bounds().maxY(), ref.bounds().maxZ()));
            int dataVersion = WorldEdit.getInstance().getPlatformManager()
                    .queryCapability(Capability.WORLD_EDITING).getDataVersion();
            TickSlicedCopy copy = TickSlicedCopy.start(weWorld, weRegion,
                    settings.schematicCaptureBlocksPerTick(), realty.tickScheduler(),
                    clipboard -> persistSchematic(source, backend, regionId, worldId, authorization.target(), clipboard, dataVersion),
                    reason -> {
                        realty.captureRegistry().finish(regionId, worldId);
                        sup.fail(source, MessageKeys.SCHEMATIC_ABORTED,
                                Placeholder.unparsed("region", regionId), Placeholder.unparsed("reason", reason));
                    });
            if (!realty.captureRegistry().begin(regionId, worldId, copy)) {
                copy.cancel();
                sup.fail(source, MessageKeys.SCHEMATIC_ALREADY_RUNNING, Placeholder.unparsed("region", regionId));
                return;
            }
            sup.info(source, MessageKeys.SCHEMATIC_STARTED,
                    Placeholder.unparsed("region", regionId), Placeholder.unparsed("volume", String.valueOf(volume)));
        });
        return 1;
    }

    /** Encodes and stores a finished capture off the server thread, then releases the in-flight claim. */
    private void persistSchematic(@NotNull CommandSourceStack source, @NotNull RealtyBackend backend,
                                  @NotNull String regionId, @NotNull UUID worldId, int target, @NotNull Clipboard clipboard,
                                  int dataVersion) {
        realty.executors().dbExec().execute(() -> {
            try {
                byte[] bytes = CaptureEncoding.encode(clipboard, Occlusion::hides, dataVersion);
                boolean stored = backend.storeSchematicIfCurrent(regionId, worldId, target, bytes);
                realty.mainThread().execute(() -> {
                    if (stored) {
                        realty.captureCooldown().record(regionId, worldId);
                        sup.info(source, MessageKeys.SCHEMATIC_CAPTURED,
                                Placeholder.unparsed("region", regionId),
                                Placeholder.unparsed("size", String.valueOf(bytes.length)));
                    } else {
                        sup.fail(source, MessageKeys.SCHEMATIC_ABORTED,
                                Placeholder.unparsed("region", regionId),
                                Placeholder.unparsed("reason", "Region registration changed during capture"));
                    }
                });
            } catch (Throwable failure) {
                realty.logger().log(java.util.logging.Level.WARNING, "Failed to capture schematic for " + regionId, failure);
                realty.mainThread().execute(() -> sup.fail(source, MessageKeys.SCHEMATIC_FAILED,
                        Placeholder.unparsed("region", regionId),
                        Placeholder.unparsed("error", RealtyCommandSupport.rootMessage(failure))));
            } finally {
                realty.captureRegistry().finish(regionId, worldId);
            }
        });
    }

    // =============================================================================================
    // subregions
    // =============================================================================================

    private LiteralArgumentBuilder<CommandSourceStack> subregionNode() {
        return Commands.literal("subregion")
                .then(Commands.literal("wand").executes(this::subregionWand))
                .then(Commands.literal("clear").executes(this::subregionClear))
                .then(Commands.literal("confirm")
                        .executes(ctx -> subregionConfirm(ctx, ""))
                        .then(RealtyCommandSupport.greedyArg("args")
                                .executes(ctx -> subregionConfirm(ctx, RealtyCommandSupport.s(ctx, "args")))))
                .then(Commands.literal("delete")
                        .then(Commands.literal("cancel")
                                .then(Commands.argument("region", com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .executes(ctx -> subregionCancelDelete(ctx, RealtyCommandSupport.s(ctx, "region")))))
                        .then(Commands.argument("region", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .executes(ctx -> subregionDelete(ctx, RealtyCommandSupport.s(ctx, "region"), false))
                                .then(Commands.literal("--confirm")
                                        .executes(ctx -> subregionDelete(ctx, RealtyCommandSupport.s(ctx, "region"), true)))))
                .then(Commands.literal("redefine")
                        .then(Commands.argument("region", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .executes(ctx -> subregionRedefine(ctx, RealtyCommandSupport.s(ctx, "region"), ""))
                                .then(RealtyCommandSupport.greedyArg("args")
                                        .executes(ctx -> subregionRedefine(ctx, RealtyCommandSupport.s(ctx, "region"),
                                                RealtyCommandSupport.s(ctx, "args"))))));
    }

    private int subregionWand(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!Permissions.require(source, "realty.command.subregion.wand", "get the subregion wand")) {
            return 0;
        }
        ServerPlayer player = sup.player(source);
        if (player == null) {
            return 0;
        }
        player.getInventory().add(realty.subregionWand().createWand());
        sup.info(source, MessageKeys.SUBREGION_WAND_GIVEN);
        return 1;
    }

    private int subregionClear(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = sup.player(source);
        if (player == null) {
            return 0;
        }
        if (realty.subregionWand().get(player.getUUID()) == null) {
            sup.info(source, MessageKeys.SUBREGION_NOTHING_TO_CLEAR);
            return 1;
        }
        realty.subregionWand().clear(player.getUUID());
        sup.info(source, MessageKeys.SUBREGION_SELECTION_CLEARED);
        return 1;
    }

    private int subregionConfirm(CommandContext<CommandSourceStack> ctx, String rawArgs) {
        return subregionConfirm(ctx.getSource(), rawArgs, null);
    }

    private int subregionConfirm(CommandSourceStack source, String rawArgs, SubregionMenu draft) {
        if (!Permissions.require(source, "realty.command.subregion.confirm", "create subregions")) {
            return 0;
        }
        RealtyBackend backend = sup.backend(source);
        if (backend == null) {
            return 0;
        }
        ServerPlayer player = sup.player(source);
        if (player == null) {
            return 0;
        }
        SubregionWandService.Selection selection = realty.subregionWand().get(player.getUUID());
        if (selection == null || !selection.isComplete()) {
            sup.fail(source, MessageKeys.SUBREGION_SELECTION_INCOMPLETE);
            return 0;
        }
        if (draft != null && !draft.current(selection)) {
            sup.fail(source, MessageKeys.SUBREGION_SELECTION_INCOMPLETE);
            return 0;
        }
        if (draft == null && rawArgs.isBlank()) {
            var choices = realty.config().realtyTags().values().stream().filter(tag -> tagAllowed(source, tag))
                    .map(ConfigRegionTag::tagId).sorted().toList();
            new SubregionMenu(player, realty, selection, choices,
                    form -> {
                        if (subregionConfirm(player.createCommandSourceStack(), "", form) == 0) form.retry();
                    }).open();
            return 1;
        }
        RealtyCommandSupport.Opts opts = RealtyCommandSupport.opts(rawArgs, Set.of("--price", "--duration",
                "--maxrenewals", "--max-renewals", "--floor", "--ceiling", "--tags"));
        if (draft == null && opts.positional.isEmpty()) {
            sup.fail(source, MessageKeys.USAGE_SUBREGION_CONFIRM);
            return 0;
        }
        String name = draft == null ? opts.positional.get(0) : draft.name;
        Double price = opts.doubleValue("--price");
        String durationArg = opts.value("--duration");
        Integer maxRenewals = opts.intValue("--maxrenewals");
        if (maxRenewals == null) {
            maxRenewals = opts.intValue("--max-renewals");
        }
        for (int index = 1; index < opts.positional.size(); index++) {
            String token = opts.positional.get(index);
            if (price == null) {
                try {
                    price = Double.parseDouble(token);
                    continue;
                } catch (NumberFormatException ignored) {
                    // next
                }
            }
            if (durationArg == null) {
                durationArg = token;
                continue;
            }
            if (maxRenewals == null) {
                try {
                    maxRenewals = Integer.parseInt(token);
                } catch (NumberFormatException ignored) {
                    // ignore
                }
            }
        }
        if (draft != null) {
            price = draft.rent;
            durationArg = draft.duration;
            maxRenewals = draft.renewals;
        }
        double finalPrice = price != null ? price : realty.config().defaults().leaseholdPrice();
        long durationSeconds;
        try {
            durationSeconds = durationArg != null ? RealtyCommandSupport.parseDurationSeconds(durationArg)
                    : realty.config().defaults().leaseholdDurationSeconds();
        } catch (IllegalArgumentException failure) {
            sup.fail(source, MessageKeys.SUBREGION_CREATE_ERROR, Placeholder.unparsed("error", failure.getMessage()));
            return 0;
        }
        var cap = ExtensionCap.of(source);
        int defaultRenewals = realty.config().defaults().maxRenewals();
        if (cap instanceof ExtensionCap.AtMost(int max) && (defaultRenewals < 0 || defaultRenewals > max)) {
            defaultRenewals = RealtyInputs.initialRenewals(cap);
        }
        int finalMaxRenewals = maxRenewals != null ? maxRenewals : defaultRenewals;
        if (!Double.isFinite(finalPrice) || finalPrice <= 0 || durationSeconds <= 0 || finalMaxRenewals < -1) {
            sup.fail(source, MessageKeys.SUBREGION_CREATE_ERROR,
                    Placeholder.unparsed("error", "Price and duration must be positive; max renewals must be -1 or more."));
            return 0;
        }
        var refusal = cap.refusal(realty.messages(), finalMaxRenewals);
        if (refusal.isPresent()) {
            sup.info(source, refusal.get());
            return 0;
        }
        if (!WorldGuardBridge.isValidId(name)) {
            sup.fail(source, MessageKeys.SUBREGION_INVALID_NAME, Placeholder.unparsed("region", name));
            return 0;
        }
        ServerLevel level = player.serverLevel();
        if (selection.level() != level) {
            sup.fail(source, MessageKeys.SUBREGION_CREATE_ERROR,
                    Placeholder.unparsed("error", "Your selection is in a different world."));
            return 0;
        }
        RegionManager manager = WorldGuardBridge.manager(level);
        if (manager == null) {
            sup.fail(source, MessageKeys.COMMON_REGION_MANAGER_UNAVAILABLE);
            return 0;
        }
        if (manager.getRegion(name) != null) {
            sup.fail(source, MessageKeys.SUBREGION_REGION_EXISTS, Placeholder.unparsed("region", name));
            return 0;
        }
        int floor = opts.intValue("--floor") != null ? opts.intValue("--floor") : selection.minPointY();
        int ceiling = opts.intValue("--ceiling") != null ? opts.intValue("--ceiling") : floor + 15;
        if (draft != null) {
            floor = draft.floor;
            ceiling = draft.ceiling;
        }
        floor = Math.max(level.getMinBuildHeight(), floor);
        ceiling = Math.min(level.getMaxBuildHeight() - 1, Math.max(floor, ceiling));
        Region region = selection.toRegion(floor, ceiling);
        long volume = SubregionSelectionValidator.blockVolume(region);
        int minVolume = realty.config().settings().subregionMinVolume();
        if (volume < minVolume) {
            sup.fail(source, MessageKeys.SUBREGION_TOO_SMALL,
                    Placeholder.unparsed("volume", String.valueOf(volume)),
                    Placeholder.unparsed("min-volume", String.valueOf(minVolume)));
            return 0;
        }
        UUID playerId = player.getUUID();
        UUID worldId = RegionOps.worldId(level);
        boolean bypass = Permissions.has(source, "realty.command.subregion.confirm.bypass");
        List<ProtectedRegion> candidates = SubregionSelectionValidator.candidateParents(region, manager);
        var ids = candidates.stream().map(ProtectedRegion::getId).toList();
        var actors = realty.actors();
        var database = realty.database();
        var points = selection.points();
        record Candidate(FreeholdContractEntity contract, ActorContext actor, boolean blocked) {}
        sup.async(source, () -> {
            var results = new java.util.HashMap<String, Candidate>();
            for (String id : ids) {
                if (id.equals(name)) continue;
                boolean blocked = backend.getTagIdsByRegion(id, worldId).stream().anyMatch(tag ->
                        realty.config().settings().subregionTagBlacklist().stream().anyMatch(tag::equalsIgnoreCase));
                var freehold = blocked ? null : backend.getFreeholdContract(id, worldId);
                var actor = freehold == null ? null : actors.forContracts(playerId, bypass, freehold, null);
                results.put(id, new Candidate(freehold, actor, blocked));
            }
            return results;
        }, results -> {
            if (backend != realty.backend() || player.isRemoved() || player.serverLevel() != level
                    || realty.subregionWand().get(playerId) != selection || !points.equals(selection.points())) return;
            if (!Permissions.require(player.createCommandSourceStack(), "realty.command.subregion.confirm", "create subregions")) return;
            if (manager.getRegion(name) != null) {
                if (draft != null) draft.retry();
                sup.fail(source, MessageKeys.SUBREGION_REGION_EXISTS, Placeholder.unparsed("region", name));
                return;
            }
            ProtectedRegion parent = null;
            Party titleHolder = null;
            boolean creatorRunsPlot = false;
            var eligible = new java.util.ArrayList<String>();
            boolean blacklisted = false;
            for (var candidate : SubregionSelectionValidator.candidateParents(region, manager)) {
                var data = results.get(candidate.getId());
                if (data == null) continue;
                blacklisted |= data.blocked();
                if (data.contract() == null) continue;
                boolean runs = RegionRights.mayManage(data.actor(), data.contract(), null,
                        WorldGuardBridge.ownership(level, candidate.getId(), player));
                if (!bypass && !runs) continue;
                eligible.add(candidate.getId());
                if (draft != null && draft.parent != null && !draft.parent.equals(candidate.getId())) continue;
                if (parent == null || candidate.volume() < parent.volume()) {
                    parent = candidate;
                    titleHolder = data.contract().titleHolderParty();
                    creatorRunsPlot = runs;
                }
            }
            if (parent == null) {
                if (draft != null) draft.retry();
                if (blacklisted) {
                    sup.fail(source, MessageKeys.SUBREGION_TAG_BLACKLISTED,
                            Placeholder.unparsed("region", name), Placeholder.unparsed("tag", ""));
                } else {
                    sup.fail(source, MessageKeys.SUBREGION_NO_PARENT_CANDIDATES);
                }
                return;
            }
            if (draft != null && draft.parent == null) {
                eligible.remove(parent.getId());
                eligible.addFirst(parent.getId());
                draft.review(eligible, 0);
                return;
            }
            ProtectedRegion sibling = SubregionSelectionValidator.overlappingSibling(region, parent, manager, null);
            if (sibling != null) {
                if (draft != null) draft.retry();
                sup.fail(source, MessageKeys.SUBREGION_OVERLAPS_SIBLING, Placeholder.unparsed("sibling", sibling.getId()));
                return;
            }
            Party landlord = titleHolder != null && creatorRunsPlot ? titleHolder : Party.personal(playerId);
            ProtectedRegion child = SubregionSelectionValidator.toProtectedRegion(name, region).orElse(null);
            if (child == null) {
                sup.fail(source, MessageKeys.SUBREGION_CREATE_ERROR,
                        Placeholder.unparsed("error", "Unsupported selection shape."));
                return;
            }
            try {
                manager.addRegion(child);
                child.setParent(parent);
                manager.save();
            } catch (Throwable failure) {
                sup.failError(source, MessageKeys.SUBREGION_CREATE_ERROR, failure);
                return;
            }
            String parentId = parent.getId();
            var tags = new java.util.ArrayList<String>();
            String tagsRaw = draft == null ? opts.value("--tags") : String.join(",", draft.tags);
            if (tagsRaw != null) {
                for (String token : tagsRaw.split(",")) {
                    var tag = realty.config().realtyTags().get(token.trim());
                    if (tag != null && tagAllowed(source, tag)) tags.add(token.trim());
                }
            }
            var key = new io.github.md5sha256.realty.api.SignCache.RegionKey(name.toLowerCase(java.util.Locale.ROOT), worldId);
            realty.regionWork().writes.submit(key, () -> {
                if (backend != realty.backend()
                        || !backend.createLeasehold(name, worldId, finalPrice, durationSeconds, finalMaxRenewals, landlord)) {
                    return false;
                }
                if (!tags.isEmpty()) {
                    try (var session = database.openSession(true)) {
                        for (String tag : tags) session.regionTagMapper().insert(tag, name, worldId);
                    } catch (RuntimeException failure) {
                        realty.logger().log(java.util.logging.Level.WARNING, "Could not tag " + name, failure);
                    }
                }
                return true;
            }, (created, failure) -> {
                if (backend != realty.backend()) {
                    sup.fail(source, MessageKeys.COMMON_BACKEND_UNAVAILABLE);
                    return;
                }
                if (failure != null || !created) {
                    if (manager.getRegion(name) == child) removeRegionQuietly(manager, name);
                    if (failure != null) sup.failError(source, MessageKeys.SUBREGION_CREATE_ERROR, failure);
                    else sup.fail(source, MessageKeys.SUBREGION_CREATE_ERROR,
                            Placeholder.unparsed("error", "Region '" + name + "' is already registered."));
                    return;
                }
                realty.signs().index().add(name, worldId);
                if (realty.subregionWand().get(playerId) == selection && points.equals(selection.points())) {
                    realty.subregionWand().clear(playerId);
                }
                realty.profiles().redrawRegion(name, worldId);
                sup.info(source, MessageKeys.SUBREGION_CREATE_SUCCESS,
                        Placeholder.unparsed("region", name), Placeholder.unparsed("parent", parentId));
            });
        });
        return 1;
    }

    private void removeRegionQuietly(RegionManager manager, String name) {
        try {
            manager.removeRegion(name);
            manager.save();
        } catch (Throwable ignored) {
            // best effort rollback
        }
    }

    private int subregionDelete(CommandContext<CommandSourceStack> ctx, String regionArg, boolean confirmed) {
        CommandSourceStack source = ctx.getSource();
        if (!Permissions.require(source, "realty.command.subregion.delete", "delete subregions")) {
            return 0;
        }
        RealtyBackend backend = sup.backend(source);
        if (backend == null) {
            return 0;
        }
        ServerPlayer player = sup.player(source);
        if (player == null) {
            return 0;
        }
        RegionOps.RegionRef ref = sup.resolveRegion(source, regionArg, true);
        if (ref == null) {
            return 0;
        }
        if (ref.bounds() == null || ref.bounds().parentId() == null) {
            sup.fail(source, MessageKeys.SUBREGION_DELETE_NOT_SUBREGION, Placeholder.unparsed("region", ref.id()));
            return 0;
        }
        UUID playerId = player.getUUID();
        if (!confirmed) {
            sup.async(source, () -> backend.getLeaseholdContract(ref.id(), ref.worldId()), lease -> {
                if (backend != realty.backend() || player.isRemoved()) return;
                if (lease == null) {
                    sup.fail(source, MessageKeys.SUBREGION_DELETE_NOT_SUBREGION, Placeholder.unparsed("region", ref.id()));
                    return;
                }
                if (lease.tenantId() == null) {
                    sup.info(source, MessageKeys.SUBREGION_DELETE_CONFIRM_VACANT,
                            Placeholder.unparsed("region", ref.id()),
                            Placeholder.unparsed("parent", ref.bounds().parentId()));
                } else {
                    LocalDateTime ends = lease.terminationEffectiveDate() != null
                            ? lease.terminationEffectiveDate()
                            : LocalDateTime.now().plusSeconds(realty.config().settings().terminationNoticeSeconds());
                    sup.info(source, MessageKeys.SUBREGION_DELETE_CONFIRM_RENTED,
                            Placeholder.unparsed("region", ref.id()),
                            Placeholder.unparsed("date", RealtyCommandSupport.fmtTime(ends)));
                }
                sup.info(source, realty.messages().commandLink(MessageKeys.SUBREGION_DELETE_CONFIRM_LINK,
                        "/realty subregion delete " + ref.id() + " --confirm"));
            });
            return 1;
        }
        if (sup.cancelled(source, RegionActionEvent.Action.DELETE, ref, null)) return 0;
        boolean bypass = Permissions.has(source, "realty.command.subregion.delete.others");
        realty.executors().dbExec().execute(() -> {
            try {
                ActorContext actor = realty.actors().forRegion(playerId, bypass, ref);
                LeaseholdContractEntity lease = backend.getLeaseholdContract(ref.id(), ref.worldId());
                if (lease == null) {
                    realty.mainThread().execute(() -> sup.fail(source, MessageKeys.SUBREGION_DELETE_NOT_SUBREGION,
                            Placeholder.unparsed("region", ref.id())));
                    return;
                }
                if (lease.tenantId() == null) {
                    RealtyBackend.DeleteLeaseholdResult result = backend.deleteVacantLeasehold(ref.id(), ref.worldId(), actor);
                    realty.mainThread().execute(() -> {
                        if (result instanceof RealtyBackend.DeleteLeaseholdResult.Success) {
                            try {
                                WorldGuardBridge.remove(ref.level(), ref.id());
                            } catch (Throwable failure) {
                                realty.logger().log(java.util.logging.Level.WARNING,
                                        "Deleted subregion '" + ref.id() + "' but could not remove it from WorldGuard", failure);
                            }
                            realty.events().fire(new RealtyEvents.RegionDeleted(ref));
                            sup.info(source, MessageKeys.SUBREGION_DELETE_SUCCESS, Placeholder.unparsed("region", ref.id()));
                        } else if (result instanceof RealtyBackend.DeleteLeaseholdResult.NotAuthorized) {
                            sup.fail(source, MessageKeys.SUBREGION_DELETE_NOT_AUTHORIZED, Placeholder.unparsed("region", ref.id()));
                        } else if (result instanceof RealtyBackend.DeleteLeaseholdResult.Occupied occupied) {
                            sup.fail(source, MessageKeys.SUBREGION_DELETE_CONFIRM_RENTED,
                                    Placeholder.unparsed("region", ref.id()),
                                    Placeholder.unparsed("date", RealtyCommandSupport.fmtTime(occupied.terminationEffectiveDate())));
                        } else {
                            sup.fail(source, MessageKeys.SUBREGION_DELETE_CHANGED, Placeholder.unparsed("region", ref.id()));
                        }
                    });
                    return;
                }
                if (!bypass && !actor.mayManage(lease.landlord())) {
                    realty.mainThread().execute(() -> sup.fail(source, MessageKeys.SUBREGION_DELETE_NOT_AUTHORIZED,
                            Placeholder.unparsed("region", ref.id())));
                    return;
                }
                LocalDateTime now = LocalDateTime.now();
                LocalDateTime effectiveEnd;
                RealtyBackend.TerminateLeaseholdResult termination = null;
                if (lease.terminationEffectiveDate() != null) {
                    effectiveEnd = lease.terminationEffectiveDate();
                } else {
                    effectiveEnd = now.plusSeconds(realty.config().settings().terminationNoticeSeconds());
                    LocalDateTime currentEnd = lease.endDate() != null ? lease.endDate() : now;
                    LocalDateTime newEnd = currentEnd.isAfter(effectiveEnd) ? currentEnd : effectiveEnd;
                    termination = backend.terminateLease(ref.id(), ref.worldId(), newEnd, effectiveEnd, LeaseholdRoles.LANDLORD);
                    if (!(termination instanceof RealtyBackend.TerminateLeaseholdResult.Success)) {
                        RealtyBackend.TerminateLeaseholdResult failed = termination;
                        realty.mainThread().execute(() -> {
                            if (failed instanceof RealtyBackend.TerminateLeaseholdResult.NotOccupied) {
                                sup.fail(source, MessageKeys.TERMINATE_NOT_OCCUPIED, Placeholder.unparsed("region", ref.id()));
                            } else if (failed instanceof RealtyBackend.TerminateLeaseholdResult.AlreadyTerminating) {
                                sup.fail(source, MessageKeys.TERMINATE_ALREADY_TERMINATING, Placeholder.unparsed("region", ref.id()));
                            } else {
                                sup.fail(source, MessageKeys.SUBREGION_DELETE_CHANGED, Placeholder.unparsed("region", ref.id()));
                            }
                        });
                        return;
                    }
                }
                RealtyBackend.MarkDeletionResult marked = backend.markForDeletion(ref.id(), ref.worldId(), actor);
                LocalDateTime finalEffectiveEnd = effectiveEnd;
                RealtyBackend.TerminateLeaseholdResult finalTermination = termination;
                realty.mainThread().execute(() -> {
                    if (marked instanceof RealtyBackend.MarkDeletionResult.Success) {
                        String date = RealtyCommandSupport.fmtTime(finalEffectiveEnd);
                        if (finalTermination != null) {
                            sup.info(source, MessageKeys.SUBREGION_DELETE_SCHEDULED,
                                    Placeholder.unparsed("region", ref.id()), Placeholder.unparsed("date", date));
                            realty.events().fire(new RealtyEvents.LeaseTerminationScheduled(ref, lease.landlord(),
                                    lease.tenantId(), LeaseholdRoles.LANDLORD, finalEffectiveEnd, 0));
                        } else {
                            sup.info(source, MessageKeys.SUBREGION_DELETE_SCHEDULED_EXISTING,
                                    Placeholder.unparsed("region", ref.id()), Placeholder.unparsed("date", date));
                        }
                        if (lease.tenantId() != null) {
                            realty.notifications().notifyParty(Party.personal(lease.tenantId()), ref,
                                    MessageKeys.NOTIFICATION_TERMINATION_SUBREGION_REMOVED,
                                    Placeholder.unparsed("region", ref.id()), Placeholder.unparsed("date", date));
                        }
                    } else if (marked instanceof RealtyBackend.MarkDeletionResult.AlreadyMarked already) {
                        sup.fail(source, MessageKeys.SUBREGION_DELETE_ALREADY_SCHEDULED,
                                Placeholder.unparsed("region", ref.id()),
                                Placeholder.unparsed("date", RealtyCommandSupport.fmtTime(already.effectiveDate())));
                    } else if (marked instanceof RealtyBackend.MarkDeletionResult.NotAuthorized) {
                        sup.fail(source, MessageKeys.SUBREGION_DELETE_NOT_AUTHORIZED, Placeholder.unparsed("region", ref.id()));
                    } else if (marked instanceof RealtyBackend.MarkDeletionResult.NotTerminating) {
                        sup.fail(source, MessageKeys.TERMINATE_CANCEL_NOT_TERMINATING, Placeholder.unparsed("region", ref.id()));
                    } else {
                        sup.fail(source, MessageKeys.SUBREGION_DELETE_CHANGED, Placeholder.unparsed("region", ref.id()));
                    }
                });
            } catch (Throwable failure) {
                realty.mainThread().execute(() -> sup.failError(source, MessageKeys.SUBREGION_DELETE_ERROR, failure));
            }
        });
        return 1;
    }

    private int subregionCancelDelete(CommandContext<CommandSourceStack> ctx, String regionArg) {
        CommandSourceStack source = ctx.getSource();
        if (!Permissions.require(source, "realty.command.subregion.delete", "cancel subregion deletes")) {
            return 0;
        }
        RealtyBackend backend = sup.backend(source);
        if (backend == null) {
            return 0;
        }
        ServerPlayer player = sup.player(source);
        if (player == null) {
            return 0;
        }
        RegionOps.RegionRef ref = sup.resolveRegion(source, regionArg, true);
        if (ref == null) {
            return 0;
        }
        if (ref.bounds() == null || ref.bounds().parentId() == null) {
            sup.fail(source, MessageKeys.SUBREGION_DELETE_NOT_SUBREGION, Placeholder.unparsed("region", ref.id()));
            return 0;
        }
        UUID playerId = player.getUUID();
        boolean bypass = Permissions.has(source, "realty.command.subregion.delete.others");
        realty.executors().dbExec().execute(() -> {
            try {
                ActorContext actor = realty.actors().forRegion(playerId, bypass, ref);
                RealtyBackend.UnmarkDeletionResult result = backend.unmarkForDeletion(ref.id(), ref.worldId(), actor);
                realty.mainThread().execute(() -> {
                    switch (result) {
                        case RealtyBackend.UnmarkDeletionResult.Success ignored -> {
                            sup.info(source, MessageKeys.SUBREGION_DELETE_CANCELLED, Placeholder.unparsed("region", ref.id()));
                            sup.info(source, realty.messages().commandLink(MessageKeys.SUBREGION_DELETE_CANCEL_TERMINATION_LINK,
                                    "/realty terminate cancel " + ref.id()));
                        }
                        case RealtyBackend.UnmarkDeletionResult.NotMarked ignored ->
                                sup.fail(source, MessageKeys.SUBREGION_DELETE_NOT_SCHEDULED, Placeholder.unparsed("region", ref.id()));
                        case RealtyBackend.UnmarkDeletionResult.NotAuthorized ignored ->
                                sup.fail(source, MessageKeys.SUBREGION_DELETE_NOT_AUTHORIZED, Placeholder.unparsed("region", ref.id()));
                        case RealtyBackend.UnmarkDeletionResult.NoLeaseholdContract ignored ->
                                sup.fail(source, MessageKeys.SUBREGION_DELETE_NOT_SUBREGION, Placeholder.unparsed("region", ref.id()));
                        case RealtyBackend.UnmarkDeletionResult.UpdateFailed ignored ->
                                sup.fail(source, MessageKeys.SUBREGION_DELETE_CHANGED, Placeholder.unparsed("region", ref.id()));
                    }
                });
            } catch (Throwable failure) {
                realty.mainThread().execute(() -> sup.failError(source, MessageKeys.SUBREGION_DELETE_ERROR, failure));
            }
        });
        return 1;
    }

    private int subregionRedefine(CommandContext<CommandSourceStack> ctx, String regionArg, String rawArgs) {
        CommandSourceStack source = ctx.getSource();
        if (!Permissions.require(source, "realty.command.subregion.redefine", "redefine subregions")) {
            return 0;
        }
        RealtyBackend backend = sup.backend(source);
        if (backend == null) {
            return 0;
        }
        ServerPlayer player = sup.player(source);
        if (player == null) {
            return 0;
        }
        RegionOps.RegionRef ref = sup.resolveRegion(source, regionArg, true);
        if (ref == null) {
            return 0;
        }
        if (ref.bounds() == null || ref.bounds().parentId() == null) {
            sup.fail(source, MessageKeys.SUBREGION_DELETE_NOT_SUBREGION, Placeholder.unparsed("region", ref.id()));
            return 0;
        }
        SubregionWandService.Selection selection = realty.subregionWand().get(player.getUUID());
        if (selection == null || !selection.isComplete()) {
            sup.fail(source, MessageKeys.SUBREGION_SELECTION_INCOMPLETE);
            return 0;
        }
        RealtyCommandSupport.Opts opts = RealtyCommandSupport.opts(rawArgs);
        int floor = opts.intValue("--floor") != null ? opts.intValue("--floor") : ref.bounds().minY();
        int ceiling = opts.intValue("--ceiling") != null ? opts.intValue("--ceiling") : ref.bounds().maxY();
        Region region = selection.toRegion(floor, ceiling);
        ServerLevel level = player.serverLevel();
        RegionManager manager = WorldGuardBridge.manager(level);
        if (manager == null) {
            sup.fail(source, MessageKeys.COMMON_REGION_MANAGER_UNAVAILABLE);
            return 0;
        }
        ProtectedRegion parent = manager.getRegion(ref.bounds().parentId());
        if (parent == null) {
            sup.fail(source, MessageKeys.SUBREGION_NO_FREEHOLD, Placeholder.unparsed("region", ref.bounds().parentId()));
            return 0;
        }
        long volume = SubregionSelectionValidator.blockVolume(region);
        int minVolume = realty.config().settings().subregionMinVolume();
        if (volume < minVolume) {
            sup.fail(source, MessageKeys.REDEFINE_TOO_SMALL,
                    Placeholder.unparsed("volume", String.valueOf(volume)),
                    Placeholder.unparsed("min-volume", String.valueOf(minVolume)));
            return 0;
        }
        if (!SubregionSelectionValidator.regionIsFullyContainedByParent(region, parent)) {
            sup.fail(source, MessageKeys.REDEFINE_OUTSIDE_PARENT,
                    Placeholder.unparsed("region", ref.id()), Placeholder.unparsed("parent", parent.getId()));
            return 0;
        }
        ProtectedRegion sibling = SubregionSelectionValidator.overlappingSibling(region, parent, manager, ref.id());
        if (sibling != null) {
            sup.fail(source, MessageKeys.REDEFINE_OVERLAPS_SIBLING,
                    Placeholder.unparsed("region", ref.id()), Placeholder.unparsed("sibling", sibling.getId()));
            return 0;
        }
        ProtectedRegion replacement = SubregionSelectionValidator.toProtectedRegion(ref.id(), region).orElse(null);
        if (replacement == null) {
            sup.fail(source, MessageKeys.REDEFINE_UNSUPPORTED_SELECTION);
            return 0;
        }
        ProtectedRegion oldRegion = manager.getRegion(ref.id());
        if (oldRegion != null) {
            ProtectedRegion childOutside = SubregionSelectionValidator.firstChildOutside(oldRegion, replacement, manager)
                    .orElse(null);
            if (childOutside != null) {
                sup.fail(source, MessageKeys.REDEFINE_CHILD_OUTSIDE,
                        Placeholder.unparsed("region", ref.id()),
                        Placeholder.unparsed("child", childOutside.getId()));
                return 0;
            }
        }
        if (realty.isCaptureInFlight(ref.id(), ref.worldId())) {
            sup.fail(source, MessageKeys.REDEFINE_CAPTURE_RUNNING, Placeholder.unparsed("region", ref.id()));
            return 0;
        }
        UUID playerId = player.getUUID();
        boolean bypass = Permissions.has(source, "realty.command.subregion.redefine.others");
        realty.executors().dbExec().execute(() -> {
            try {
                ActorContext actor = realty.actors().forRegion(playerId, bypass, ref);
                LeaseholdContractEntity lease = backend.getLeaseholdContract(ref.id(), ref.worldId());
                UUID occupantId = lease == null ? null : lease.tenantId();
                if (!bypass) {
                    if (lease == null || !actor.mayManage(lease.landlord())) {
                        realty.mainThread().execute(() -> sup.fail(source, MessageKeys.REDEFINE_NOT_AUTHORIZED,
                                Placeholder.unparsed("region", ref.id())));
                        return;
                    }
                    if (lease.tenantId() != null) {
                        realty.mainThread().execute(() -> sup.fail(source, MessageKeys.REDEFINE_OCCUPIED,
                                Placeholder.unparsed("region", ref.id())));
                        return;
                    }
                }
                realty.mainThread().execute(() -> {
                    long oldVolume = (long) (ref.bounds().maxX() - ref.bounds().minX() + 1) * (ref.bounds().maxY() - ref.bounds().minY() + 1) * (ref.bounds().maxZ() - ref.bounds().minZ() + 1);
                    sup.redefine(source, backend, ref, replacement, oldVolume, volume, occupantId, playerId);
                });
            } catch (Throwable failure) {
                realty.mainThread().execute(() -> sup.failError(source, MessageKeys.REDEFINE_ERROR, failure));
            }
        });
        return 1;
    }
}

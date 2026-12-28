package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.Realty;
import io.github.md5sha256.realty.api.AccountKind;
import io.github.md5sha256.realty.api.Party;
import io.github.md5sha256.realty.api.RealtyBackend;
import io.github.md5sha256.realty.database.entity.PlotAccessEntity;
import io.github.md5sha256.realty.party.FirmStaff;
import io.paradaux.treasury.api.TreasuryApi;
import io.paradaux.treasury.model.economy.Account;
import io.paradaux.treasury.model.economy.AccountMember;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;

/**
 * Keeps WorldGuard in step with Treasury and Business, which announce no membership change: the
 * owners of a plot held by an account or group, and the members let in by a plot's access entries.
 * Ported from Realty's PlotAccessSync with the same safety rules (where people cannot be read,
 * nobody is added or removed; recorded members are tracked so removing an entry removes only the
 * people it let in).
 */
public final class PlotAccessService {

    public record SyncReport(int checked, int changed, @NotNull Set<String> problems) {
    }

    private record Wanted(Optional<Set<UUID>> ownerPlayers, Optional<Set<String>> ownerGroups,
                          Optional<Set<UUID>> members, Set<UUID> recorded) {
    }

    private record Work(String regionId, UUID worldId, Wanted wanted) {
    }

    private final Realty realty;
    private final AccessReads reads = new AccessReads();

    /** Database executor only, after a change can no longer be rolled back. */
    void clear(RealtyBackend backend, String id, UUID world) {
        try {
            backend.clearPlotAccess(id, world);
        } catch (RuntimeException failure) {
            // The change is already committed. Continue with the world update and flag manual repair.
            realty.logger().log(Level.SEVERE, "Could not clear prior plot access for " + id + " in " + world
                    + ". Review stored grants before syncing access.", failure);
        } finally {
            reads.invalidate(id, world);
        }
    }

    public PlotAccessService(@NotNull Realty realty) {
        this.realty = realty;
    }

    public @NotNull CompletableFuture<SyncReport> syncAll() {
        return realty.firmClosure().passOn()
                .exceptionally(failure -> {
                    realty.logger().log(Level.WARNING, "Could not pass on the plots of closed firms before syncing access", failure);
                    return null;
                })
                .thenCompose(ignored -> syncAllPlots());
    }

    /** The caller has completed the closed-firm pass. */
    @NotNull CompletableFuture<SyncReport> syncAllPlots() {
        RealtyBackend backend = realty.backend();
        if (backend == null) {
            return CompletableFuture.completedFuture(new SyncReport(0, 0, Set.of()));
        }
        return reads.track(snapshot -> CompletableFuture.supplyAsync(() -> {
            Set<String> problems = new HashSet<>();
            List<Work> work = new ArrayList<>();
            try {
                Lookups lookups = lookups();
                for (RealtyBackend.SyncedPlot plot : backend.listSyncedPlots()) {
                    Wanted wanted = wanted(plot.access(), problems, lookups);
                    if (wanted != null) {
                        work.add(new Work(plot.regionId(), plot.worldId(), wanted));
                    }
                }
            } catch (RuntimeException failure) {
                problems.add("Could not list plots to sync: " + failure.getMessage());
            }
            return new Prepared(work, problems);
        }, realty.executors().dbExec()).thenCompose(prepared -> applyAll(prepared, backend, snapshot)));
    }

    CompletableFuture<SyncReport> afterRemoval(String id, UUID world) {
        reads.invalidate(id, world);
        return syncRegion(id, world);
    }

    public @NotNull CompletableFuture<SyncReport> syncRegion(@NotNull String regionId, @NotNull UUID worldId) {
        RealtyBackend backend = realty.backend();
        if (backend == null) {
            return CompletableFuture.completedFuture(new SyncReport(0, 0, Set.of()));
        }
        return reads.track(snapshot -> CompletableFuture.supplyAsync(() -> {
            Set<String> problems = new HashSet<>();
            List<Work> work = new ArrayList<>();
            try {
                Wanted wanted = wanted(backend.plotAccess(regionId, worldId), problems, lookups());
                if (wanted != null) {
                    work.add(new Work(regionId, worldId, wanted));
                }
            } catch (RuntimeException failure) {
                problems.add("Could not read plot " + regionId + ": " + failure.getMessage());
            }
            return new Prepared(work, problems);
        }, realty.executors().dbExec()).thenCompose(prepared -> applyAll(prepared, backend, snapshot)));
    }

    public void syncAllAsync(@Nullable Consumer<SyncReport> onDone) {
        syncAll().whenComplete((report, failure) -> realty.mainThread().execute(() -> {
            if (failure != null) {
                realty.logger().log(Level.WARNING, "Plot access sync failed", failure);
                if (onDone != null) {
                    onDone.accept(new SyncReport(0, 0, Set.of("Plot access sync failed: " + rootMessage(failure))));
                }
            } else if (onDone != null) {
                onDone.accept(report);
            }
        }));
    }

    private record Prepared(List<Work> work, Set<String> problems) {
    }

    private CompletableFuture<SyncReport> applyAll(Prepared prepared, RealtyBackend backend, AccessReads.Snapshot snapshot) {
        return CompletableFuture.supplyAsync(() -> {
            int checked = 0;
            int changed = 0;
            Set<String> problems = new HashSet<>(prepared.problems());
            // A stale snapshot must not grant the previous holder access again.
            if (backend != realty.backend()) {
                return new SyncReport(0, 0, Set.of("Ownership changed during access sync. Retry the sync."));
            }
            for (Work work : prepared.work()) {
                if (!snapshot.current(work.regionId(), work.worldId())) continue;
                ServerLevel level = levelFor(work.worldId());
                if (level == null || WorldGuardBridge.regionOrNull(level, work.regionId()) == null) {
                    continue;
                }
                checked++;
                try {
                    if (apply(level, work, backend)) {
                        changed++;
                    }
                } catch (Throwable failure) {
                    problems.add("Could not update access for " + work.regionId() + ": " + rootMessage(failure));
                }
            }
            return new SyncReport(checked, changed, Set.copyOf(problems));
        }, realty.mainThread());
    }

    private boolean apply(ServerLevel level, Work work, RealtyBackend backend) throws Exception {
        Wanted wanted = work.wanted();
        String regionId = work.regionId();
        UUID worldId = work.worldId();
        boolean ownersChanged = false;
        if (wanted.ownerPlayers().isPresent() && wanted.ownerGroups().isPresent()) {
            WorldGuardBridge.Domain currentOwners = WorldGuardBridge.owners(level, regionId);
            if (currentOwners != null && !(currentOwners.players().equals(wanted.ownerPlayers().get())
                    && currentOwners.groups().equals(wanted.ownerGroups().get()))) {
                WorldGuardBridge.setOwners(level, regionId, wanted.ownerPlayers().get(), wanted.ownerGroups().get());
                ownersChanged = true;
            }
        }
        boolean membersChanged = false;
        if (wanted.members().isPresent()) {
            WorldGuardBridge.Domain current = WorldGuardBridge.members(level, regionId);
            Set<UUID> currentPlayers = current == null ? Set.of() : current.players();
            Set<UUID> wantedMembers = wanted.members().get();
            Set<UUID> add = new HashSet<>(wantedMembers);
            add.removeAll(currentPlayers);
            Set<UUID> forget = new HashSet<>(wanted.recorded());
            forget.removeAll(wantedMembers);
            Set<UUID> remove = new HashSet<>(forget);
            remove.retainAll(currentPlayers);
            if (!add.isEmpty()) {
                backend.recordAccessMembers(regionId, worldId, add, Set.of());
                for (UUID player : add) {
                    WorldGuardBridge.addMember(level, regionId, player);
                }
                membersChanged = true;
            }
            for (UUID player : remove) {
                WorldGuardBridge.removeMember(level, regionId, player);
                membersChanged = true;
            }
            if (!forget.isEmpty()) {
                backend.recordAccessMembers(regionId, worldId, Set.of(), forget);
            }
        }
        return ownersChanged || membersChanged;
    }

    /** Asks Treasury and Business, so it runs on the database executor. Null when nothing can be synced. */
    private @Nullable Wanted wanted(RealtyBackend.PlotAccessState access, Set<String> problems, Lookups lookups) {
        Optional<Set<UUID>> ownersPlayers = Optional.empty();
        Optional<Set<String>> ownersGroups = Optional.empty();
        Party titleHolder = access.titleHolder();
        if (titleHolder instanceof Party.Account || titleHolder instanceof Party.Group) {
            OwnersResult owners = lookups.owners(titleHolder);
            if (owners.problem() != null) {
                problems.add(owners.problem());
                return null;
            }
            ownersPlayers = Optional.of(owners.players());
            ownersGroups = Optional.of(owners.groups());
        }
        Optional<Set<UUID>> members = members(access.entries(), problems, lookups);
        return new Wanted(ownersPlayers, ownersGroups, members, access.recorded());
    }

    private Lookups lookups() {
        return new Lookups(this::titleOwners, id -> realty.firmStaff().forAccount(id));
    }

    // Confined to one preparation on the DB executor. Never retain permissions across syncs.
    static final class Lookups {
        private final Function<Party, OwnersResult> resolve;
        private final Function<Integer, FirmStaff.Result> staff;
        private final Map<Party, OwnersResult> owners = new HashMap<>();
        private final Map<Integer, FirmStaff.Result> firms = new HashMap<>();
        private final Map<Grant, Set<UUID>> employees = new HashMap<>();

        private record Grant(int accountId, String role) {}

        Lookups(Function<Party, OwnersResult> resolve, Function<Integer, FirmStaff.Result> staff) {
            this.resolve = resolve;
            this.staff = staff;
        }

        OwnersResult owners(Party party) {
            return owners.computeIfAbsent(party, resolve);
        }

        FirmStaff.Result firm(int id) {
            return firms.computeIfAbsent(id, staff);
        }

        Set<UUID> granted(int id, FirmStaff.Result.Staff firm, String role) {
            return employees.computeIfAbsent(new Grant(id, role), ignored -> employees(firm, role));
        }
    }

    record OwnersResult(Set<UUID> players, Set<String> groups, @Nullable String problem) {
    }

    private OwnersResult titleOwners(@Nullable Party titleHolder) {
        return switch (titleHolder) {
            case null -> new OwnersResult(Set.of(), Set.of(), null);
            case Party.Personal player -> new OwnersResult(Set.of(player.playerUuid()), Set.of(), null);
            case Party.Group group -> new OwnersResult(Set.of(), Set.of(group.groupName()), null);
            case Party.Account account -> {
                TreasuryApi treasury = realty.treasury();
                if (treasury == null) {
                    yield new OwnersResult(Set.of(), Set.of(), "Treasury is not available");
                }
                try {
                    Account row = treasury.getAccountById(account.accountId());
                    if (row == null) {
                        yield new OwnersResult(Set.of(), Set.of(), "Treasury has no account #" + account.accountId());
                    }
                    if (row.isArchived()) {
                        yield new OwnersResult(Set.of(), Set.of(), null);
                    }
                    Set<UUID> players = new HashSet<>();
                    for (AccountMember member : treasury.getMembers(account.accountId())) {
                        players.add(member.getMemberUuid());
                    }
                    for (AccountMember authorizer : treasury.getAuthorizers(account.accountId())) {
                        players.add(authorizer.getMemberUuid());
                    }
                    yield new OwnersResult(players, Set.of(), null);
                } catch (RuntimeException failure) {
                    yield new OwnersResult(Set.of(), Set.of(), "Could not read account #" + account.accountId()
                            + ": " + rootMessage(failure));
                }
            }
        };
    }

    /** Everyone the entries let in; empty when any source cannot be read (never lock anyone out). */
    private Optional<Set<UUID>> members(List<PlotAccessEntity> entries, Set<String> problems, Lookups lookups) {
        if (entries.isEmpty()) {
            return Optional.of(Set.of());
        }
        if (entries.size() == 1) {
            return people(entries.getFirst(), problems, lookups);
        }
        Set<UUID> members = new HashSet<>();
        boolean known = true;
        for (PlotAccessEntity entry : entries) {
            Optional<Set<UUID>> people = people(entry, problems, lookups);
            people.ifPresent(members::addAll);
            known &= people.isPresent();
        }
        return known ? Optional.of(members) : Optional.empty();
    }

    Optional<Set<UUID>> people(PlotAccessEntity entry, Set<String> problems) {
        return people(entry, problems, lookups());
    }

    private Optional<Set<UUID>> people(PlotAccessEntity entry, Set<String> problems, Lookups lookups) {
        if (entry.accountKind() != AccountKind.BUSINESS) {
            OwnersResult owners = lookups.owners(Party.account(entry.accountId(), entry.accountKind()));
            if (owners.problem() != null) {
                problems.add("The people of account #" + entry.accountId() + " could not be read: " + owners.problem());
                return Optional.empty();
            }
            return Optional.of(owners.players());
        }
        FirmStaff.Result result = lookups.firm(entry.accountId());
        return switch (result) {
            case FirmStaff.Result.Staff firm when firm.disbanded() -> {
                problems.add("The firm " + firm.name() + " was disbanded, so its access entries let nobody in");
                yield Optional.of(Set.of());
            }
            case FirmStaff.Result.Staff firm -> Optional.of(lookups.granted(entry.accountId(), firm, entry.roleName()));
            case FirmStaff.Result.NoFirm ignored -> {
                problems.add("Account #" + entry.accountId() + " belongs to no firm, so its access entries let nobody in");
                yield Optional.of(Set.of());
            }
            case FirmStaff.Result.Unavailable unavailable -> {
                problems.add(unavailable.reason());
                yield Optional.empty();
            }
        };
    }

    private static Set<UUID> employees(FirmStaff.Result.Staff firm, String role) {
        Set<UUID> employees = new HashSet<>();
        if (role.isEmpty()) {
            employees.addAll(firm.roles().keySet());
            employees.add(firm.proprietor());
            return employees;
        }
        firm.roles().forEach((player, held) -> {
            if (held.equalsIgnoreCase(role)) {
                employees.add(player);
            }
        });
        return employees;
    }

    private @Nullable ServerLevel levelFor(UUID worldId) {
        return realty.currentServer() == null ? null : RegionOps.levelForWorldId(realty.currentServer(), worldId);
    }

    private static String rootMessage(Throwable ex) {
        Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
        return String.valueOf(cause.getMessage());
    }
}

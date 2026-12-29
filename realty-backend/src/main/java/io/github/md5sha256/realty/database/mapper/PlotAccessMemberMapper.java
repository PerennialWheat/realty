package io.github.md5sha256.realty.database.mapper;

import io.github.md5sha256.realty.database.entity.PlotAccessMemberEntity;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Base mapper interface for the {@code PlotAccessMember} table: the WorldGuard members Realty added
 * because of an entry, so that losing a role removes only them.
 * SQL annotations are provided by database-specific sub-interfaces.
 *
 * @see PlotAccessMemberEntity
 */
public interface PlotAccessMemberMapper {

    /** Records the member, or does nothing when it is recorded already. */
    int insert(int realtyRegionId, @NotNull UUID playerUuid);

    @NotNull List<PlotAccessMemberEntity> selectByRegion(int realtyRegionId);

    @NotNull List<PlotAccessMemberEntity> selectAll();

    int delete(int realtyRegionId, @NotNull UUID playerUuid);

    int deleteByRegion(int realtyRegionId);

    void insertMany(int realtyRegionId, @NotNull List<UUID> players);

    void deleteMany(int realtyRegionId, @NotNull List<UUID> players);

    /** Bound SQL size, preserve add-before-forget and leave the transaction to the caller. */
    default void applyChanges(int regionId, @NotNull Set<UUID> added, @NotNull Set<UUID> forgotten) {
        if (added.size() == 1) insert(regionId, added.iterator().next());
        else if (!added.isEmpty()) batches(added, batch -> insertMany(regionId, batch));
        if (forgotten.size() == 1) delete(regionId, forgotten.iterator().next());
        else if (!forgotten.isEmpty()) batches(forgotten, batch -> deleteMany(regionId, batch));
    }

    private static void batches(Set<UUID> players, java.util.function.Consumer<List<UUID>> write) {
        List<UUID> ids = List.copyOf(players);
        for (int i = 0; i < ids.size(); i += 250) {
            write.accept(ids.subList(i, Math.min(i + 250, ids.size())));
        }
    }
}

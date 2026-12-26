package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.api.SignCache;
import io.github.md5sha256.realty.database.ChunkBounds;
import io.github.md5sha256.realty.database.Database;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Built before publishing a backend. Subsequently maintained on the server thread. */
public final class RegistryIndex {
    private final Map<SignCache.RegionKey, String> regions = new HashMap<>();
    private List<String> names;

    List<String> names() {
        if (names == null) names = regions.values().stream().distinct().sorted().toList();
        return names;
    }
    final SignCache signs = new SignCache();

    public static RegistryIndex load(Database db) {
        var index = new RegistryIndex();
        var all = List.of(new ChunkBounds(Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE));
        try (var session = db.openSession(true)) {
            for (var region : session.realtyRegionMapper().selectAll()) {
                index.add(region.worldGuardRegionId(), region.worldId());
            }
            for (var world : session.realtyWorldMapper().selectAll()) {
                for (var s : session.realtySignMapper().selectByChunks(world.worldId(), all)) {
                    index.signs.put(s.worldId(), s.blockX(), s.blockY(), s.blockZ(), s.realtyRegionId(),
                            s.worldGuardRegionId(), s.regionWorldId());
                }
            }
        }
        return index;
    }

    private SignCache.RegionKey key(String id, UUID world) {
        return new SignCache.RegionKey(id.toLowerCase(Locale.ROOT), world);
    }

    boolean contains(String id, UUID world) {
        return regions.containsKey(key(id, world));
    }

    void add(String id, UUID world) {
        regions.put(key(id, world), id);
        names = null;
    }

    void remove(String id, UUID world) {
        regions.remove(key(id, world));
        names = null;
        signs.removeRegion(id, world);
    }

    void rename(String id, String next, UUID world) {
        regions.remove(key(id, world));
        names = null;
        add(next, world);
        signs.renameRegion(id, next, world);
    }
}

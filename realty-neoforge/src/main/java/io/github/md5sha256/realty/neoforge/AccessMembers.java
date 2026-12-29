package io.github.md5sha256.realty.neoforge;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

/** Keep manual members intact and persist each phase once per plot. */
final class AccessMembers {
    private AccessMembers() {}

    @FunctionalInterface
    interface Save {
        void apply(Set<UUID> players) throws Exception;
    }

    static boolean apply(Set<UUID> current, Set<UUID> wanted, Set<UUID> recorded,
                         Save revoke, BiConsumer<Set<UUID>, Set<UUID>> record, Save grant) throws Exception {
        Set<UUID> add = new HashSet<>(wanted);
        add.removeAll(current);
        Set<UUID> forget = new HashSet<>(recorded);
        forget.removeAll(wanted);
        if (add.isEmpty() && forget.isEmpty()) return false;

        Set<UUID> remove = new HashSet<>(forget);
        remove.retainAll(current);
        // Never forget an unsaved revocation or grant access before the database commit.
        if (!remove.isEmpty()) revoke.apply(remove);
        record.accept(add, forget);
        if (!add.isEmpty()) grant.apply(add);
        return !remove.isEmpty() || !add.isEmpty();
    }
}

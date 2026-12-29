package io.github.md5sha256.realty.neoforge;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AccessMembersTest {
    private final UUID manual = UUID.randomUUID(), old = UUID.randomUUID(), absent = UUID.randomUUID();
    private final Set<UUID> add = Set.of(UUID.randomUUID(), UUID.randomUUID());

    @Test void mixedChangeSavesEachPhaseOnceAndPreservesManualGrants() throws Exception {
        var calls = new ArrayList<String>();
        assertTrue(AccessMembers.apply(Set.of(manual, old), add, Set.of(old, absent),
                ids -> { assertEquals(Set.of(old), ids); calls.add("remove"); },
                (added, forgotten) -> {
                    assertEquals(add, added);
                    assertEquals(Set.of(old, absent), forgotten);
                    calls.add("commit");
                },
                ids -> { assertEquals(add, ids); calls.add("grant"); }));
        assertEquals(List.of("remove", "commit", "grant"), calls);
    }

    @Test void failedSaveOrCommitStopsBeforeTheNextPhase() {
        assertThrows(IllegalStateException.class, () -> AccessMembers.apply(Set.of(old), add, Set.of(old),
                ids -> { throw new IllegalStateException(); }, (a, f) -> fail(), ids -> fail()));
        assertThrows(IllegalStateException.class, () -> AccessMembers.apply(Set.of(), add, Set.of(),
                ids -> fail(), (a, f) -> { throw new IllegalStateException(); }, ids -> fail()));
    }

    @Test void noWriteForStableMembersAndNoWorldSaveForAlreadyAbsentMember() throws Exception {
        assertFalse(AccessMembers.apply(add, add, add, ids -> fail(), (a, f) -> fail(), ids -> fail()));
        var forgotten = new ArrayList<UUID>();
        assertFalse(AccessMembers.apply(add, add, Set.of(absent), ids -> fail(),
                (a, f) -> forgotten.addAll(f), ids -> fail()));
        assertEquals(List.of(absent), forgotten);
    }
}

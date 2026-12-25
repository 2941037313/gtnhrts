package com.gtnhrts.rts.automation.interact.diag;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.world.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class WindowEvidenceBuilderTest {
    static final WorldPos POS = new WorldPos(0, new BlockPos(1, 2, 3));
    static final InteractionTarget TARGET = new InteractionTarget(POS, BlockFace.NORTH, "minecraft:chest",
            Set.of("container"), 4500L);
    static WindowIdentity identity(int windowId, long openSeq, int slotCount, String digest) {
        return new WindowIdentity(POS, "minecraft:chest", windowId, openSeq, slotCount, digest);
    }
    static WindowIdentity goodIdentity() { return identity(7, 3, 0, "layout-A"); }
    static Observation obs(long tick, Confidence confidence) { return new Observation(tick, 11L, "fixture", confidence); }
    static CursorView emptyCursor() { return new CursorView(null, 0); }
    static WindowSnapshot snapshot(WindowIdentity identity, boolean synced, CursorView cursor, Observation observation) {
        return new WindowSnapshot(identity, List.of(), cursor, synced, observation);
    }
    static WindowEvidence validEvidence(long tick) {
        WindowIdentity id = goodIdentity();
        return WindowEvidenceBuilder.build("s1", TARGET, id, snapshot(id, true, emptyCursor(), obs(tick, Confidence.CONFIRMED)),
                SessionState.CONFIRMED, null, null, tick);
    }
    @Test
    void mismatchListIsCompleteAndOrderedByFrozenIdentityChecks() {
        WindowIdentity expected = identity(7, 3, 0, "layout-A");
        WorldPos other = new WorldPos(0, new BlockPos(9, 9, 9));
        WindowIdentity actual = new WindowIdentity(other, "minecraft:furnace", 8, 4, 1, "layout-B");
        WindowEvidence evidence = WindowEvidenceBuilder.build("s1", TARGET, expected,
                snapshot(actual, true, emptyCursor(), obs(5, Confidence.CONFIRMED)), SessionState.CONFIRMED, null, null, 5);
        assertEquals(List.of(IdentityCheck.WINDOW_ID, IdentityCheck.TARGET, IdentityCheck.CONTAINER_TYPE,
                IdentityCheck.OPEN_SEQ, IdentityCheck.SLOT_COUNT, IdentityCheck.LAYOUT_DIGEST), evidence.mismatches());
        assertFalse(evidence.confirmed());
        assertFalse(evidence.cursorPresent());
        assertEquals(0, evidence.observedSlotCount());
        assertEquals(actual, evidence.actual());
        assertThrows(UnsupportedOperationException.class, () -> evidence.mismatches().clear());
    }
    @Test
    void missingOpeningUnsyncedAndClosedWindowsAreNotConfirmed() {
        WindowIdentity expected = identity(7, 3, 0, "layout-A");
        WindowEvidence missing = WindowEvidenceBuilder.build("s1", TARGET, expected, null, SessionState.CLOSING,
                emptyCursor(), obs(2, Confidence.OBSERVED), 2);
        assertNull(missing.actual()); assertFalse(missing.confirmed()); assertEquals(0, missing.observedSlotCount());
        assertEquals(6, missing.mismatches().size());
        assertEquals(emptyCursor(), missing.cursor());
        WindowEvidence unsynced = WindowEvidenceBuilder.build("s1", TARGET, expected,
                snapshot(expected, false, emptyCursor(), obs(2, Confidence.OBSERVED)), SessionState.CONFIRMED, null, null, 2);
        assertTrue(unsynced.mismatches().isEmpty()); assertFalse(unsynced.fullySynced()); assertFalse(unsynced.confirmed());
        for (SessionState bad : List.of(SessionState.OPENING, SessionState.FAILED, SessionState.CLOSED)) {
            WindowEvidence evidence = WindowEvidenceBuilder.build("s1", TARGET, expected,
                    snapshot(expected, true, emptyCursor(), obs(2, Confidence.CONFIRMED)), bad, null, null, 2);
            assertFalse(evidence.confirmed(), bad.name());
        }
        WindowEvidence good = validEvidence(7);
        assertTrue(good.confirmed());
        assertTrue(good.fullySynced());
        assertEquals(List.of(IdentityCheck.WINDOW_ID, IdentityCheck.TARGET, IdentityCheck.CONTAINER_TYPE,
                IdentityCheck.OPEN_SEQ, IdentityCheck.SLOT_COUNT, IdentityCheck.LAYOUT_DIGEST),
                WindowEvidenceBuilder.buildExpected("s1", TARGET, expected, SessionState.FAILED, emptyCursor(), obs(2, Confidence.OBSERVED), 2).mismatches());
    }
    @Test
    void explicitCursorAndObservationOverrideSnapshotFallbackAndEvidenceIsValueLike() {
        WindowIdentity expected = goodIdentity();
        Observation snapshotObs = obs(9, Confidence.OBSERVED);
        WindowEvidence fallback = WindowEvidenceBuilder.build("s1", TARGET, expected,
                snapshot(expected, true, new CursorView("token-secret", 5), snapshotObs), SessionState.CONFIRMED, null, null, 9);
        assertTrue(fallback.cursorPresent());
        assertEquals(5, fallback.cursor().count());
        assertEquals(snapshotObs, fallback.observation());
        Observation explicitObs = obs(10, Confidence.CONFIRMED);
        WindowEvidence overridden = WindowEvidenceBuilder.build("s1", TARGET, expected,
                snapshot(expected, true, new CursorView("token-secret", 5), snapshotObs), SessionState.CONFIRMED,
                emptyCursor(), explicitObs, 10);
        assertFalse(overridden.cursorPresent());
        assertEquals(explicitObs, overridden.observation());
        assertEquals("s1", overridden.sessionId());
        assertEquals(TARGET, overridden.target());
        assertThrows(IllegalArgumentException.class, () -> WindowEvidenceBuilder.build(" ", TARGET, expected, null,
                SessionState.CONFIRMED, emptyCursor(), explicitObs, 1));
        assertThrows(IllegalArgumentException.class, () -> WindowEvidenceBuilder.build("s1", TARGET, expected, null,
                SessionState.CONFIRMED, emptyCursor(), explicitObs, -1));
        assertThrows(NullPointerException.class, () -> WindowEvidenceBuilder.build("s1", null, expected, null,
                SessionState.CONFIRMED, emptyCursor(), explicitObs, 1));
    }
    @Test
    void evidenceRecordHoldsNoWindowSnapshotSlotListOrContainerReference() {
        List<String> components = Arrays.stream(WindowEvidence.class.getRecordComponents()).map(c -> c.getType().getSimpleName()).toList();
        assertFalse(components.contains("WindowSnapshot"));
        assertFalse(components.contains("WindowSlot"));
        assertFalse(components.stream().anyMatch(n -> n.contains("Container") || n.contains("List")));
        assertEquals(List.of("String", "InteractionTarget", "WindowIdentity", "WindowIdentity", "SessionState",
                "boolean", "CursorView", "int", "Observation"), components);
    }
}

package com.gtnhrts.rts.test.archcore.structure;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.archcore.structure.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class StructureMatcherTest {
    private static final StructureTemplate MINI = StructureSpecTest.mini();
    private static final StructureSpec SPEC = MINI.toSpec();

    @Test
    void matcherCountsMatchedOptionalMissingMissingMismatchAndUnknownByLocalCell() {
        Map<GridPos, CellObservation> obs = StructureSpecTest.allMatch(MINI);
        StructureMatcher.Match all = StructureMatcher.match(SPEC, StructureSpecTest.evidence(MINI, true, obs, true,
                StructureSpecTest.controller(com.gtnhrts.rts.api.world.TriState.YES, ControllerErrorKind.NONE, true, true, com.gtnhrts.rts.api.world.TriState.NO)));
        assertEquals(3, all.matched());
        assertEquals(0, all.missing());
        assertTrue(all.issues().isEmpty());
        obs.put(new GridPos(2, 0, 0), CellObservation.MISSING);
        StructureMatcher.Match optional = StructureMatcher.match(SPEC, StructureSpecTest.evidence(MINI, true, obs, true,
                StructureSpecTest.controller(com.gtnhrts.rts.api.world.TriState.YES, ControllerErrorKind.NONE, true, true, com.gtnhrts.rts.api.world.TriState.NO)));
        assertEquals(2, optional.matched());
        assertEquals(1, optional.optionalMissing());
        assertEquals(0, optional.missing());
        assertTrue(optional.issues().isEmpty());
        obs.put(new GridPos(2, 0, 0), CellObservation.MISMATCH);
        StructureMatcher.Match optionalWrong = StructureMatcher.match(SPEC, StructureSpecTest.evidence(MINI, true, obs, true,
                StructureSpecTest.controller(com.gtnhrts.rts.api.world.TriState.YES, ControllerErrorKind.NONE, true, true, com.gtnhrts.rts.api.world.TriState.NO)));
        assertEquals(1, optionalWrong.mismatched());
        assertEquals(StructureCodes.MISMATCH, optionalWrong.issues().get(0).code());
        assertEquals(new GridPos(102, 64, 200), optionalWrong.issues().get(0).worldPos());
    }

    @Test
    void unloadedOrUnobservedCellsAreUnknownNotMissingAndWrongOrientationIsMismatch() {
        Map<GridPos, CellObservation> obs = StructureSpecTest.allMatch(MINI);
        StructureMatcher.Match unloaded = StructureMatcher.match(SPEC, StructureSpecTest.evidence(MINI, false, obs, true,
                StructureSpecTest.controller(com.gtnhrts.rts.api.world.TriState.YES, ControllerErrorKind.NONE, true, true, com.gtnhrts.rts.api.world.TriState.NO)));
        assertEquals(3, unloaded.unknown());
        assertEquals(0, unloaded.missing());
        assertEquals(0, unloaded.mismatched());
        assertEquals(StructureCodes.UNLOADED, unloaded.issues().get(0).code());
        Map<GridPos, CellObservation> onlyTwo = new LinkedHashMap<>(obs);
        onlyTwo.remove(new GridPos(2, 0, 0));
        StructureMatcher.Match missingObservation = StructureMatcher.match(SPEC, StructureSpecTest.evidence(MINI, true, onlyTwo, true,
                StructureSpecTest.controller(com.gtnhrts.rts.api.world.TriState.YES, ControllerErrorKind.NONE, true, true, com.gtnhrts.rts.api.world.TriState.NO)));
        assertEquals(1, missingObservation.unknown());
        assertEquals(0, missingObservation.optionalMissing());
        assertTrue(missingObservation.issues().stream().anyMatch(i -> i.code().equals(StructureCodes.UNLOADED)
                && i.worldPos().equals(new GridPos(102, 64, 200))));
        StructureMatcher.Match orientation = StructureMatcher.match(SPEC, StructureSpecTest.evidence(MINI, true, obs, false,
                StructureSpecTest.controller(com.gtnhrts.rts.api.world.TriState.YES, ControllerErrorKind.NONE, true, true, com.gtnhrts.rts.api.world.TriState.NO)));
        assertEquals(1, orientation.mismatched());
        assertTrue(orientation.issues().stream().anyMatch(i -> i.code().equals(StructureCodes.MISMATCH) && i.detail().equals("orientation_mismatch")));
        // Evidence cells outside the template are never judged as missing/extra blocks.
        obs.put(new GridPos(9, 9, 9), CellObservation.MISMATCH);
        StructureMatcher.Match extra = StructureMatcher.match(SPEC, StructureSpecTest.evidence(MINI, true, obs, true,
                StructureSpecTest.controller(com.gtnhrts.rts.api.world.TriState.YES, ControllerErrorKind.NONE, true, true, com.gtnhrts.rts.api.world.TriState.NO)));
        assertEquals(0, extra.mismatched());
        assertEquals(3, extra.matched());
    }
}

package com.gtnhrts.rts.test.archcore.structure;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.archcore.structure.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class FormationStateTest {
    private static FormationResult eval(StructureTemplate t, Map<GridPos, CellObservation> obs, boolean loaded,
            boolean orientation, ControllerFacts controller, List<FormationIssue> scan) {
        FormationEvidence base = StructureSpecTest.evidence(t, loaded, obs, orientation, controller);
        FormationEvidence evidence = new FormationEvidence(t.templateId(), loaded, base.cells(), controller, orientation,
                scan, base.controllerWorld(), 7L, 42L);
        return FormationRules.evaluate(t, evidence);
    }

    @Test
    void formedRequiresAllWorldCellsMatchedReadableControllerAndFormedFlag() {
        StructureTemplate t = StructureSpecTest.mini();
        Map<GridPos, CellObservation> obs = StructureSpecTest.allMatch(t);
        ControllerFacts ok = StructureSpecTest.controller(TriState.YES, ControllerErrorKind.NONE, true, true, TriState.NO);
        FormationResult formed = eval(t, obs, true, true, ok, List.of());
        assertEquals(FormationState.FORMED, formed.state());
        assertEquals(new GridPos(100, 64, 200), formed.controllerWorld());
        assertTrue(formed.evidence().contains("template=test.mini"));
        assertTrue(formed.evidence().contains("revision=7"));
        assertTrue(formed.evidence().contains("tick=42"));
        assertTrue(formed.evidence().contains("result=FORMED"));
        assertTrue(formed.evidence().contains("formed=YES"));
        assertEquals(formed, eval(t, obs, true, true, ok, List.of()));
        // Maintenance due is report-only and does not hide structural FORMED.
        FormationResult maintenance = eval(t, obs, true, true,
                StructureSpecTest.controller(TriState.YES, ControllerErrorKind.MAINTENANCE, true, true, TriState.YES), List.of());
        assertEquals(FormationState.FORMED, maintenance.state());
        assertTrue(maintenance.evidence().contains("maintenance=YES"));
        // formedFlag=NO/UNKNOWN never becomes FORMED.
        FormationResult notFormed = eval(t, obs, true, true,
                StructureSpecTest.controller(TriState.NO, ControllerErrorKind.NONE, true, true, TriState.NO), List.of());
        assertEquals(FormationState.INCOMPLETE, notFormed.state());
        assertEquals(StructureCodes.MISSING, notFormed.issues().get(0).code());
        FormationResult unknownFlag = eval(t, obs, true, true,
                StructureSpecTest.controller(TriState.UNKNOWN, ControllerErrorKind.NONE, true, true, TriState.NO), List.of());
        assertEquals(FormationState.UNKNOWN, unknownFlag.state());
        assertEquals(StructureCodes.UNREADABLE, unknownFlag.issues().get(0).code());
    }

    @Test
    void unknownChunksAndCellsWinOverMissingOrMismatchAndNeverCacheSuccess() {
        StructureTemplate t = StructureSpecTest.mini();
        Map<GridPos, CellObservation> obs = StructureSpecTest.allMatch(t);
        ControllerFacts ok = StructureSpecTest.controller(TriState.YES, ControllerErrorKind.NONE, true, true, TriState.NO);
        FormationResult unloaded = eval(t, obs, false, true, ok, List.of());
        assertEquals(FormationState.UNKNOWN, unloaded.state());
        assertEquals(StructureCodes.UNLOADED, unloaded.issues().get(0).code());
        assertTrue(unloaded.evidence().contains("result=UNKNOWN:016"));
        obs.put(new GridPos(1, 0, 0), CellObservation.MISSING);
        obs.put(new GridPos(2, 0, 0), CellObservation.UNKNOWN);
        FormationResult unknown = eval(t, obs, true, true, ok, List.of());
        assertEquals(FormationState.UNKNOWN, unknown.state());
        assertTrue(unknown.issues().stream().anyMatch(i -> i.code().equals(StructureCodes.UNLOADED)));
        assertTrue(unknown.evidence().contains("result=UNKNOWN:016"));
        obs.put(new GridPos(2, 0, 0), CellObservation.MATCH);
        FormationResult missing = eval(t, obs, true, true, ok, List.of());
        assertEquals(FormationState.INCOMPLETE, missing.state());
        assertEquals(StructureCodes.MISSING, missing.issues().get(0).code());
        // No caching: same stored object sequence re-evaluated after changing evidence yields the new state.
        obs.put(new GridPos(1, 0, 0), CellObservation.MATCH);
        FormationResult recovered = eval(t, obs, true, true, ok, List.of());
        assertEquals(FormationState.FORMED, recovered.state());
    }

    @Test
    void mismatchesOrientationAndControllerErrorsMapToIncompleteOrUnknown() {
        StructureTemplate t = StructureSpecTest.mini();
        Map<GridPos, CellObservation> obs = StructureSpecTest.allMatch(t);
        ControllerFacts ok = StructureSpecTest.controller(TriState.YES, ControllerErrorKind.NONE, true, true, TriState.NO);
        FormationResult wrongBlock = eval(t, obs, true, true,
                StructureSpecTest.controller(TriState.NO, ControllerErrorKind.STRUCTURE_MISMATCH, true, true, TriState.NO), List.of());
        assertEquals(FormationState.INCOMPLETE, wrongBlock.state());
        obs.put(new GridPos(1, 0, 0), CellObservation.MISMATCH);
        FormationResult mismatch = eval(t, obs, true, true, ok, List.of());
        assertEquals(FormationState.INCOMPLETE, mismatch.state());
        assertEquals(StructureCodes.MISMATCH, mismatch.issues().get(0).code());
        FormationResult orientation = eval(t, StructureSpecTest.allMatch(t), true, false, ok, List.of());
        assertEquals(FormationState.INCOMPLETE, orientation.state());
        assertEquals(StructureCodes.MISMATCH, orientation.issues().get(0).code());
        assertEquals(StructureCodes.MISSING, eval(t, StructureSpecTest.allMatch(t), true, true,
                StructureSpecTest.controller(TriState.NO, ControllerErrorKind.STRUCTURE_MISSING, true, true, TriState.NO), List.of()).issues().get(0).code());
        for (ControllerFacts bad : List.of(
                StructureSpecTest.controller(TriState.YES, ControllerErrorKind.NONE, false, true, TriState.NO),
                StructureSpecTest.controller(TriState.YES, ControllerErrorKind.NONE, true, false, TriState.NO),
                StructureSpecTest.controller(TriState.YES, ControllerErrorKind.UNSUPPORTED, true, false, TriState.NO),
                StructureSpecTest.controller(TriState.YES, ControllerErrorKind.UNKNOWN, true, true, TriState.NO))) {
            FormationResult r = eval(t, StructureSpecTest.allMatch(t), true, true, bad, List.of());
            assertEquals(FormationState.UNKNOWN, r.state());
            assertEquals(StructureCodes.UNREADABLE, r.issues().get(0).code());
        }
        FormationResult scanUnknown = eval(t, StructureSpecTest.allMatch(t), true, true, ok,
                List.of(new FormationIssue(StructureCodes.UNLOADED, new GridPos(100, 64, 200), "scan_unreadable")));
        assertEquals(FormationState.UNKNOWN, scanUnknown.state());
        FormationResult scanMismatch = eval(t, StructureSpecTest.allMatch(t), true, true, ok,
                List.of(new FormationIssue(StructureCodes.MISMATCH, new GridPos(100, 64, 200), "scan_mismatch")));
        assertEquals(FormationState.INCOMPLETE, scanMismatch.state());
        assertEquals(StructureCodes.MISMATCH, scanMismatch.issues().get(0).code());
        FormationResult variable = FormationRules.evaluate(BuiltinTemplates.variableSmeltery(),
                StructureSpecTest.evidence(t, true, StructureSpecTest.allMatch(t), true, ok));
        assertEquals(FormationState.UNKNOWN, variable.state());
        assertEquals(StructureCodes.UNREADABLE, variable.issues().get(0).code());
    }
}

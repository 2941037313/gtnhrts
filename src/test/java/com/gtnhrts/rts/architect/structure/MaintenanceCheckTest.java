package com.gtnhrts.rts.architect.structure;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.archcore.structure.*;
import java.util.List;
import org.junit.jupiter.api.Test;

final class MaintenanceCheckTest {
    private static StructureTemplate ebf() {
        return StructureTemplateRegistry.builtin().byId(BuiltinTemplates.GT_EBF).orElseThrow();
    }
    private static GtControllerState state(TriState formed, TriState due, List<String> problems) {
        return new GtControllerState("gt.ebf", true, true, formed, ControllerErrorKind.NONE, 0, due, problems, "5.09.46.0", false);
    }
    @Test
    void maintenanceOkDueUnknownAndModeNoneAreIndependentOfFormationTriState() {
        StructureTemplate t = ebf();
        MaintenanceReport ok = MaintenanceChecker.check(state(TriState.YES, TriState.NO, List.of()), t);
        assertEquals(MaintenanceState.OK, ok.state());
        assertTrue(ok.usable());
        assertTrue(ok.issues().isEmpty());
        assertTrue(ok.evidence().contains("template=gt.ebf"));
        MaintenanceReport dueFlag = MaintenanceChecker.check(state(TriState.YES, TriState.YES, List.of()), t);
        assertEquals(MaintenanceState.DUE, dueFlag.state());
        assertFalse(dueFlag.usable());
        assertTrue(dueFlag.issues().stream().anyMatch(i -> i.code().equals(StructureCodes.MAINTENANCE_DUE)));
        MaintenanceReport dueProblems = MaintenanceChecker.check(state(TriState.YES, TriState.NO, List.of("rotor")), t);
        assertEquals(MaintenanceState.DUE, dueProblems.state());
        assertEquals(StructureCodes.MAINTENANCE_DUE, dueProblems.issues().get(0).code());
    }
    @Test
    void unreadableUnsupportedUnformedOrUnknownDueYieldMaintenanceUnknown011() {
        StructureTemplate t = ebf();
        GtControllerState base = state(TriState.YES, TriState.NO, List.of());
        for (GtControllerState c : List.of(
                new GtControllerState("gt.ebf", false, true, TriState.YES, ControllerErrorKind.NONE, 0, TriState.NO, List.of(), "5.09.46.0", false),
                new GtControllerState("gt.ebf", true, false, TriState.YES, ControllerErrorKind.NONE, 0, TriState.NO, List.of(), "5.09.46.0", false),
                state(TriState.NO, TriState.NO, List.of()), state(TriState.UNKNOWN, TriState.NO, List.of()),
                state(TriState.YES, TriState.UNKNOWN, List.of()))) {
            MaintenanceReport report = MaintenanceChecker.check(c, t);
            assertEquals(MaintenanceState.UNKNOWN, report.state());
            assertTrue(report.issues().stream().anyMatch(i -> i.code().equals(StructureCodes.MAINTENANCE_UNKNOWN)));
            assertFalse(report.usable());
        }
        assertEquals(MaintenanceState.UNKNOWN, MaintenanceChecker.check(null, t).state());
        assertEquals(MaintenanceState.UNKNOWN, MaintenanceChecker.check(base, null).state());
        assertEquals(MaintenanceState.UNKNOWN, MaintenanceChecker.check(base, BuiltinTemplates.variableSmeltery()).state());
        // maintenanceMode=NONE suppresses due reporting only when controller is readable/supported/formed.
        assertEquals(MaintenanceState.OK, MaintenanceChecker.check(state(TriState.YES, TriState.YES, List.of("ignored")), t, true).state());
        assertEquals(MaintenanceState.UNKNOWN, MaintenanceChecker.check(state(TriState.NO, TriState.YES, List.of()), t, true).state());
    }
}

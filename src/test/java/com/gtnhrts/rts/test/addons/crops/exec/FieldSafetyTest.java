package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.crops.exec.*;
import com.gtnhrts.rts.addons.crops.model.CropSpeciesId;
import com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures;
import com.gtnhrts.rts.api.core.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class FieldSafetyTest {
    @Test
    void siteVerifierClassifiesAllFiveFactsAndNeverTreatsUnknownAsOk() {
        CropWorldActions.CellObservation ok = CropExecTestSupport.cell("0:1,64,1").build();
        FieldSiteVerifier.Report all = FieldSiteVerifier.verify(new CropWorldActions.FieldInspection("field-1",
                true, true, List.of(ok), ToolDurabilityGuard.ToolState.none(), 0, 1L, 1L));
        assertTrue(all.allOk());
        assertFalse(all.hasUnknown());
        assertEquals(List.of("soil", "water", "light", "keyBlock", "obstruction"), new ArrayList<>(all.checks().keySet()));
        for (String key : all.checks().keySet()) assertEquals(FieldSiteVerifier.Fact.OK, all.checks().get(key));

        CropWorldActions.CellObservation missing = CropExecTestSupport.cell("0:1,64,1")
                .soil(false).light(false).build();
        FieldSiteVerifier.Report m = FieldSiteVerifier.verify(new CropWorldActions.FieldInspection("field-1", true,
                true, List.of(missing), ToolDurabilityGuard.ToolState.none(), 0, 1L, 1L));
        assertFalse(m.allOk());
        assertFalse(m.hasUnknown());
        assertTrue(m.missing().containsAll(List.of("soil", "light")));
        assertEquals(FieldSiteVerifier.Fact.MISSING, m.checks().get("soil"));

        CropWorldActions.CellObservation unknown = CropExecTestSupport.cell("0:1,64,1").loaded(false).build();
        FieldSiteVerifier.Report u = FieldSiteVerifier.verify(new CropWorldActions.FieldInspection("field-1", true,
                true, List.of(ok, unknown), ToolDurabilityGuard.ToolState.none(), 0, 1L, 1L));
        assertTrue(u.hasUnknown(), "unknown cell cannot be hidden by another valid cell");
        for (FieldSiteVerifier.Fact f : u.checks().values()) assertEquals(FieldSiteVerifier.Fact.UNKNOWN, f);
        assertFalse(u.allOk());
    }
    @Test
    void obstructionIsExplicitMissingRepairNotUnknown() {
        CropWorldActions.CellObservation blocked = CropExecTestSupport.cell("0:1,64,1").obstruction(true).build();
        FieldSiteVerifier.Report r = FieldSiteVerifier.verify(new CropWorldActions.FieldInspection("field-1", true,
                true, List.of(blocked), ToolDurabilityGuard.ToolState.none(), 0, 1L, 1L));
        assertEquals(FieldSiteVerifier.Fact.MISSING, r.checks().get("obstruction"));
        assertTrue(r.missing().contains("obstruction"));
        assertEquals(List.of("obstruction"), r.missing());
    }
    @Test
    void safetyPriorityUnsafeDominatesBlockedAndBlockedDominatesReady() {
        CropExecTestSupport.Fixture f = new CropExecTestSupport.Fixture(CropExecKinds.CLEAR);
        CropExecArgs args = f.world.lastArgs != null ? f.world.lastArgs : CropExecArgs.parse(CropExecKinds.CLEAR,
                Map.of("fieldId", "field-1", "pos", "0:1,64,1", "reason", "replant", "allowShovel", "true"));
        CropWorldActions.CellObservation valid = CropExecTestSupport.cell("0:1,64,1").build();
        CropWorldActions.FieldInspection ready = new CropWorldActions.FieldInspection("field-1", true, true,
                List.of(valid), ToolDurabilityGuard.ToolState.none(), 0, 1L, 1L);
        assertEquals(CropExecSafety.Level.READY, CropExecSafety.assess(ready, args).level());

        CropWorldActions.FieldInspection protectedCell = new CropWorldActions.FieldInspection("field-1", true, true,
                List.of(CropExecTestSupport.cell("0:1,64,1").building(true).danger(true).build()),
                ToolDurabilityGuard.ToolState.none(), 0, 1L, 1L);
        CropExecSafety.Verdict unsafe = CropExecSafety.assess(protectedCell, args);
        assertEquals(CropExecSafety.Level.UNSAFE, unsafe.level(), "UNSAFE outranks BUILDING/BLOCKED");
        assertEquals(CropExecDiagnostics.DANGEROUS_SITE, unsafe.code());

        CropWorldActions.FieldInspection building = new CropWorldActions.FieldInspection("field-1", true, true,
                List.of(CropExecTestSupport.cell("0:1,64,1").building(true).build()),
                ToolDurabilityGuard.ToolState.none(), 0, 1L, 1L);
        assertEquals(CropExecSafety.Level.BLOCKED, CropExecSafety.assess(building, args).level());
        assertEquals(CropExecDiagnostics.NOT_PLANNED_TARGET, CropExecSafety.assess(building, args).code());

        CropWorldActions.FieldInspection display = new CropWorldActions.FieldInspection("field-1", true, true,
                List.of(CropExecTestSupport.cell("0:1,64,1").displayCrop(true).build()),
                ToolDurabilityGuard.ToolState.none(), 0, 1L, 1L);
        assertEquals(CropExecSafety.Level.BLOCKED, CropExecSafety.assess(display, args).level());
        CropWorldActions.FieldInspection occupied = new CropWorldActions.FieldInspection("field-1", true, true,
                List.of(CropExecTestSupport.cell("0:1,64,1").other(true).build()),
                ToolDurabilityGuard.ToolState.none(), 0, 1L, 1L);
        assertEquals(CropExecSafety.Level.BLOCKED, CropExecSafety.assess(occupied, args).level());
    }
    @Test
    void unloadedNoStandingReachOrMissingInspectionFailSafe104Or106() {
        CropExecTestSupport.Fixture f = new CropExecTestSupport.Fixture(CropExecKinds.CLEAR);
        CropExecArgs args = CropExecArgs.parse(CropExecKinds.CLEAR, Map.of("fieldId", "field-1",
                "pos", "0:1,64,1", "reason", "replant", "allowShovel", "true"));
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, CropExecSafety.assess(null, args).code());
        for (CropWorldActions.FieldInspection inspection : List.of(
                new CropWorldActions.FieldInspection("field-1", true, false,
                        List.of(CropExecTestSupport.cell("0:1,64,1").build()), ToolDurabilityGuard.ToolState.none(), 0, 1, 1),
                new CropWorldActions.FieldInspection("field-1", true, true,
                        List.of(CropExecTestSupport.cell("0:1,64,1").standing(false).build()), ToolDurabilityGuard.ToolState.none(), 0, 1, 1),
                new CropWorldActions.FieldInspection("field-1", true, true,
                        List.of(CropExecTestSupport.cell("0:1,64,1").reach(false).build()), ToolDurabilityGuard.ToolState.none(), 0, 1, 1),
                new CropWorldActions.FieldInspection("field-1", true, true,
                        List.of(CropExecTestSupport.cell("0:1,64,1").loaded(false).build()), ToolDurabilityGuard.ToolState.none(), 0, 1, 1))) {
            assertEquals(CropExecDiagnostics.DANGEROUS_SITE, CropExecSafety.assess(inspection, args).code());
        }
    }
    @Test
    void strictArgsAndFiveHandlerKindsRejectMissingUnknownIllegalValues() {
        assertEquals(5, CropExecKinds.handlers().size());
        assertEquals(5, CropExecKinds.handlers().stream().map(InstructionHandler::kind).distinct().count());
        assertTrue(CropExecKinds.ARG_KEYS.containsAll(List.of("fieldId", "origin", "radius", "requirementSet",
                "pos", "seedToken", "parentSlot", "expectedSpecies", "collectTo", "reason", "allowShovel")));
        assertEquals(14, CropExecKinds.EVIDENCE_KEYS.size());
        assertThrows(IllegalArgumentException.class, () -> CropExecArgs.parse("crops.unknown", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> CropExecArgs.parse(CropExecKinds.BUILD_FIELD,
                Map.of("fieldId", "field-1", "origin", "0:0,64,0", "radius", "4", "requirementSet", "req")));
        assertThrows(IllegalArgumentException.class, () -> CropExecArgs.parse(CropExecKinds.CLEAR,
                Map.of("fieldId", "field-1", "pos", "0:1,64,1", "reason", "replant", "allowShovel", "yes")));
        assertThrows(IllegalArgumentException.class, () -> CropExecArgs.parse(CropExecKinds.HARVEST,
                Map.of("fieldId", "field-1", "pos", "0:1,64,1", "expectedSpecies", "test:tomato")));
        CropExecArgs valid = CropExecArgs.parse(CropExecKinds.PLANT, Map.of("fieldId", "field-1",
                "pos", "0:1,64,1", "seedToken", "i:3:abc:0:0:", "expectedSpecies", "test:tomato"));
        assertEquals(CropSpeciesId.parse("test:tomato"), valid.expectedSpecies());
        assertEquals(CropExecKinds.PLANT, valid.kind());
        assertEquals("rts.crops.exec.toolDurability", CropExecDiagnostics.messageKey("RTS-CROPS-105"));
        assertEquals("RTS-CROPS-108", CropExecDiagnostics.LAST_SOURCE_PROTECTED);
        assertTrue(CropExecDiagnostics.failed(CropExecTestSupport.IID, "RTS-CROPS-105",
                new CropExecEvidence().set(CropExecEvidence.CHECKED, "x"), 1L).messageKey()
                .equals("rts.crops.exec.toolDurability"));
    }
}

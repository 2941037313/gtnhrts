package com.gtnhrts.rts.architect.build.diag;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.architect.build.place.PlacementReceipt;
import com.gtnhrts.rts.architect.build.place.PlacementOutcome;
import java.util.*;
import org.junit.jupiter.api.Test;

final class BuildAcceptanceReportTest {
    @Test
    void readbackAloneIsNotReceiptCompletionAndConfirmedMatchingCellsAreAcceptedOnlyWhenComplete() {
        BuildPlan plan = DiagFixtures.plan("p-accept", 7L, DiagFixtures.cell(1));
        BuildCell:
        {
            DiagFixtures.World world = new DiagFixtures.World().expect(plan);
            BuildDiagnosticSnapshot readOnly = DiagFixtures.diagnose(plan,
                    DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), world, List.of(), List.of());
            assertEquals(0, readOnly.progress().matched(), "read-back without confirmed receipt is not completed");
            assertEquals(1, readOnly.progress().remaining());
            assertFalse(readOnly.acceptance().accepted());
            assertEquals(BuildAcceptanceReport.Outcome.INCOMPLETE, readOnly.acceptance().outcome());
            assertTrue(readOnly.findings().isEmpty(), "readback matches, so there is no defect finding");

            PlacementCell cell = plan.steps().get(0).cells().get(0);
            PlacementReceipt receipt = DiagFixtures.receipt(plan, cell, PlacementOutcome.APPLIED, 0);
            BuildDiagnosticSnapshot complete = DiagFixtures.diagnose(plan,
                    DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), world, List.of(receipt), List.of());
            assertEquals(1, complete.progress().matched());
            assertEquals(0, complete.progress().remaining());
            assertTrue(complete.findings().isEmpty(), complete.findings().toString());
            assertFalse(complete.acceptance().formation().isPresent(), "no multiblock verifier means no invented FORMED");
            assertTrue(complete.acceptance().accepted(), complete.acceptance().toString());
            assertEquals(BuildAcceptanceReport.Outcome.ACCEPTED, complete.acceptance().outcome());
            assertEquals(plan.planHash(), complete.acceptance().planHash());
            assertEquals(7L, complete.acceptance().worldRevision());
            assertEquals(0, world.writes, "acceptance never mutates world");
        }
    }
    @Test
    void placedAndProjectionDoneNeverSubstituteForInjectedFormationFormed() {
        BuildPlan plan = DiagFixtures.plan("p-formed", 7L, DiagFixtures.cell(1));
        DiagFixtures.World world = new DiagFixtures.World().expect(plan);
        PlacementReceipt receipt = DiagFixtures.receipt(plan, plan.steps().get(0).cells().get(0),
                PlacementOutcome.APPLIED, 0);
        List<StructureSpec> structures = DiagFixtures.structures();
        for (FormationState state : List.of(FormationState.INCOMPLETE, FormationState.UNKNOWN)) {
            BuildDiagnosticSnapshot s = DiagFixtures.diagnose(plan,
                    DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), world,
                    DiagFixtures.formation(state), List.of(receipt), structures, List.of());
            assertEquals(1, s.progress().matched(), "all cells can be placed without being formed");
            assertEquals(0, s.progress().remaining());
            assertEquals(Optional.of(state), s.acceptance().formation());
            assertFalse(s.acceptance().accepted(), state.toString());
            assertEquals(state == FormationState.INCOMPLETE ? BuildAcceptanceReport.Outcome.INCOMPLETE
                    : BuildAcceptanceReport.Outcome.UNKNOWN, s.acceptance().outcome());
            assertFalse(s.findings().isEmpty());
        }
        BuildDiagnosticSnapshot formed = DiagFixtures.diagnose(plan,
                DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), world,
                DiagFixtures.formation(FormationState.FORMED), List.of(receipt), structures, List.of());
        assertEquals(Optional.of(FormationState.FORMED), formed.acceptance().formation());
        assertTrue(formed.acceptance().accepted(), formed.acceptance().toString());
        assertEquals(0, world.writes);
    }
    @Test
    void unreadableControllerOrThrowingVerifierIsUnknown014AndNeverCachedSuccess() {
        BuildPlan plan = DiagFixtures.plan("p-unknown", 7L, DiagFixtures.cell(1));
        DiagFixtures.World world = new DiagFixtures.World().expect(plan);
        PlacementReceipt receipt = DiagFixtures.receipt(plan, plan.steps().get(0).cells().get(0),
                PlacementOutcome.APPLIED, 0);
        FormationVerifier thrower = (spec, site, copy, view) -> { throw new IllegalStateException("secret-host-error"); };
        BuildDiagnosticSnapshot unavailable = DiagFixtures.diagnose(plan,
                DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), world, thrower, List.of(receipt),
                DiagFixtures.structures(), List.of());
        assertEquals(BuildAcceptanceReport.Outcome.UNKNOWN, unavailable.acceptance().outcome());
        assertFalse(unavailable.acceptance().accepted());
        assertTrue(unavailable.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-014")));
        assertFalse(unavailable.acceptance().toString().contains("secret-host-error"));

        world.unsupported = true;
        BuildDiagnosticSnapshot unreadable = DiagFixtures.diagnose(plan,
                DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), world, List.of(), List.of());
        assertEquals(0, unreadable.progress().matched());
        assertTrue(unreadable.findings().stream().anyMatch(f -> f.kind() == BuildFindingKind.UNVERIFIED
                && f.code().equals("RTS-BLD-014")));
        assertFalse(unreadable.acceptance().accepted());
        assertEquals(BuildAcceptanceReport.Outcome.UNKNOWN, unreadable.acceptance().outcome());
    }
    @Test
    void deterministicEvidenceContainsOnlySafeIdentityStateNotSecretsOrInventory() {
        BuildPlan plan = DiagFixtures.plan("p-private", 7L,
                DiagFixtures.cellWithConfig(1, Map.of("orientation", "north", "networkPassword", "TOPSECRET")));
        DiagFixtures.World world = new DiagFixtures.World().expect(plan).orient(new GridPos(1, 0, 0), "north");
        BuildDiagnosticSnapshot one = DiagFixtures.diagnose(plan,
                DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), world, List.of(), List.of());
        BuildDiagnosticSnapshot two = DiagFixtures.diagnose(plan,
                DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), world, List.of(), List.of());
        assertEquals(one, two);
        String rendered = one.toString();
        assertFalse(rendered.contains("TOPSECRET"));
        assertFalse(rendered.contains("networkPassword=TOPSECRET"));
        assertTrue(one.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-014")
                && f.expected().equals("config:networkPassword")), "unreadable expected config is unknown not success");
        for (BuildFinding f : one.findings()) {
            assertEquals(one.evidence().worldRevision(), f.evidence().revision());
            assertEquals(7L, f.evidence().tick());
            assertFalse(f.evidence().toString().contains("TOPSECRET"));
        }
        assertTrue(one.evidence().refs().stream().noneMatch(r -> r.contains("TOPSECRET")));
        assertEquals(BuildDiagCodeMap.all().size(), 14);
        assertEquals(BuildFindingKind.ORIENTATION, BuildDiagCodeMap.mapping("RTS-BLD-013").kind());
        assertEquals(com.gtnhrts.rts.api.blueprint.Severity.BLOCKER,
                BuildDiagCodeMap.mapping("RTS-BLD-035").severity());
        assertThrows(IllegalArgumentException.class, () -> BuildDiagCodeMap.mapping("RTS-BLD-999"));
    }
}

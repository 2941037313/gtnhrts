package com.gtnhrts.rts.architect.build.diag;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.architect.build.place.PlacementOutcome;
import com.gtnhrts.rts.architect.build.place.PlacementReceipt;
import java.util.*;
import org.junit.jupiter.api.Test;

final class BuildRepairSuggestionTest {
    @Test
    void partialCompletionReportsMatchedAndRemainingThenAdvisesOnlyDamagedCells() {
        BuildPlan plan = DiagFixtures.planTwoSteps("p-partial", 7L);
        DiagFixtures.World world = new DiagFixtures.World().expect(plan)
                .replace(new GridPos(1, 0, 0), new BlockIdentity("test:other", 2, null));
        PlacementCell completed = plan.steps().get(0).cells().get(0);
        PlacementReceipt receipt = DiagFixtures.receipt(plan, completed, PlacementOutcome.APPLIED, 0);
        BuildDiagnosticSnapshot s = DiagFixtures.diagnose(plan,
                DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), world, List.of(receipt), List.of());
        assertEquals(2, s.progress().totalSteps());
        assertEquals(2, s.progress().totalCells());
        assertEquals(1, s.progress().completed());
        assertEquals(1, s.progress().matched());
        assertEquals(1, s.progress().remaining());
        assertFalse(s.progress().stale());
        assertFalse(s.acceptance().accepted());
        assertEquals(BuildAcceptanceReport.Outcome.INCOMPLETE, s.acceptance().outcome());
        assertEquals(1, s.repairSuggestions().size());
        BuildRepairSuggestion suggestion = s.repairSuggestions().get(0);
        assertEquals("order-1", suggestion.sourceOrderId());
        assertEquals(List.of("RTS-BLD-019"), suggestion.codes());
        assertEquals(1, suggestion.cells().size());
        RepairCell repair = suggestion.cells().get(0);
        assertEquals(new GridPos(1, 0, 0), repair.pos());
        assertEquals(new BlockIdentity("test:other", 2, null), repair.expectedNow());
        assertEquals(new BlockIdentity("test:block", 0, null), repair.desiredAfter());
        assertFalse(suggestion.executable());
        assertEquals(0, world.writes, "suggestion does not auto-rollback or execute");
    }
    @Test
    void orientationSuggestionCarriesRelatedCodeEvenWhenIdentityItselfMatches() {
        BuildPlan plan = DiagFixtures.plan("p-reorient", 7L,
                DiagFixtures.cellWithConfig(1, Map.of("orientation", "north")));
        DiagFixtures.World world = new DiagFixtures.World().expect(plan).orient(new GridPos(1, 0, 0), "south");
        BuildDiagnosticSnapshot s = DiagFixtures.diagnose(plan,
                DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), world, List.of(), List.of());
        BuildRepairSuggestion suggestion = s.repairSuggestions().get(0);
        assertEquals(List.of("RTS-BLD-013"), suggestion.codes());
        RepairCell repair = suggestion.cells().get(0);
        assertEquals(new BlockIdentity("test:block", 0, null), repair.expectedNow());
        assertEquals(new BlockIdentity("test:block", 0, null), repair.desiredAfter());
        assertFalse(s.acceptance().accepted());
        assertEquals(0, world.writes);
    }
    @Test
    void irreversibleDemolitionEvidenceIsReported020ButNeverTurnsIntoAutomaticRollback() {
        BuildPlan plan = DiagFixtures.plan("p-demolished", 7L, DiagFixtures.cell(1));
        DiagFixtures.World world = new DiagFixtures.World().expect(plan);
        PlacementReceipt receipt = DiagFixtures.receipt(plan, plan.steps().get(0).cells().get(0),
                PlacementOutcome.APPLIED, 0);
        BuildFinding demolished = BuildFinding.of("RTS-BLD-020", 0, Optional.of(new GridPos(1, 0, 0)),
                "original-block", "demolished", "demolition-not-reversible", DiagFixtures.evidence("demolition"));
        BuildDiagnosticSnapshot s = DiagFixtures.diagnose(plan,
                DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), world,
                DiagFixtures.noFormation(), List.of(receipt), List.of(), List.of(demolished));
        assertTrue(s.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-020")));
        assertFalse(s.acceptance().accepted());
        assertTrue(s.repairSuggestions().isEmpty(), "demolished originals are not replayed/rolled back automatically");
        assertFalse(BuildDiagCodeMap.mapping("RTS-BLD-020").repairable());
    }
    @Test
    void repairCellsAreDeduplicatedAndSortedByCoordinatesNotMapOrReceiptOrder() {
        BuildPlan plan = DiagFixtures.plan("p-sorted", 7L,
                DiagFixtures.cell(3), DiagFixtures.cell(1), DiagFixtures.cell(2));
        BuildDiagnosticSnapshot s = DiagFixtures.diagnose(plan,
                DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), new DiagFixtures.World().airEverywhere(),
                List.of(), List.of());
        assertEquals(List.of("RTS-BLD-012"), s.findings().stream().map(BuildFinding::code).distinct().toList());
        assertEquals(1, s.repairSuggestions().size(), "one advice set with deduplicated ordered repair cells");
        assertEquals(3, s.repairSuggestions().get(0).cells().size());
        List<GridPos> positions = s.repairSuggestions().get(0).cells().stream().map(RepairCell::pos).toList();
        assertEquals(List.of(new GridPos(1, 0, 0), new GridPos(2, 0, 0), new GridPos(3, 0, 0)), positions);
        for (int i = 1; i < positions.size(); i++) {
            assertTrue(compare(positions.get(i - 1), positions.get(i)) < 0);
        }
        assertEquals(3, s.repairSuggestions().get(0).cells().size());
        assertEquals(3, s.progress().remaining());
        assertEquals(0, s.progress().matched());
    }
    private static int compare(GridPos a, GridPos b) {
        int v = Integer.compare(a.x(), b.x()); if (v != 0) return v;
        v = Integer.compare(a.y(), b.y()); if (v != 0) return v; return Integer.compare(a.z(), b.z());
    }
}

package com.gtnhrts.rts.architect.build.diag;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;
import org.junit.jupiter.api.Test;

final class BuildProgressTest {
    @Test
    void onlyConfirmedReceiptPlusReadbackCountsOnceAndOptimisticOrWrongRevisionNeverCounts() {
        BuildPlan plan = DiagFixtures.planTwoSteps("p-progress", 7L);
        BuildProgressTracker tracker = new BuildProgressTracker(plan);
        GridPos first = new GridPos(2, 0, 0), second = new GridPos(1, 0, 0);
        List<BuildProgressTracker.Confirmation> confirmations = List.of(
                new BuildProgressTracker.Confirmation(BuildProgressTracker.ConfirmationSource.P090, "r1", first, 0,
                        true, true, 7L),
                new BuildProgressTracker.Confirmation(BuildProgressTracker.ConfirmationSource.P090, "r1-duplicate",
                        first, 0, true, true, 7L),
                new BuildProgressTracker.Confirmation(BuildProgressTracker.ConfirmationSource.INSTRUCTION, "r2-sent",
                        second, 1, true, false, 7L),
                new BuildProgressTracker.Confirmation(BuildProgressTracker.ConfirmationSource.PLACEMENT,
                        "r3-optimistic", second, 1, false, true, 7L),
                new BuildProgressTracker.Confirmation(BuildProgressTracker.ConfirmationSource.PLACEMENT,
                        "r4-old-rev", second, 1, true, true, 6L));
        BuildProgress p = tracker.update(7L, 9L, confirmations, Set.of(second), Set.of());
        assertEquals(plan.planId(), p.planId());
        assertEquals(plan.planHash(), p.planHash());
        assertEquals(2, p.totalSteps());
        assertEquals(2, p.totalCells());
        assertEquals(1, p.completed());
        assertEquals(1, p.matched());
        assertEquals(1, p.remaining());
        assertEquals(1, p.blocked());
        assertEquals(0, p.failed());
        assertFalse(p.stale());
        assertEquals(7L, p.revision());
        assertEquals(9L, p.tick());
        assertEquals(1, tracker.matchedCount(), "same cell receipt is not double-counted");
        BuildProgress again = tracker.update(7L, 10L, confirmations, Set.of(second), Set.of());
        assertEquals(1, again.matched());
        assertEquals(10L, again.tick());
    }
    @Test
    void worldRevisionChangeIsStale035AndRecalculatesRemainingWithoutOldMatchedCells() {
        BuildPlan plan = DiagFixtures.planTwoSteps("p-stale", 7L);
        BuildProgressTracker tracker = new BuildProgressTracker(plan);
        GridPos pos = new GridPos(2, 0, 0);
        BuildProgressTracker.Confirmation c = new BuildProgressTracker.Confirmation(
                BuildProgressTracker.ConfirmationSource.P090, "r1", pos, 0, true, true, 7L);
        assertEquals(1, tracker.update(7L, 1L, List.of(c), Set.of(), Set.of()).matched());
        BuildProgress stale = tracker.update(8L, 2L, List.of(c), Set.of(), Set.of());
        assertTrue(stale.stale());
        assertEquals(0, stale.completed());
        assertEquals(0, stale.matched());
        assertEquals(2, stale.remaining());
        assertEquals(8L, stale.revision());
        assertEquals(2L, stale.tick());
        DiagFixtures.World world = new DiagFixtures.World().expect(plan);
        BuildDiagnosticSnapshot s = new BuildDiagnostics(BuildWorldProbe.from(world), DiagFixtures.noFormation(), world)
                .diagnose("order-1", plan, DiagFixtures.site(plan), DiagFixtures.state(plan,
                        com.gtnhrts.rts.api.build.ProjectionStatus.PLACEABLE), plan.planHash(), 8L, 2L,
                        List.of(), Set.of(), Set.of(), List.of(), List.of());
        assertTrue(s.progress().stale(), "plan revision 7 is not current revision 8 in this test plan");
        assertTrue(s.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-035")));
        assertEquals(BuildAcceptanceReport.Outcome.STALE, s.acceptance().outcome());
        assertFalse(s.acceptance().accepted());
    }
    @Test
    void materialShortageListsGap033AndRetryExhausted034IsFailedNotInfiniteRetry() {
        BuildPlan plan = DiagFixtures.plan("p-material", 7L, DiagFixtures.cell(1));
        ItemKey iron = ItemKey.of("test:iron", 0, "");
        DiagFixtures.World world = new DiagFixtures.World().expect(plan);
        BuildDiagnosticSnapshot material = DiagFixtures.diagnose(plan, DiagFixtures.withMissing(plan, iron, 3),
                world, List.of(), List.of());
        BuildFinding gap = material.findings().stream().filter(f -> f.code().equals("RTS-BLD-033")).findFirst().orElseThrow();
        assertEquals(BuildFindingKind.MATERIAL_SHORTAGE, gap.kind());
        assertEquals("shortfall:3", gap.detail());
        assertEquals(iron.canonical(), gap.expected());
        assertTrue(material.progress().stale() == false);
        assertFalse(material.acceptance().accepted());
        assertEquals(BuildAcceptanceReport.Outcome.BLOCKED, material.acceptance().outcome());
        assertTrue(material.repairSuggestions().isEmpty());

        BuildFinding retry = BuildFinding.of("RTS-BLD-034", 0, Optional.of(new GridPos(1, 0, 0)),
                "attempts<=max", "exhausted", "retry-exhausted", DiagFixtures.evidence("driver"));
        BuildDiagnosticSnapshot exhausted = DiagFixtures.diagnose(plan,
                DiagFixtures.state(plan, com.gtnhrts.rts.api.build.ProjectionStatus.PLACEABLE), world,
                List.of(), List.of(retry));
        assertTrue(exhausted.findings().stream().anyMatch(f -> f.kind() == BuildFindingKind.RETRY_EXHAUSTED));
        assertEquals(1, exhausted.progress().failed());
        assertEquals(0, exhausted.progress().matched(), "failed target is not completed");
        assertEquals(BuildAcceptanceReport.Outcome.BLOCKED, exhausted.acceptance().outcome());
        assertFalse(exhausted.acceptance().accepted());
    }
}

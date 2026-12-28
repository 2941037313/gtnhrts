package com.gtnhrts.rts.architect.build.diag;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.ArraySpec;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Pivot;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.architect.build.place.PlacementOutcome;
import com.gtnhrts.rts.architect.build.place.PlacementReceipt;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P103 copy-index hotfix: every array copy of every structure must pass formation read-back. */
final class BuildAcceptanceMultiCopyTest {
    private static BuildPlan planWithCopies(String id, ArraySpec array) {
        BuildStep step = new BuildStep(0, BuildStepKind.PLACE, List.of(DiagFixtures.cell(1)), Set.of(), false,
                Map.of());
        return new BuildPlan(id, "src-" + id, 0, DiagFixtures.ORIGIN, new Pivot(DiagFixtures.ORIGIN),
                new Transform(Face.EAST, Face.UP, 0), array, List.of(step), Map.of(), List.of(), "ph-" + id, 7L);
    }

    private static List<PlacementReceipt> fullReceipt(BuildPlan plan) {
        return List.of(DiagFixtures.receipt(plan, plan.steps().get(0).cells().get(0), PlacementOutcome.APPLIED, 0));
    }

    private static BuildDiagnosticSnapshot diagnose(BuildPlan plan, List<StructureSpec> structures,
            FormationVerifier verifier) {
        return DiagFixtures.diagnose(plan, DiagFixtures.state(plan, ProjectionStatus.PLACEABLE),
                new DiagFixtures.World().expect(plan), verifier, fullReceipt(plan), structures, List.of());
    }

    private static final class RecordingVerifier implements FormationVerifier {
        final List<Integer> calls = new ArrayList<>();
        final List<String> specs = new ArrayList<>();
        final Map<Integer, FormationState> states = new HashMap<>();
        final java.util.Set<Integer> throwing = new java.util.HashSet<>();
        FormationState fallback = FormationState.FORMED;

        @Override public FormationResult verify(StructureSpec spec, BuildSite site, int copyIndex, BuildWorldView view) {
            calls.add(copyIndex);
            specs.add(spec.structureId());
            if (throwing.contains(copyIndex)) throw new IllegalStateException("synthetic-verifier-failure");
            FormationState state = states.getOrDefault(copyIndex, fallback);
            return new FormationResult(state, DiagFixtures.ORIGIN, List.of(), "fixture-verifier");
        }
    }

    @Test
    void everyCopyOfEverySpecIsVerifiedAndOnlyThenAccepted() {
        BuildPlan plan = planWithCopies("p-four", new ArraySpec(2, 2, 1, new GridPos(1, 0, 0), false));
        List<StructureSpec> twoSpecs = List.of(
                new StructureSpec("structure-a", "A", new GridPos(1, 1, 1), Map.of(), Optional.empty(),
                        new Pivot(DiagFixtures.ORIGIN), false, Set.of()),
                new StructureSpec("structure-b", "B", new GridPos(1, 1, 1), Map.of(), Optional.empty(),
                        new Pivot(DiagFixtures.ORIGIN), false, Set.of()));
        RecordingVerifier verifier = new RecordingVerifier();
        BuildDiagnosticSnapshot snapshot = diagnose(plan, twoSpecs, verifier);
        assertEquals(List.of(0, 1, 2, 3, 0, 1, 2, 3), verifier.calls,
                "each of the 4 copies (2x2x1) is verified for each structure");
        assertEquals(List.of("structure-a", "structure-a", "structure-a", "structure-a",
                "structure-b", "structure-b", "structure-b", "structure-b"), verifier.specs);
        assertEquals(Optional.of(FormationState.FORMED), snapshot.acceptance().formation());
        assertTrue(snapshot.acceptance().accepted(), snapshot.acceptance().toString());
        assertEquals(BuildAcceptanceReport.Outcome.ACCEPTED, snapshot.acceptance().outcome());
    }

    @Test
    void incompleteSecondCopyBlocksAcceptanceAndAllRemainingCopiesAreStillChecked() {
        BuildPlan plan = planWithCopies("p-four-incomplete",
                new ArraySpec(2, 2, 1, new GridPos(1, 0, 0), false));
        RecordingVerifier verifier = new RecordingVerifier();
        verifier.states.put(1, FormationState.INCOMPLETE);
        BuildDiagnosticSnapshot snapshot = diagnose(plan, DiagFixtures.structures(), verifier);
        assertEquals(List.of(0, 1, 2, 3), verifier.calls,
                "an incomplete copy must not short-circuit verification of later copies");
        assertEquals(Optional.of(FormationState.INCOMPLETE), snapshot.acceptance().formation());
        assertFalse(snapshot.acceptance().accepted(), "copy 0 formed is not enough");
        assertEquals(BuildAcceptanceReport.Outcome.INCOMPLETE, snapshot.acceptance().outcome());
        assertTrue(snapshot.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-012")));
    }

    @Test
    void unknownOrThrowingSecondCopyBlocksAcceptanceAndReportsUnknown() {
        BuildPlan plan = planWithCopies("p-four-unknown",
                new ArraySpec(2, 2, 1, new GridPos(1, 0, 0), false));
        RecordingVerifier unknown = new RecordingVerifier();
        unknown.states.put(2, FormationState.UNKNOWN);
        BuildDiagnosticSnapshot unreadable = diagnose(plan, DiagFixtures.structures(), unknown);
        assertEquals(List.of(0, 1, 2, 3), unknown.calls);
        assertEquals(Optional.of(FormationState.UNKNOWN), unreadable.acceptance().formation());
        assertFalse(unreadable.acceptance().accepted());
        assertEquals(BuildAcceptanceReport.Outcome.UNKNOWN, unreadable.acceptance().outcome());
        assertTrue(unreadable.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-014")));

        RecordingVerifier thrower = new RecordingVerifier();
        thrower.throwing.add(1);
        BuildDiagnosticSnapshot failed = diagnose(plan, DiagFixtures.structures(), thrower);
        assertEquals(List.of(0, 1, 2, 3), thrower.calls,
                "a throwing copy is isolated and remaining copies still have to be checked");
        assertFalse(failed.acceptance().accepted());
        assertEquals(BuildAcceptanceReport.Outcome.UNKNOWN, failed.acceptance().outcome());
        assertTrue(failed.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-014")));
        assertFalse(failed.acceptance().toString().contains("synthetic-verifier-failure"),
                "exception text is not leaked into the report");
    }

    @Test
    void singleCopyAndNoStructuresKeepOriginalSemanticsAndRepeatedDiagnosisDoesNotUseStaleSuccess() {
        RecordingVerifier single = new RecordingVerifier();
        BuildDiagnosticSnapshot one = diagnose(planWithCopies("p-one", new ArraySpec(1, 1, 1,
                new GridPos(1, 0, 0), false)), DiagFixtures.structures(), single);
        assertEquals(List.of(0), single.calls);
        assertTrue(one.acceptance().accepted());
        assertEquals(Optional.of(FormationState.FORMED), one.acceptance().formation());

        RecordingVerifier none = new RecordingVerifier();
        BuildDiagnosticSnapshot noStructures = diagnose(planWithCopies("p-none", new ArraySpec(1, 1, 1,
                new GridPos(1, 0, 0), false)), List.of(), none);
        assertTrue(none.calls.isEmpty(), "no structures means no invented formation check/call");
        assertEquals(Optional.empty(), noStructures.acceptance().formation());
        assertTrue(noStructures.acceptance().accepted());

        BuildPlan repeated = planWithCopies("p-repeat", new ArraySpec(2, 2, 1, new GridPos(1, 0, 0), false));
        RecordingVerifier changing = new RecordingVerifier();
        BuildDiagnosticSnapshot first = diagnose(repeated, DiagFixtures.structures(), changing);
        assertTrue(first.acceptance().accepted());
        assertEquals(4, changing.calls.size());
        changing.fallback = FormationState.INCOMPLETE;
        BuildDiagnosticSnapshot second = diagnose(repeated, DiagFixtures.structures(), changing);
        assertFalse(second.acceptance().accepted(), "a previous all-formed read must never be cached as success");
        assertEquals(8, changing.calls.size(), "every verify re-reads all copies");
        assertEquals(BuildAcceptanceReport.Outcome.INCOMPLETE, second.acceptance().outcome());
    }

    @Test
    void invalidArrayCopyCountFailsClosedInsteadOfCheckingOnlyCopyZero() {
        BuildPlan oversized = planWithCopies("p-oversized",
                new ArraySpec(100, 100, 1, new GridPos(1, 0, 0), false));
        RecordingVerifier verifier = new RecordingVerifier();
        BuildDiagnosticSnapshot snapshot = diagnose(oversized, DiagFixtures.structures(), verifier);
        assertTrue(verifier.calls.isEmpty(), "invalid copy count must not silently degrade to copy 0");
        assertFalse(snapshot.acceptance().accepted());
        assertEquals(Optional.of(FormationState.UNKNOWN), snapshot.acceptance().formation());
        assertEquals(BuildAcceptanceReport.Outcome.UNKNOWN, snapshot.acceptance().outcome());
        assertTrue(snapshot.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-014")
                && f.detail().equals("formation-copy-limit")));

        // ArraySpec is permissive; P090 folds non-positive counts to one copy, so 0 behaves as single.
        RecordingVerifier zeroCount = new RecordingVerifier();
        BuildDiagnosticSnapshot fallbackSingle = diagnose(planWithCopies("p-zero",
                new ArraySpec(0, 1, 1, new GridPos(1, 0, 0), false)), DiagFixtures.structures(), zeroCount);
        assertEquals(List.of(0), zeroCount.calls);
        assertTrue(fallbackSingle.acceptance().accepted());
    }
}

package com.gtnhrts.rts.automation.machine.topology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.PortKind;
import com.gtnhrts.rts.api.machine.PortRef;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.SharedPortGroup;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.autocore.machine.topology.TopologyCodes;
import com.gtnhrts.rts.autocore.machine.topology.TopologyIssue;
import com.gtnhrts.rts.autocore.machine.topology.TopologySnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class TopologyScannerTest {
    private static final StationId A = new StationId("station.a");
    private static final StationId B = new StationId("station.b");
    private static final WorldPos POS = new WorldPos(0, new BlockPos(5, 64, 5));

    private static PortRef port(String id, PortKind kind, int capacity, StationId... owners) {
        return new PortRef(new PortId(id), POS, kind, capacity, Set.of(owners), Set.of(), Set.of(), null);
    }

    private static PortTopology topology(long revision, Confidence confidence, List<PortRef> ports,
            List<SharedPortGroup> groups) {
        return new PortTopology("source-top", revision, ports, Map.of(), groups,
                new Observation(1L, 1L, "fake.source", confidence));
    }

    private static TopologyScanner scanner(AtomicReference<TopologyScanner.SourceResult> result) {
        return new TopologyScanner("top.main", (worldRevision, tick) -> result.get());
    }

    @Test
    void completeScanStampsScannerRevisionAndIsStableForUnchangedContentOrTickOnly() {
        PortRef first = port("in.a", PortKind.ITEM_IN, 64, A);
        PortRef second = port("in.b", PortKind.ITEM_IN, 128, A, B);
        SharedPortGroup group = new SharedPortGroup("g.shared", Set.of(A, B), Set.of(second.id()), Set.of(), Set.of());
        TopologyScanner.SourceResult raw = new TopologyScanner.SourceResult(
                topology(99L, Confidence.OBSERVED, List.of(first, second), List.of(group)), List.of(), true, false);
        AtomicReference<TopologyScanner.SourceResult> ref = new AtomicReference<>(raw);
        TopologyScanner scanner = scanner(ref);
        TopologySnapshot firstScan = scanner.scan(7L, 100L, 16);
        assertEquals("top.main", firstScan.topologyId());
        assertEquals(1L, firstScan.revision());
        assertEquals(1L, firstScan.topology().revision(), "source revision is never trusted as scanner revision");
        assertEquals(7L, firstScan.worldRevision());
        assertEquals(100L, firstScan.observedAtTick());
        assertTrue(firstScan.complete());
        assertTrue(firstScan.planSafe());
        assertEquals(List.of(first, second), firstScan.topology().ports());
        assertEquals(192L, com.gtnhrts.rts.autocore.machine.topology.TopologyRules
                .totalPhysicalCapacity(firstScan.topology()).itemInSlots());
        TopologySnapshot tickOnly = scanner.scan(7L, 101L, 16);
        assertEquals(1L, tickOnly.revision());
        assertEquals(101L, tickOnly.observedAtTick());
        assertEquals(101L, tickOnly.topology().observation().observedAtTick());
        assertEquals(OptionalSupport.value(scanner.latest()), tickOnly);
        assertEquals(1L, scanner.revision());
    }

    @Test
    void worldRevisionOrExplicitBindingChangeAdvancesTopologyRevisionAndInvalidatesOldPlan() {
        PortRef first = port("p1", PortKind.ITEM_IN, 64, A, B);
        AtomicReference<TopologyScanner.SourceResult> ref = new AtomicReference<>(
                new TopologyScanner.SourceResult(topology(0L, Confidence.OBSERVED, List.of(first), List.of()),
                        List.of(), true, false));
        TopologyScanner scanner = scanner(ref);
        TopologySnapshot old = scanner.scan(1L, 10L, 16);
        assertEquals(1L, old.revision());
        SharedPortGroup group = new SharedPortGroup("explicit", Set.of(A, B), Set.of(first.id()), Set.of(), Set.of());
        ref.set(new TopologyScanner.SourceResult(topology(0L, Confidence.OBSERVED, List.of(first), List.of(group)),
                List.of(), true, false));
        TopologySnapshot rebound = scanner.scan(1L, 11L, 16);
        assertEquals(2L, rebound.revision());
        assertTrue(rebound.planSafe());
        assertEquals(1L, old.revision(), "old immutable snapshot keeps its revision and is not mutated");
        TopologySnapshot worldChanged = scanner.scan(2L, 12L, 16);
        assertEquals(3L, worldChanged.revision(), "worldRevision change invalidates old topology plans");
        assertEquals(3L, scanner.scan(2L, 13L, 16).revision());
    }

    @Test
    void budgetTruncationKeepsPrefixAsPartialNeverAsEmptyAndRevisionChangesOnlyOnContent() {
        PortRef one = port("p1", PortKind.ITEM_IN, 64, A);
        PortRef two = port("p2", PortKind.ITEM_IN, 64, A);
        PortRef three = port("p3", PortKind.ITEM_IN, 64, A);
        SharedPortGroup shared = new SharedPortGroup("g", Set.of(A), Set.of(one.id()), Set.of(), Set.of());
        TopologyScanner.SourceResult raw = new TopologyScanner.SourceResult(
                topology(0L, Confidence.OBSERVED, List.of(one, two, three), List.of(shared)), List.of(), true, false);
        TopologyScanner scanner = scanner(new AtomicReference<>(raw));
        TopologySnapshot limited = scanner.scan(4L, 1L, 1);
        assertEquals(1, limited.topology().ports().size());
        assertEquals(one.id(), limited.topology().ports().get(0).id());
        assertFalse(limited.complete());
        assertFalse(limited.planSafe());
        assertEquals(1, limited.topology().groups().size(), "group wholly inside kept prefix remains visible");
        assertTrue(limited.issues().stream().anyMatch(i -> i.code().equals(TopologyCodes.PARTIAL)
                && i.detail().equals("truncated")));
        TopologySnapshot same = scanner.scan(4L, 2L, 1);
        assertEquals(1L, same.revision());
        TopologySnapshot full = scanner.scan(4L, 3L, 3);
        assertEquals(2L, full.revision());
        assertEquals(3, full.topology().ports().size());
        assertTrue(full.complete());
        assertTrue(full.issues().isEmpty());
    }

    @Test
    void cancelledOrIncompleteSourceKeepsPartialPortsAndDiagnosticsInsteadOfEmptyOrMachineAbsent() {
        PortRef port = port("in", PortKind.ITEM_IN, 64, A, B);
        TopologyScanner.SourceResult cancelled = new TopologyScanner.SourceResult(
                topology(0L, Confidence.OBSERVED, List.of(port), List.of()), List.of(), true, true);
        TopologyScanner scanner = scanner(new AtomicReference<>(cancelled));
        TopologySnapshot snapshot = scanner.scan(2L, 1L, 16);
        assertFalse(snapshot.complete());
        assertFalse(snapshot.planSafe());
        assertEquals(List.of(port), snapshot.topology().ports(), "partial ports survive cancellation");
        assertTrue(snapshot.issues().stream().anyMatch(i -> i.code().equals(TopologyCodes.PARTIAL)
                && i.detail().equals("cancelled")));
        TopologyScanner.SourceResult incomplete = new TopologyScanner.SourceResult(
                topology(0L, Confidence.OBSERVED, List.of(port), List.of()), List.of(), false, false);
        TopologySnapshot partial = scanner(new AtomicReference<>(incomplete)).scan(2L, 1L, 16);
        assertEquals(List.of(port), partial.topology().ports());
        assertTrue(partial.issues().stream().anyMatch(i -> i.detail().equals("partialCoverage")));
        assertFalse(partial.complete());
    }

    @Test
    void throwingOrNullSourceIsUnknownNotZeroPortsAndRepeatedSameFailureDoesNotChurnRevision() {
        TopologyScanner throwing = new TopologyScanner("top.main", (worldRevision, tick) -> {
            throw new IllegalStateException("secret raw path and coordinates");
        });
        TopologySnapshot first = throwing.scan(9L, 5L, 16);
        assertEquals(1L, first.revision());
        assertFalse(first.complete());
        assertTrue(first.topology().ports().isEmpty());
        assertEquals(Confidence.UNKNOWN, first.topology().observation().confidence());
        assertTrue(first.issues().stream().anyMatch(i -> i.code().equals(TopologyCodes.UNKNOWN)
                && i.detail().equals("sourceUnavailable")));
        assertFalse(first.planSafe());
        assertFalse(first.toString().contains("secret raw"));
        assertEquals(1L, throwing.scan(9L, 6L, 16).revision());
        TopologyScanner nullSource = new TopologyScanner("top.main", (r, t) -> null);
        TopologySnapshot second = nullSource.scan(9L, 5L, 16);
        assertFalse(second.complete());
        assertEquals(1L, second.revision());
        assertTrue(second.topology().ports().isEmpty());
        assertTrue(second.issues().stream().anyMatch(i -> i.detail().equals("sourceUnavailable")));
    }

    @Test
    void unknownObservationWithPortsRemainsVisibleButUnsafeAndLaterConfidenceAdvancesRevision() {
        PortRef port = port("fluid", PortKind.FLUID_IN, 8000, A);
        AtomicReference<TopologyScanner.SourceResult> ref = new AtomicReference<>(
                new TopologyScanner.SourceResult(topology(0L, Confidence.UNKNOWN, List.of(port), List.of()),
                        List.of(), true, false));
        TopologyScanner scanner = scanner(ref);
        TopologySnapshot unknown = scanner.scan(3L, 1L, 16);
        assertEquals(1, unknown.topology().ports().size());
        assertEquals(Confidence.UNKNOWN, unknown.topology().observation().confidence());
        assertFalse(unknown.complete());
        assertTrue(unknown.issues().stream().anyMatch(i -> i.detail().equals("observationUnknown")));
        assertFalse(unknown.planSafe());
        ref.set(new TopologyScanner.SourceResult(topology(0L, Confidence.OBSERVED, List.of(port), List.of()),
                List.of(), true, false));
        TopologySnapshot observed = scanner.scan(3L, 2L, 16);
        assertEquals(2L, observed.revision());
        assertTrue(observed.complete());
        assertTrue(observed.planSafe());
    }

    @Test
    void conflictIssuesFromSourceAndValidationAreSortedDedupedAndDiagnosticsAreSanitized() {
        PortRef energy = port("energy", PortKind.ENERGY, 500, A);
        SharedPortGroup bad = new SharedPortGroup("bad-group", Set.of(A, B), Set.of(energy.id()), Set.of(), Set.of());
        TopologyScanner.SourceResult raw = new TopologyScanner.SourceResult(
                topology(0L, Confidence.OBSERVED, List.of(energy), List.of(bad)),
                List.of(new TopologyIssue(TopologyCodes.CONFLICT, null, null, "kindConflict")), true, false);
        TopologyScanner scanner = scanner(new AtomicReference<>(raw));
        TopologySnapshot snapshot = scanner.scan(1L, 1L, 16);
        assertFalse(snapshot.complete() && snapshot.planSafe());
        assertTrue(snapshot.issues().stream().anyMatch(i -> i.detail().equals("kindConflict")));
        assertTrue(snapshot.issues().stream().anyMatch(i -> i.detail().equals("ownershipMismatch")));
        assertTrue(snapshot.issues().stream().anyMatch(i -> i.portId() != null && i.portId().equals("energy")));
        for (int i = 1; i < snapshot.issues().size(); i++) {
            assertTrue(compare(snapshot.issues().get(i - 1), snapshot.issues().get(i)) <= 0);
        }
        List<DiagnosticEvent> events = new ArrayList<>();
        new TopologyDiagnostics(events::add).emit(snapshot);
        assertFalse(events.isEmpty());
        assertTrue(events.stream().allMatch(e -> e.moduleId().equals("automation.machine.topology")));
        assertTrue(events.stream().noneMatch(e -> e.fields().containsKey("x") || e.fields().containsKey("y")
                || e.fields().containsKey("z")));
        assertTrue(events.stream().flatMap(e -> e.fields().values().stream()).noneMatch(v -> v.contains("raw")));
    }

    @Test
    void invalidScanInputsRejectAsProgrammingErrorsWithoutMutatingLatest() {
        assertThrows(IllegalArgumentException.class, () -> new TopologyScanner(" ", (r, t) -> null));
        assertThrows(IllegalArgumentException.class, () -> new TopologyScanner("top", null));
        TopologyScanner valid = new TopologyScanner("top", (r, t) -> null);
        assertTrue(valid.latest().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> valid.scan(-1L, 0L, 1));
        assertThrows(IllegalArgumentException.class, () -> valid.scan(0L, -1L, 1));
        assertThrows(IllegalArgumentException.class, () -> valid.scan(0L, 0L, 0));
        assertTrue(valid.latest().isEmpty());
        assertEquals(0L, valid.revision());
        assertThrows(IllegalArgumentException.class, () -> new TopologyScanner.SourceResult(null, null, true, false));
        assertThrows(IllegalArgumentException.class, () -> new TopologyDiagnostics(null));
    }

    private static int compare(TopologyIssue left, TopologyIssue right) {
        int result = left.code().compareTo(right.code());
        if (result != 0) return result;
        result = (left.portId() == null ? "" : left.portId()).compareTo(right.portId() == null ? "" : right.portId());
        if (result != 0) return result;
        result = (left.groupId() == null ? "" : left.groupId()).compareTo(right.groupId() == null ? "" : right.groupId());
        return result != 0 ? result : left.detail().compareTo(right.detail());
    }

    /** Local optional comparison avoids importing test-only helpers. */
    private static final class OptionalSupport {
        private static TopologySnapshot value(java.util.Optional<TopologySnapshot> value) {
            return value.orElseThrow();
        }
    }
}

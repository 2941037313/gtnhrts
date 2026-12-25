package com.gtnhrts.rts.test.archcore.wire;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.wire.WireConstraints;
import com.gtnhrts.rts.api.wire.WireEndpoint;
import com.gtnhrts.rts.api.wire.WiringFamily;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.archcore.wire.model.WireConnections;
import com.gtnhrts.rts.archcore.wire.model.WireGraph;
import com.gtnhrts.rts.archcore.wire.model.WireGraphBuilder;
import com.gtnhrts.rts.archcore.wire.model.WireGraphNode;
import com.gtnhrts.rts.archcore.wire.model.WireGraphValidator;
import com.gtnhrts.rts.archcore.wire.model.WireObservedCell;
import com.gtnhrts.rts.archcore.wire.model.WireObservedView;
import com.gtnhrts.rts.archcore.wire.model.WireRequiredPiece;
import com.gtnhrts.rts.archcore.wire.model.WireRuleCheck;
import com.gtnhrts.rts.archcore.wire.model.WireRuleIssue;
import com.gtnhrts.rts.archcore.wire.model.WireSiteClass;
import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.archcore.wire.model.WireTypeSpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class WireGraphModelTest {

    private static final GridPos A = new GridPos(0, 0, 0);
    private static final GridPos M = new GridPos(1, 0, 0);
    private static final GridPos B = new GridPos(2, 0, 0);
    private static final List<GridPos> STRAIGHT = List.of(A, M, B);
    private static final WireTypeCatalog CATALOG = WireTestData.catalog();

    private static WireEndpoint endpoint(GridPos pos, Face side, WiringFamily family, String cableId) {
        return new WireEndpoint(pos, side, family, cableId);
    }

    private static WiringSpec cableSpec(boolean junctionAllowed, boolean reuseExisting, boolean passThrough) {
        return WireTestData.spec("w1", WiringFamily.GT_CABLE, "gt:tin",
                List.of(endpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                        endpoint(B, Face.UP, WiringFamily.GT_CABLE, "gt:tin")), junctionAllowed, reuseExisting,
                new WireConstraints(WireConstraints.WIRE_MAX_LENGTH, WireConstraints.WIRE_MAX_BENDS,
                        Set.of(), passThrough, 0));
    }

    private static boolean has(WireGraphBuilder.Result result, String code, String detail) {
        return result.issues().stream().anyMatch(issue -> issue.code().equals(code) && issue.detail().equals(detail));
    }

    private static boolean has(WireRuleCheck check, String code, String detail) {
        return check.issues().stream().anyMatch(issue -> issue.code().equals(code) && issue.detail().equals(detail));
    }

    @Test
    void laserCornerRequiresMirrorPieceAndCreatesBendWithAttachFace() {
        GridPos end = new GridPos(1, 0, 1);
        WiringSpec spec = WireTestData.spec("l1", WiringFamily.GT_LASER, "gt:laser",
                List.of(endpoint(A, Face.DOWN, WiringFamily.GT_LASER, "gt:laser"),
                        endpoint(end, Face.UP, WiringFamily.GT_LASER, "gt:laser")), false, false);
        WireGraphBuilder.Result result = WireGraphBuilder.build(spec, List.of(A, M, end), CATALOG, null);
        assertTrue(result.valid(), result.issues().toString());
        WireGraph graph = result.graph().orElseThrow();
        assertEquals(1, graph.bends());
        assertEquals(3, graph.nodes().size());
        assertEquals(WireConnections.bit(Face.WEST) | WireConnections.bit(Face.SOUTH), graph.nodes().get(1).mask());
        assertEquals(3, graph.requiredPieces().size());
        assertEquals(WireRequiredPiece.PieceKind.ENDPOINT, graph.requiredPieces().get(0).kind());
        assertEquals(Face.DOWN, graph.requiredPieces().get(0).attachFace());
        assertEquals(WireRequiredPiece.PieceKind.CORNER, graph.requiredPieces().get(1).kind());
        assertEquals("gt:mirror", graph.requiredPieces().get(1).blockId());
        assertEquals(Face.WEST, graph.requiredPieces().get(1).attachFace());
        assertEquals(WireRequiredPiece.PieceKind.ENDPOINT, graph.requiredPieces().get(2).kind());
        assertEquals(Face.UP, graph.requiredPieces().get(2).attachFace());
        assertTrue(WireGraphValidator.validate(spec, graph, WireTestData.observedFromGraph(graph,
                WireTestData.laser(), 10L)).valid());
    }

    @Test
    void explicitJunctionAllowsCrossingAndConnectsNetworksOnlyWhenConfigured() {
        WireObservedCell other = new WireObservedCell(M, "gt:other.cable", 0, "gt:other",
                WireConnections.bit(Face.NORTH) | WireConnections.bit(Face.SOUTH), false, true);
        WireTestObserved observed = new WireTestObserved(5L, Map.of(M, other), Map.of(), Set.of());
        WireGraphBuilder.Result refused = WireGraphBuilder.build(
                cableSpec(false, false, false), STRAIGHT, CATALOG, observed);
        assertFalse(refused.valid());
        assertTrue(has(refused, WireRuleIssue.WIRE_NO_ROUTE, "junction-required"));

        WireGraphBuilder.Result crossed = WireGraphBuilder.build(
                cableSpec(true, false, false), STRAIGHT, CATALOG, observed);
        assertTrue(crossed.valid(), crossed.issues().toString());
        WireGraph graph = crossed.graph().orElseThrow();
        WireGraphNode junctionNode = graph.nodes().get(1);
        assertTrue(junctionNode.junction());
        assertFalse(junctionNode.reused());
        assertEquals(4, graph.connectionCount(M));
        assertEquals(WireRequiredPiece.PieceKind.JUNCTION, graph.requiredPieces().get(1).kind());
        assertEquals(1, crossed.junctions().size());
        assertFalse(crossed.junctions().get(0).connectsNetworks());
        assertFalse(junctionNode.networkIds().contains("existing:gt:other"));
        assertTrue(graph.nodes().get(0).networkIds().equals(Set.of("wire:w1")));

        WiringSpec mergeSpec = WireTestData.spec("w2", WiringFamily.GT_CABLE, "gt:tin-connect",
                List.of(endpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin-connect"),
                        endpoint(B, Face.UP, WiringFamily.GT_CABLE, "gt:tin-connect")), true, false,
                new WireConstraints(1024, 256, Set.of(), false, 0));
        WireGraphBuilder.Result merged = WireGraphBuilder.build(mergeSpec, STRAIGHT, CATALOG, observed);
        assertTrue(merged.valid(), merged.issues().toString());
        assertTrue(merged.junctions().get(0).connectsNetworks());
        WireGraph mergedGraph = merged.graph().orElseThrow();
        assertTrue(mergedGraph.nodes().stream().allMatch(node -> node.networkIds().contains("existing:gt:other")));
        assertTrue(mergedGraph.nodes().get(1).networkIds().contains("wire:w2"));
    }

    @Test
    void reuseRequiresSafeSameWireAndBlockedSitesFailClosed() {
        WireTypeSpec cable = WireTestData.gtCable();
        WireObservedCell same = WireTestData.cell(M, cable,
                WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST), false);
        WireTestObserved observed = new WireTestObserved(5L, Map.of(M, same), Map.of(), Set.of());
        WireGraphBuilder.Result reused = WireGraphBuilder.build(cableSpec(false, true, false), STRAIGHT,
                CATALOG, observed);
        assertTrue(reused.valid(), reused.issues().toString());
        WireGraphNode node = reused.graph().orElseThrow().nodes().get(1);
        assertTrue(node.reused());
        assertFalse(node.junction());
        assertEquals(2, reused.graph().orElseThrow().requiredPieces().size());
        assertFalse(reused.graph().orElseThrow().requiredPieces().stream().anyMatch(p -> p.pos().equals(M)));
        assertTrue(WireGraphValidator.validate(cableSpec(false, true, false), reused.graph().orElseThrow(),
                WireTestData.observedFromGraph(reused.graph().orElseThrow(), cable, 5L)).valid());

        WireGraphBuilder.Result occupied = WireGraphBuilder.build(cableSpec(false, false, false), STRAIGHT,
                CATALOG, observed);
        assertFalse(occupied.valid());
        assertTrue(has(occupied, WireRuleIssue.WIRE_NO_ROUTE, "occupied"));

        WireTestObserved machineWire = new WireTestObserved(5L, Map.of(M, same),
                Map.of(M, WireSiteClass.MACHINE), Set.of());
        assertFalse(WireGraphBuilder.build(cableSpec(false, true, false), STRAIGHT, CATALOG, machineWire).valid());
        assertTrue(has(WireGraphBuilder.build(cableSpec(false, true, false), STRAIGHT, CATALOG, machineWire),
                WireRuleIssue.WIRE_NO_ROUTE, "machine-pass-through-denied"));
        WireGraphBuilder.Result through = WireGraphBuilder.build(cableSpec(false, true, true), STRAIGHT,
                CATALOG, machineWire);
        assertTrue(through.valid(), through.issues().toString());
        assertTrue(through.graph().orElseThrow().nodes().get(1).reused());

        for (var entry : Map.of(
                WireSiteClass.MACHINE, "machine",
                WireSiteClass.AVOID, "avoided-site",
                WireSiteClass.UNKNOWN, "unknown-site").entrySet()) {
            WireTestObserved view = new WireTestObserved(5L, Map.of(), Map.of(M, entry.getKey()), Set.of());
            WireGraphBuilder.Result result = WireGraphBuilder.build(cableSpec(false, false, false), STRAIGHT,
                    CATALOG, view);
            assertFalse(result.valid());
            assertTrue(has(result, WireRuleIssue.WIRE_NO_ROUTE, entry.getValue()), entry.getKey().toString());
        }
        WireGraphBuilder.Result unloaded = WireGraphBuilder.build(cableSpec(false, false, false), STRAIGHT,
                CATALOG, new WireTestObserved(5L, Map.of(), Map.of(), Set.of(M)));
        assertFalse(unloaded.valid());
        assertTrue(has(unloaded, WireRuleIssue.WIRE_NO_ROUTE, "unloaded"));
        assertFalse(WireGraphBuilder.build(cableSpec(false, false, false), STRAIGHT, CATALOG,
                WireObservedView.empty()).valid(), "empty view is fail-closed");
    }

    @Test
    void validatorChecksStrictNewCellsPortsAndAutoAdjacencyWithoutWriting() {
        WireTypeSpec cable = WireTestData.gtCable();
        WiringSpec spec = cableSpec(false, false, false);
        WireGraph expected = WireGraphBuilder.build(spec, STRAIGHT, CATALOG, null).graph().orElseThrow();
        WireTestObserved good = (WireTestObserved) WireTestData.observedFromGraph(expected, cable, 10L);
        assertTrue(WireGraphValidator.validate(spec, expected, good).valid());
        assertEquals(expected, expected);

        Map<GridPos, WireObservedCell> cells = new LinkedHashMap<>();
        for (WireGraphNode node : expected.nodes()) {
            WireRequiredPiece piece = expected.requiredPieces().stream()
                    .filter(candidate -> candidate.pos().equals(node.pos())).findFirst().orElseThrow();
            cells.put(node.pos(), new WireObservedCell(node.pos(), piece.blockId(), piece.meta(),
                    node.cableId(), node.mask(), node.junction(), true));
        }
        Map<GridPos, WireObservedCell> missing = new LinkedHashMap<>(cells);
        missing.remove(M);
        WireRuleCheck missingCheck = WireGraphValidator.validate(spec, expected,
                new WireTestObserved(10L, missing, Map.of(), Set.of()));
        assertTrue(has(missingCheck, WireRuleIssue.WIRE_NO_ROUTE, "missing-block"));

        Map<GridPos, WireObservedCell> missingPort = new LinkedHashMap<>(cells);
        missingPort.put(A, new WireObservedCell(A, cells.get(A).blockId(), cells.get(A).meta(),
                cells.get(A).cableId(), cells.get(A).connectionMask() & ~WireConnections.bit(Face.DOWN), false, true));
        WireRuleCheck portCheck = WireGraphValidator.validate(spec, expected,
                new WireTestObserved(10L, missingPort, Map.of(), Set.of()));
        assertEquals(WireRuleIssue.WIRE_ENDPOINT_INVALID, portCheck.primary().code());
        assertTrue(has(portCheck, WireRuleIssue.WIRE_ENDPOINT_INVALID, "missing-port"));

        Map<GridPos, WireObservedCell> extra = new LinkedHashMap<>(cells);
        extra.put(M, new WireObservedCell(M, cells.get(M).blockId(), cells.get(M).meta(),
                cells.get(M).cableId(), cells.get(M).connectionMask() | WireConnections.bit(Face.NORTH), false, true));
        assertTrue(has(WireGraphValidator.validate(spec, expected,
                new WireTestObserved(10L, extra, Map.of(), Set.of())),
                WireRuleIssue.WIRE_CROSS_NOT_CONNECTED, "unexpected-connections"));
        assertTrue(has(WireGraphValidator.validate(spec, expected,
                new WireTestObserved(10L, cells, Map.of(), Set.of(M))),
                WireRuleIssue.WIRE_NO_ROUTE, "unloaded"));

        WireTypeSpec ae = WireTestData.ae();
        WiringSpec aeSpec = WireTestData.spec("ae1", WiringFamily.AE_CABLE, "ae:fluix",
                List.of(endpoint(A, Face.DOWN, WiringFamily.AE_CABLE, "ae:fluix"),
                        endpoint(B, Face.UP, WiringFamily.AE_CABLE, "ae:fluix")), false, false);
        WireGraph aeGraph = WireGraphBuilder.build(aeSpec, STRAIGHT, CATALOG, null).graph().orElseThrow();
        Map<GridPos, WireObservedCell> aeCells = new LinkedHashMap<>();
        for (WireGraphNode node : aeGraph.nodes()) {
            aeCells.put(node.pos(), new WireObservedCell(node.pos(), ae.blockId(), ae.meta(), ae.cableId(),
                    node.mask(), false, true));
        }
        assertTrue(WireGraphValidator.validate(aeSpec, aeGraph,
                new WireTestObserved(10L, aeCells, Map.of(), Set.of())).valid());
        Map<GridPos, WireObservedCell> withNeighbor = new LinkedHashMap<>(aeCells);
        withNeighbor.put(M, new WireObservedCell(M, ae.blockId(), ae.meta(), ae.cableId(),
                aeCells.get(M).connectionMask() | WireConnections.bit(Face.UP), false, true));
        assertTrue(has(WireGraphValidator.validate(aeSpec, aeGraph,
                new WireTestObserved(10L, withNeighbor, Map.of(), Set.of())),
                WireRuleIssue.WIRE_CROSS_NOT_CONNECTED, "unexpected-connections"));
        withNeighbor.put(new GridPos(1, 1, 0), new WireObservedCell(new GridPos(1, 1, 0), ae.blockId(), ae.meta(),
                ae.cableId(), WireConnections.bit(Face.DOWN), false, true));
        assertTrue(WireGraphValidator.validate(aeSpec, aeGraph,
                new WireTestObserved(10L, withNeighbor, Map.of(), Set.of())).valid());
    }
}

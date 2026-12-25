package com.gtnhrts.rts.architect.wire;

import com.gtnhrts.rts.architect.wire.exec.*;

import static com.gtnhrts.rts.architect.wire.WireExecTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.archcore.wire.model.*;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.wire.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class WirePlacementPlanTest {
    private static WireWorldView view(FakeQuery query, Map<GridPos, WireObservedCell> wires) {
        return new WireWorldView(query, 0, A, 32, pos -> Optional.ofNullable(wires.get(pos)));
    }
    private static WireObservedCell wire(GridPos pos, String cable, int mask) {
        return new WireObservedCell(pos, "test:wire", 0, cable, mask, false, true);
    }

    @Test
    void planOrdersTargetsFromEndpointPortThenPreviousPlacedCellAndBuildsExactPlaceArgs() {
        FakeQuery query = new FakeQuery();
        Map<GridPos, WireObservedCell> wires = new LinkedHashMap<>();
        WireWorldView view = view(query, wires);
        WiringSpec spec = spec(true, false);
        WirePlacementPlanner.PlanResult result = WirePlacementPlanner.plan(spec, route(), catalog(), view);
        assertTrue(result.ok(), result.issues().toString());
        List<WirePlacementStep> placements = result.plan().placements();
        assertEquals(2, placements.size());
        WirePlacementStep first = placements.get(0);
        assertEquals(A, first.pos());
        assertEquals(new GridPos(0, 1, 0), first.support());
        assertEquals(Face.EAST, first.face());
        assertEquals("test:wire", first.piece());
        assertEquals(ITEM, first.itemToken());
        assertFalse(first.reused() || first.alreadyMatched());
        int aMask = WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST);
        assertEquals(aMask, first.expectedMask());
        assertEquals(Map.of("dim", "0", "x", "0", "y", "1", "z", "0", "face", "EAST",
                "itemToken", ITEM.canonical(), "expectedBlockId", "test:wire",
                "expectedStateKey", "wire-mask:" + aMask, "sneak", "false"), first.instructionArgs());
        WirePlacementStep second = placements.get(1);
        assertEquals(B, second.pos());
        assertEquals(A, second.support());
        assertEquals(Face.EAST, second.face());
        int bMask = WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST);
        assertEquals(bMask, second.expectedMask());
        assertEquals("1", second.instructionArgs().get("x"));
        assertEquals("EAST", second.instructionArgs().get("face"));
        assertTrue(result.plan().reusedCells().isEmpty());
        assertTrue(result.plan().alreadyMatchedCells().isEmpty());
    }

    @Test
    void alreadyMatchedCellsSkipWithoutInstructionAndReuseNeedsExplicitFlag() {
        int exact = WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST);
        FakeQuery query = new FakeQuery();
        Map<GridPos, WireObservedCell> matchedWires = new LinkedHashMap<>();
        matchedWires.put(A, wire(A, CABLE, exact));
        matchedWires.put(B, wire(B, CABLE, exact));
        WirePlacementPlanner.PlanResult matched = WirePlacementPlanner.plan(spec(true, false), route(), catalog(),
                view(query, matchedWires));
        assertTrue(matched.ok(), matched.issues().toString());
        assertTrue(matched.plan().placements().isEmpty(), "already-matching cable is never placed or charged twice");
        assertEquals(List.of(A, B), matched.plan().alreadyMatchedCells());
        assertTrue(matched.plan().reusedCells().isEmpty());

        Map<GridPos, WireObservedCell> missingLink = new LinkedHashMap<>();
        missingLink.put(B, wire(B, CABLE, WireConnections.bit(Face.EAST)));
        WirePlacementPlanner.PlanResult noReuse = WirePlacementPlanner.plan(spec(false, false), route(), catalog(),
                view(query, missingLink));
        assertFalse(noReuse.ok());
        assertEquals(WireRuleIssue.WIRE_NO_ROUTE, noReuse.issues().get(0).code());
        assertEquals(B, noReuse.issues().get(0).pos());

        WirePlacementPlanner.PlanResult reused = WirePlacementPlanner.plan(spec(true, true), route(), catalog(),
                view(query, missingLink));
        assertTrue(reused.ok(), reused.issues().toString());
        assertEquals(List.of(B), reused.plan().reusedCells());
        assertEquals(1, reused.plan().placements().size());
        assertEquals(A, reused.plan().placements().get(0).pos());
        assertEquals(2, reused.plan().steps().size());
        assertTrue(reused.plan().steps().stream().anyMatch(WirePlacementStep::reused));
    }

    @Test
    void missingSupportOtherWireAndUnloadedSiteFailClosedWithoutSteps() {
        FakeQuery query = new FakeQuery();
        Map<GridPos, WireObservedCell> wires = new LinkedHashMap<>();
        WiringSpec noSupportSpec = new WiringSpec("wire-nosupport", 0, FAMILY, CABLE,
                List.of(new WireEndpoint(B, Face.EAST, FAMILY, CABLE),
                        new WireEndpoint(new GridPos(4, 1, 0), Face.WEST, FAMILY, CABLE)),
                new WireConstraints(32, 16, Set.of(), false, 0), true, false);
        WirePlacementPlanner.PlanResult noSupport = WirePlacementPlanner.plan(noSupportSpec, route(), catalog(),
                view(query, wires));
        assertFalse(noSupport.ok());
        assertEquals(WireRuleIssue.WIRE_NO_ROUTE, noSupport.issues().get(0).code());
        assertEquals(A, noSupport.issues().get(0).pos());
        assertEquals("no-support", noSupport.issues().get(0).detail());
        assertTrue(noSupport.plan().steps().isEmpty());

        Map<GridPos, WireObservedCell> other = new LinkedHashMap<>();
        other.put(B, wire(B, "other:cable", 0));
        WirePlacementPlanner.PlanResult foreign = WirePlacementPlanner.plan(spec(true, true), route(), catalog(),
                view(query, other));
        assertFalse(foreign.ok());
        assertEquals(WireRuleIssue.WIRE_CROSS_NOT_CONNECTED, foreign.issues().get(0).code());
        assertEquals("other-wire-cross", foreign.issues().get(0).detail());
        assertTrue(foreign.plan().steps().isEmpty());

        WireObservationMissing: {
            WireWorldView unavailable = WireWorldView.unavailable(0);
            WirePlacementPlanner.PlanResult unloaded = WirePlacementPlanner.plan(spec(true, true), route(),
                    catalog(), unavailable);
            assertFalse(unloaded.ok());
            assertEquals(WireRuleIssue.WIRE_NO_ROUTE, unloaded.issues().get(0).code());
            assertEquals("unloaded", unloaded.issues().get(0).detail());
        }

        WirePlacementPlanner.PlanResult noCatalog = WirePlacementPlanner.plan(spec(true, true), route(),
                WireTypeCatalog.EMPTY, view(query, wires));
        assertFalse(noCatalog.ok());
        assertEquals(WireRuleIssue.WIRE_UNSUPPORTED, noCatalog.issues().get(0).code());
        assertTrue(noCatalog.plan().steps().isEmpty());
    }
}

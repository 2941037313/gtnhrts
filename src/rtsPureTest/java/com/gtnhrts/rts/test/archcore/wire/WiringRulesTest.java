package com.gtnhrts.rts.test.archcore.wire;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.wire.WireConstraints;
import com.gtnhrts.rts.api.wire.WireEndpoint;
import com.gtnhrts.rts.api.wire.WiringFamily;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.archcore.wire.model.WireConnections;
import com.gtnhrts.rts.archcore.wire.model.WireFamilyRule;
import com.gtnhrts.rts.archcore.wire.model.WireFamilyRules;
import com.gtnhrts.rts.archcore.wire.model.WireGraph;
import com.gtnhrts.rts.archcore.wire.model.WireGraphBuilder;
import com.gtnhrts.rts.archcore.wire.model.WireGraphNode;
import com.gtnhrts.rts.archcore.wire.model.WireGraphValidator;
import com.gtnhrts.rts.archcore.wire.model.WireJunction;
import com.gtnhrts.rts.archcore.wire.model.WireJunctionRule;
import com.gtnhrts.rts.archcore.wire.model.WireObservedCell;
import com.gtnhrts.rts.archcore.wire.model.WireObservedView;
import com.gtnhrts.rts.archcore.wire.model.WirePiece;
import com.gtnhrts.rts.archcore.wire.model.WireReuseDecision;
import com.gtnhrts.rts.archcore.wire.model.WireReuseRule;
import com.gtnhrts.rts.archcore.wire.model.WireRuleCheck;
import com.gtnhrts.rts.archcore.wire.model.WireRuleIssue;
import com.gtnhrts.rts.archcore.wire.model.WireSiteClass;
import com.gtnhrts.rts.archcore.wire.model.WireSiteRules;
import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.archcore.wire.model.WireTypeSpec;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class WiringRulesTest {

    @Test
    void connectionMaskUsesFrozenFaceOrderAndAdjacency() {
        for (int i = 0; i < Face.values().length; i++) {
            assertEquals(1 << i, WireConnections.bit(Face.values()[i]));
            assertEquals(i, Face.values()[i].ordinal());
            assertNotNull(WireConnections.opposite(Face.values()[i]));
            assertEquals(Face.values()[i], WireConnections.opposite(WireConnections.opposite(Face.values()[i])));
        }
        assertEquals(Face.DOWN, WireConnections.opposite(Face.UP));
        assertEquals(Face.NORTH, WireConnections.opposite(Face.SOUTH));
        assertEquals(Face.WEST, WireConnections.opposite(Face.EAST));
        GridPos origin = new GridPos(0, 0, 0);
        assertEquals(new GridPos(0, 0, 1), WireConnections.neighbor(origin, Face.SOUTH));
        assertEquals(new GridPos(1, 0, 0), WireConnections.delta(Face.EAST));
        assertEquals(Face.EAST, WireConnections.direction(origin, new GridPos(1, 0, 0)));
        assertTrue(WireConnections.edge(origin, new GridPos(1, 0, 0)) == WireConnections.bit(Face.EAST));
        assertTrue(WireConnections.edge(origin, new GridPos(1, 1, 0)) == 0);
        int straight = WireConnections.with(WireConnections.with(0, Face.WEST), Face.EAST);
        assertEquals(2, WireConnections.count(straight));
        assertTrue(WireConnections.isStraight(straight));
        assertFalse(WireConnections.isCorner(straight));
        assertEquals(straight, WireConnections.with(straight, Face.EAST));
        assertTrue(WireConnections.isCorner(WireConnections.without(WireConnections.with(straight, Face.UP), Face.EAST)));
        assertFalse(WireConnections.isStraight(0));
        assertThrows(IllegalArgumentException.class, () -> WireConnections.requireMask(64));
        assertThrows(IllegalArgumentException.class, () -> WireConnections.requireMask(-1));
        assertEquals(64, WireConnections.ALL + 1);
    }

    @Test
    void siteRulesAndReuseGateAreExactAndFailClosed() {
        WireTypeSpec cable = WireTestData.gtCable();
        GridPos p = new GridPos(0, 0, 0);
        WireTestObserved free = new WireTestObserved(9L, Map.of(), Map.of(), Set.of());
        assertEquals(WireSiteClass.FREE, WireSiteRules.classify(free, p, cable));
        assertTrue(WireSiteRules.mayPlaceNew(WireSiteClass.FREE));
        assertTrue(WireSiteRules.mayPlaceNew(WireSiteClass.REPLACEABLE));
        assertFalse(WireSiteRules.mayPlaceNew(WireSiteClass.SAME_WIRE));
        assertFalse(WireSiteRules.mayReuse(WireSiteClass.OTHER_WIRE));
        assertTrue(WireSiteRules.isBlocked(WireSiteClass.MACHINE));
        assertTrue(WireSiteRules.isBlocked(WireSiteClass.AVOID));
        assertTrue(WireSiteRules.isBlocked(WireSiteClass.UNLOADED));
        assertTrue(WireSiteRules.isBlocked(WireSiteClass.UNKNOWN));
        assertTrue(WireSiteRules.mayPassThroughMachine(true, true));
        assertFalse(WireSiteRules.mayPassThroughMachine(false, true));
        assertFalse(WireSiteRules.mayPassThroughMachine(true, false));

        WireObservedCell same = new WireObservedCell(p, cable.blockId(), cable.meta(), cable.cableId(),
                WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST), false, true);
        WireObservedCell other = new WireObservedCell(p, cable.blockId(), cable.meta(), "gt:other",
                WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST), false, true);
        WireTestObserved sameView = new WireTestObserved(9L, Map.of(p, same), Map.of(), Set.of());
        assertEquals(WireSiteClass.SAME_WIRE, WireSiteRules.classify(sameView, p, cable));
        WireTestObserved otherView = new WireTestObserved(9L, Map.of(p, other), Map.of(), Set.of());
        assertEquals(WireSiteClass.OTHER_WIRE, WireSiteRules.classify(otherView, p, cable));
        assertEquals(WireSiteClass.UNLOADED, WireSiteRules.classify(new WireTestObserved(9L, Map.of(), Map.of(),
                Set.of(new GridPos(99, 0, 0))), new GridPos(99, 0, 0), cable));
        assertEquals(WireSiteClass.MACHINE, WireSiteRules.classify(
                new WireTestObserved(1L, Map.of(), Map.of(p, WireSiteClass.MACHINE), Set.of()), p, cable));
        assertEquals(WireSiteClass.UNLOADED, WireSiteRules.classify(
                new WireTestObserved(1L, Map.of(), Map.of(), Set.of(p)), p, cable));
        assertEquals(WireSiteClass.UNKNOWN, WireSiteRules.classify(
                new WireTestObserved(1L, Map.of(), Map.of(p, WireSiteClass.UNKNOWN), Set.of()), p, cable));

        WiringSpec spec = WireTestData.spec("r", WiringFamily.GT_CABLE, "gt:tin",
                List.of(new WireEndpoint(new GridPos(0, 0, 0), Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                        new WireEndpoint(new GridPos(2, 0, 0), Face.UP, WiringFamily.GT_CABLE, "gt:tin")),
                true, true);
        assertEquals(WireReuseDecision.REUSE, WireReuseRule.evaluate(cable, spec, same,
                WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST), false, false));
        assertEquals(WireReuseDecision.CROSS_NOT_CONNECTED,
                WireReuseRule.evaluate(cable, spec, other, 0, false, false));
        assertEquals(WireReuseDecision.OCCUPIED, WireReuseRule.evaluate(cable,
                WireTestData.spec("r2", WiringFamily.GT_CABLE, "gt:tin", spec.endpoints(), true, false),
                same, 0, false, false));
        assertEquals(WireReuseDecision.STALE, WireReuseRule.evaluate(cable, spec, same, 0, false, false, 9L, 10L));
        assertEquals(WireReuseDecision.UNSUPPORTED, WireReuseRule.evaluate(cable, spec, same,
                WireConnections.bit(Face.NORTH), false, true));
        WireTypeSpec laser = WireTestData.laser();
        WiringSpec laserSpec = WireTestData.spec("l", WiringFamily.GT_LASER, "gt:laser",
                List.of(new WireEndpoint(new GridPos(0, 0, 0), Face.DOWN, WiringFamily.GT_LASER, "gt:laser"),
                        new WireEndpoint(new GridPos(1, 0, 1), Face.UP, WiringFamily.GT_LASER, "gt:laser")),
                true, true);
        WireObservedCell laserStraight = new WireObservedCell(p, laser.blockId(), laser.meta(), laser.cableId(),
                WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST), false, true);
        assertEquals(WireReuseDecision.UNSUPPORTED, WireReuseRule.evaluate(laser, laserSpec, laserStraight,
                WireConnections.bit(Face.SOUTH), false, false));
        assertEquals(WireReuseDecision.UNSUPPORTED, WireReuseRule.evaluate(laser, laserSpec, laserStraight,
                WireConnections.bit(Face.SOUTH), true, false));

        assertTrue(WireJunctionRule.create(p, spec, cable, 15, Set.of("a", "b"), false).isPresent());
        WireJunction j = WireJunctionRule.create(p, spec, cable, 15, Set.of("a", "b"), false).orElseThrow();
        assertTrue(WireJunctionRule.validate(spec, cable, j).valid());
        assertTrue(WireJunctionRule.create(p, spec, laser, 15, Set.of("a"), false).isEmpty());
        assertTrue(WireJunctionRule.create(p, WireTestData.spec("no", WiringFamily.GT_CABLE, "gt:tin",
                spec.endpoints(), false, true), cable, 15, Set.of("a"), false).isEmpty());
        assertTrue(WireJunctionRule.create(p, spec, cable, 0, Set.of("a"), false).isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> new WireJunction(p, WiringFamily.GT_CABLE, Set.of("a"), 0, false));
    }

    @Test
    void graphBuilderProducesDeterministicStraightGraphAndRequiredPieces() {
        List<WireEndpoint> endpoints = List.of(
                new WireEndpoint(new GridPos(0, 0, 0), Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                new WireEndpoint(new GridPos(2, 0, 0), Face.UP, WiringFamily.GT_CABLE, "gt:tin"));
        WiringSpec spec = WireTestData.spec("w1", WiringFamily.GT_CABLE, "gt:tin", endpoints, false, false);
        List<GridPos> path = List.of(new GridPos(0, 0, 0), new GridPos(1, 0, 0), new GridPos(2, 0, 0));
        WireGraphBuilder.Result result = WireGraphBuilder.build(spec, path, WireTestData.catalog(), null);
        assertTrue(result.valid(), result.issues().toString());
        WireGraph graph = result.graph().orElseThrow();
        assertEquals(3, graph.nodes().size());
        assertEquals(2, graph.edges().size());
        assertEquals(1, graph.networks().size());
        assertEquals(3, graph.length());
        assertEquals(0, graph.bends());
        assertEquals(2, graph.endpoints().size());
        assertTrue(graph.isConnected());
        assertEquals(2, graph.connectionCount(new GridPos(0, 0, 0)));
        assertEquals(WireConnections.bit(Face.EAST) | WireConnections.bit(Face.DOWN),
                graph.nodes().get(0).mask());
        assertEquals(WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST),
                graph.nodes().get(1).mask());
        assertEquals(WireConnections.bit(Face.WEST) | WireConnections.bit(Face.UP),
                graph.nodes().get(2).mask());
        assertEquals(3, graph.connectionCounts().size());
        assertEquals(3, graph.requiredPieces().size());
        assertEquals("ENDPOINT", graph.requiredPieces().get(0).kind().name());
        assertEquals(Face.DOWN, graph.requiredPieces().get(0).attachFace());
        assertEquals("CABLE", graph.requiredPieces().get(1).kind().name());
        assertEquals(Face.UP, graph.requiredPieces().get(2).attachFace());
        assertEquals("wire:w1", graph.nodes().get(0).networkIds().iterator().next());
        WireGraph same = WireGraphBuilder.build(spec, path, WireTestData.catalog(), null).graph().orElseThrow();
        assertEquals(graph, same);
    }

}

/** Shared pure fixtures for the four P096 test classes. */
final class WireTestData {

    static final ItemKey CABLE_ITEM = ItemKey.of("gt:cable", 0, "");
    static final ItemKey PIPE_ITEM = ItemKey.of("gt:pipe", 0, "");
    static final ItemKey LASER_ITEM = ItemKey.of("gt:laser", 0, "");
    static final ItemKey MIRROR_ITEM = ItemKey.of("gt:mirror", 0, "");
    static final ItemKey ENDPOINT_ITEM = ItemKey.of("gt:endpoint", 0, "");
    static final ItemKey AE_ITEM = ItemKey.of("ae:cable", 0, "");
    static final ItemKey OC_ITEM = ItemKey.of("oc:cable", 0, "");
    static final WirePiece JUNCTION = new WirePiece("gt:junction", 0, ItemKey.of("gt:junction", 0, ""));
    static final WirePiece PIPE_JUNCTION = new WirePiece("gt:pipe.junction", 0,
            ItemKey.of("gt:pipe.junction", 0, ""));
    static final WirePiece CORNER = new WirePiece("gt:mirror", 0, MIRROR_ITEM);
    static final WirePiece ENDPOINT = new WirePiece("gt:endpoint", 0, ENDPOINT_ITEM);

    private WireTestData() {
    }

    static WireTypeSpec gtCable() {
        return new WireTypeSpec(WiringFamily.GT_CABLE, "gt:tin", "gt:cable", 0, CABLE_ITEM,
                Optional.empty(), Optional.of(JUNCTION), Optional.of(ENDPOINT), false, 6);
    }

    static WireTypeSpec gtCableConnect() {
        return new WireTypeSpec(WiringFamily.GT_CABLE, "gt:tin-connect", "gt:cable.connect", 0, CABLE_ITEM,
                Optional.empty(), Optional.of(JUNCTION), Optional.of(ENDPOINT), true, 6);
    }

    static WireTypeSpec gtPipe() {
        return new WireTypeSpec(WiringFamily.GT_FLUID_PIPE, "gt:steel-pipe", "gt:pipe", 0, PIPE_ITEM,
                Optional.empty(), Optional.of(PIPE_JUNCTION), Optional.empty(), false, 6);
    }

    static WireTypeSpec laser() {
        return new WireTypeSpec(WiringFamily.GT_LASER, "gt:laser", "gt:laser", 0, LASER_ITEM,
                Optional.of(CORNER), Optional.empty(), Optional.of(ENDPOINT), false, 2);
    }

    static WireTypeSpec ae() {
        return new WireTypeSpec(WiringFamily.AE_CABLE, "ae:fluix", "ae:cable", 0, AE_ITEM,
                Optional.empty(), Optional.empty(), Optional.empty(), false, 6);
    }

    static WireTypeSpec oc() {
        return new WireTypeSpec(WiringFamily.OC_CABLE, "oc:cable", "oc:cable", 0, OC_ITEM,
                Optional.empty(), Optional.empty(), Optional.empty(), false, 6);
    }

    static WireTypeCatalog catalog() {
        return WireTypeCatalog.of(List.of(gtCable(), gtCableConnect(), gtPipe(), laser(), ae(), oc()));
    }

    static WiringSpec spec(String id, WiringFamily family, String cableId, List<WireEndpoint> endpoints,
            boolean junctionAllowed, boolean reuseExisting) {
        return spec(id, family, cableId, endpoints, junctionAllowed, reuseExisting,
                new WireConstraints(WireConstraints.WIRE_MAX_LENGTH, WireConstraints.WIRE_MAX_BENDS,
                        Set.of(), false, 0));
    }

    static WiringSpec spec(String id, WiringFamily family, String cableId, List<WireEndpoint> endpoints,
            boolean junctionAllowed, boolean reuseExisting, WireConstraints constraints) {
        return new WiringSpec(id, 0, family, cableId, endpoints, constraints, junctionAllowed, reuseExisting);
    }

    static WireObservedCell cell(GridPos pos, WireTypeSpec type, int mask, boolean junction) {
        return new WireObservedCell(pos, type.blockId(), type.meta(), type.cableId(), mask, junction, true);
    }

    static WireObservedView observedFromGraph(WireGraph graph, WireTypeSpec type, long revision) {
        Map<GridPos, WireObservedCell> cells = new LinkedHashMap<>();
        Map<GridPos, String> pieceBlocks = new LinkedHashMap<>();
        graph.requiredPieces().forEach(piece -> pieceBlocks.put(piece.pos(), piece.blockId()));
        for (WireGraphNode node : graph.nodes()) {
            String blockId = pieceBlocks.getOrDefault(node.pos(), type.blockId());
            int meta = type.meta();
            for (var piece : graph.requiredPieces()) {
                if (piece.pos().equals(node.pos())) {
                    meta = piece.meta();
                }
            }
            cells.put(node.pos(), new WireObservedCell(node.pos(), blockId, meta, node.cableId(),
                    node.mask(), node.junction(), true));
        }
        return new WireTestObserved(revision, cells, Map.of(), Set.of());
    }
}

/** Mutable-free fake WireObservedView; unspecified loaded cells are FREE. */
final class WireTestObserved implements WireObservedView {
    private final long revision;
    private final Map<GridPos, WireObservedCell> wires;
    private final Map<GridPos, WireSiteClass> sites;
    private final Set<GridPos> unloaded;

    WireTestObserved(long revision, Map<GridPos, WireObservedCell> wires, Map<GridPos, WireSiteClass> sites,
            Set<GridPos> unloaded) {
        this.revision = revision;
        this.wires = Collections.unmodifiableMap(new LinkedHashMap<>(wires));
        this.sites = Collections.unmodifiableMap(new LinkedHashMap<>(sites));
        this.unloaded = Set.copyOf(unloaded);
    }

    @Override
    public boolean loaded(GridPos pos) {
        return !unloaded.contains(pos);
    }

    @Override
    public Optional<WireObservedCell> wireAt(GridPos pos) {
        return Optional.ofNullable(wires.get(pos));
    }

    @Override
    public WireSiteClass siteAt(GridPos pos) {
        if (unloaded.contains(pos)) {
            return WireSiteClass.UNLOADED;
        }
        WireSiteClass site = sites.get(pos);
        if (site != null) {
            return site;
        }
        WireObservedCell cell = wires.get(pos);
        return cell == null ? WireSiteClass.FREE
                : (cell.isWire() ? WireSiteClass.SAME_WIRE : WireSiteClass.OTHER_WIRE);
    }

    @Override
    public long revision() {
        return revision;
    }
}

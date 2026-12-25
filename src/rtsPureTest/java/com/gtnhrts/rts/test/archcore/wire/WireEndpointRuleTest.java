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
import com.gtnhrts.rts.archcore.wire.model.WireEndpointValidator;
import com.gtnhrts.rts.archcore.wire.model.WireRuleCheck;
import com.gtnhrts.rts.archcore.wire.model.WireRuleIssue;
import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class WireEndpointRuleTest {

    private static final GridPos A = new GridPos(0, 0, 0);
    private static final GridPos B = new GridPos(2, 0, 0);

    private static WireEndpoint endpoint(GridPos pos, Face side, WiringFamily family, String cable) {
        return new WireEndpoint(pos, side, family, cable);
    }

    private static WiringSpec spec(List<WireEndpoint> endpoints, Set<GridPos> avoid, int maxLength, int maxBends) {
        return WireTestData.spec("w", WiringFamily.GT_CABLE, "gt:tin", endpoints, false, false,
                new WireConstraints(maxLength, maxBends, avoid, false, 0));
    }

    @Test
    void explicitValidModelAndEndpointsPassAndUnknownModelIs023() {
        WiringSpec valid = WireTestData.spec("w", WiringFamily.GT_CABLE, "gt:tin",
                List.of(endpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                        endpoint(B, Face.UP, WiringFamily.GT_CABLE, "gt:tin")), false, false);
        assertTrue(WireEndpointValidator.check(valid, WireTestData.catalog()).valid());
        WireRuleCheck empty = WireEndpointValidator.check(valid, WireTypeCatalog.EMPTY);
        assertFalse(empty.valid());
        assertEquals(WireRuleIssue.WIRE_UNSUPPORTED, empty.primary().code());
        assertEquals("unsupported-model", empty.primary().detail());
        WiringSpec unknown = WireTestData.spec("w", WiringFamily.GT_CABLE, "gt:unknown",
                valid.endpoints(), false, false);
        assertEquals(WireRuleIssue.WIRE_UNSUPPORTED,
                WireEndpointValidator.check(unknown, WireTestData.catalog()).primary().code());
        WiringSpec itemPipe = WireTestData.spec("w", WiringFamily.GT_FLUID_PIPE, "gt:item-pipe",
                List.of(endpoint(A, Face.DOWN, WiringFamily.GT_FLUID_PIPE, "gt:item-pipe"),
                        endpoint(B, Face.UP, WiringFamily.GT_FLUID_PIPE, "gt:item-pipe")), false, false);
        assertEquals(WireRuleIssue.WIRE_UNSUPPORTED,
                WireEndpointValidator.check(itemPipe, WireTestData.catalog()).primary().code());
    }

    @Test
    void endpointCountDuplicatesTypeFamilyAvoidAndWrongSideAreEndpointErrors() {
        WireTypeCatalog catalog = WireTestData.catalog();
        assertTrue(has(WireEndpointValidator.check(spec(List.of(endpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin")),
                Set.of(), 1024, 256), catalog), "endpoint-count"));
        assertTrue(has(WireEndpointValidator.check(spec(List.of(
                endpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                endpoint(A, Face.UP, WiringFamily.GT_CABLE, "gt:tin")), Set.of(), 1024, 256), catalog),
                "duplicate-endpoint"));
        WireRuleCheck mismatch = WireEndpointValidator.check(spec(List.of(
                endpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                endpoint(B, Face.UP, WiringFamily.GT_CABLE, "gt:even-tin")), Set.of(), 1024, 256), catalog);
        assertEquals(WireRuleIssue.WIRE_ENDPOINT_INVALID, mismatch.primary().code());
        assertTrue(has(mismatch, "endpoint-model-mismatch"));
        assertTrue(has(WireEndpointValidator.check(spec(List.of(
                endpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                endpoint(B, Face.UP, WiringFamily.GT_CABLE, "gt:tin")), Set.of(B), 1024, 256), catalog),
                "endpoint-avoid"));

        WiringSpec valid = spec(List.of(endpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                endpoint(B, Face.UP, WiringFamily.GT_CABLE, "gt:tin")), Set.of(), 1024, 256);
        List<GridPos> path = List.of(A, new GridPos(1, 0, 0), B);
        assertTrue(WireEndpointValidator.checkPath(valid, catalog, path).valid());
        assertTrue(has(WireEndpointValidator.checkPath(spec(List.of(
                endpoint(A, Face.EAST, WiringFamily.GT_CABLE, "gt:tin"),
                endpoint(B, Face.UP, WiringFamily.GT_CABLE, "gt:tin")), Set.of(), 1024, 256), catalog, path),
                "side-with-path"));
        assertTrue(has(WireEndpointValidator.checkPath(valid, catalog,
                List.of(A, new GridPos(1, 0, 0), new GridPos(1, 0, 1))), "endpoint-not-in-path"));
        assertTrue(has(WireEndpointValidator.checkPath(valid, catalog,
                List.of(A, new GridPos(1, 0, 0), new GridPos(1, 0, 0), B)), "path-repeat"));
        assertTrue(has(WireEndpointValidator.checkPath(valid, catalog,
                List.of(A, new GridPos(2, 0, 0), B)), "path-not-adjacent"));
        assertTrue(has(WireEndpointValidator.checkPath(spec(List.of(endpoint(A, Face.EAST, WiringFamily.GT_CABLE, "gt:tin"),
                endpoint(B, Face.UP, WiringFamily.GT_CABLE, "gt:tin")), Set.of(), 1024, 256),
                catalog, path), "port-in-path"));
        assertTrue(has(WireEndpointValidator.checkPath(valid, catalog,
                List.of(A, new GridPos(1, 0, 0), new GridPos(1, 0, 1), new GridPos(2, 0, 1))),
                "endpoint-not-in-path"));
    }

    @Test
    void limitsAvoidAndSingleStepPathRules() {
        WireTypeCatalog catalog = WireTestData.catalog();
        WiringSpec valid = spec(List.of(endpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                endpoint(new GridPos(2, 0, 0), Face.UP, WiringFamily.GT_CABLE, "gt:tin")), Set.of(), 1024, 256);
        List<GridPos> path = List.of(A, new GridPos(1, 0, 0), new GridPos(2, 0, 0));
        assertTrue(has(WireEndpointValidator.checkPath(spec(valid.endpoints(), Set.of(), 2, 256), catalog, path),
                "length-exceeded"));
        assertTrue(has(WireEndpointValidator.checkPath(spec(valid.endpoints(), Set.of(new GridPos(1, 0, 0)), 1024, 256),
                catalog, path), "avoided-cell"));

        WiringSpec bendSpec = spec(List.of(endpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                endpoint(new GridPos(1, 0, 1), Face.UP, WiringFamily.GT_CABLE, "gt:tin")), Set.of(), 1024, 0);
        List<GridPos> bend = List.of(A, new GridPos(1, 0, 0), new GridPos(1, 0, 1));
        assertTrue(has(WireEndpointValidator.checkPath(bendSpec, catalog, bend), "bends-exceeded"));
        assertEquals(3, path.size());
        GridPos c = new GridPos(1, 0, 0);
        WiringSpec adjacent = spec(List.of(endpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                endpoint(c, Face.UP, WiringFamily.GT_CABLE, "gt:tin")), Set.of(), 1024, 256);
        assertTrue(WireEndpointValidator.checkPath(adjacent, catalog, List.of(A, c)).valid());
        assertTrue(has(WireEndpointValidator.checkPath(valid, catalog, List.of()),
                "path-empty"));
    }

    private static boolean has(WireRuleCheck check, String detail) {
        return check.issues().stream().anyMatch(issue -> issue.detail().equals(detail));
    }
}

package com.gtnhrts.rts.architect.wire;

import com.gtnhrts.rts.architect.wire.exec.*;

import static com.gtnhrts.rts.architect.wire.WireExecTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.archcore.wire.model.*;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;
import org.junit.jupiter.api.Test;

final class WireReadbackTest {
    private static WireObservedCell cell(GridPos pos, String cable, int mask) {
        return new WireObservedCell(pos, "test:wire", 0, cable, mask, false, true);
    }
    private static WireWorldView view(Map<GridPos, WireObservedCell> wires) {
        return new WireWorldView(new FakeQuery(), 0, A, 32, pos -> Optional.ofNullable(wires.get(pos)));
    }
    private static Map<GridPos, WireObservedCell> valid() {
        int maskA = WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST);
        int maskB = WireConnections.bit(Face.EAST) | WireConnections.bit(Face.WEST);
        LinkedHashMap<GridPos, WireObservedCell> wires = new LinkedHashMap<>();
        wires.put(A, cell(A, CABLE, maskA));
        wires.put(B, cell(B, CABLE, maskB));
        return wires;
    }

    @Test
    void matchingMaskMetadataCableEndpointsAndGraphAreVerifiedByP096() {
        WireReadbackResult result = WireReadbackVerifier.verify(spec(true, false), route(), catalog(), view(valid()));
        assertTrue(result.ok(), result.toString());
        assertTrue(result.mismatches().isEmpty());
        assertTrue(result.crossViolations().isEmpty());
        assertEquals("", result.primaryCode());
        assertEquals("verified", result.detail());
    }

    @Test
    void missingCellUnloadedOrWrongBlockFails022NeverTreatsAsAirSuccess() {
        Map<GridPos, WireObservedCell> missing = valid();
        missing.remove(B);
        WireReadbackResult absent = WireReadbackVerifier.verify(spec(true, false), route(), catalog(), view(missing));
        assertFalse(absent.ok());
        assertEquals(WireRuleIssue.WIRE_NO_ROUTE, absent.primaryCode());
        assertEquals(B, absent.failureAt());
        assertFalse(absent.mismatches().isEmpty());

        WireReadbackResult unloaded = WireReadbackVerifier.verify(spec(true, false), route(), catalog(),
                WireWorldView.unavailable(0));
        assertFalse(unloaded.ok());
        assertEquals(WireRuleIssue.WIRE_NO_ROUTE, unloaded.primaryCode());
        assertTrue(unloaded.mismatches().size() >= 1);

        WireReadbackResult nullView = WireReadbackVerifier.verify(spec(true, false), route(), catalog(), null);
        assertFalse(nullView.ok());
        assertEquals(WireRuleIssue.WIRE_NO_ROUTE, nullView.primaryCode());
        assertEquals("observation-missing", nullView.detail());
    }

    @Test
    void foreignWireOrCableMismatchIsCrossNotConnected025WithCrossViolationEvidence() {
        Map<GridPos, WireObservedCell> foreign = valid();
        foreign.put(B, cell(B, "other:cable", WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST)));
        WireTypeSpec junctionType = new WireTypeSpec(FAMILY, CABLE, "test:wire", 0, ITEM, Optional.empty(),
                Optional.of(new WirePiece("test:wire_junction", 1, ItemKey.of("test:junction", 0, ""))),
                Optional.empty(), false, 6);
        WireReadbackResult result = WireReadbackVerifier.verify(spec(true, false), route(),
                WireTypeCatalog.of(List.of(junctionType)), view(foreign));
        assertFalse(result.ok());
        assertEquals(WireRuleIssue.WIRE_CROSS_NOT_CONNECTED, result.primaryCode());
        assertFalse(result.crossViolations().isEmpty(), result.toString());
        assertTrue(result.allIssues().stream().anyMatch(i -> i.code().equals(WireRuleIssue.WIRE_CROSS_NOT_CONNECTED)));
        assertEquals(B, result.crossViolations().get(0).pos());
    }

    @Test
    void missingEndpointBitOrMissingMandatoryCornerIsRejectedAndNeverMarkedConfirmed() {
        Map<GridPos, WireObservedCell> missingEndpoint = valid();
        missingEndpoint.put(B, cell(B, CABLE, WireConnections.bit(Face.WEST)));
        WireReadbackResult result = WireReadbackVerifier.verify(spec(true, false), route(), catalog(),
                view(missingEndpoint));
        assertFalse(result.ok(), "missing endpoint side must not be accepted");
        assertTrue(List.of(WireRuleIssue.WIRE_NO_ROUTE, WireRuleIssue.WIRE_UNSUPPORTED,
                WireRuleIssue.WIRE_ENDPOINT_INVALID, WireRuleIssue.WIRE_CROSS_NOT_CONNECTED)
                .contains(result.primaryCode()), result.toString());
        assertFalse(result.mismatches().isEmpty());
        assertFalse(result.detail().isBlank());
    }
}

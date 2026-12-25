package com.gtnhrts.rts.architect.wire;

import com.gtnhrts.rts.architect.wire.exec.*;

import static com.gtnhrts.rts.architect.wire.WireExecTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.archcore.wire.model.*;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.wire.*;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

final class WireLoadStateTest {
    private static WireWorldView observed() {
        int ma = WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST);
        int mb = WireConnections.bit(Face.EAST) | WireConnections.bit(Face.WEST);
        LinkedHashMap<GridPos, WireObservedCell> wires = new LinkedHashMap<>();
        wires.put(A, new WireObservedCell(A, "test:wire", 0, CABLE, ma, false, true));
        wires.put(B, new WireObservedCell(B, "test:wire", 0, CABLE, mb, false, true));
        return new WireWorldView(new FakeQuery(), 0, A, 32, p -> Optional.ofNullable(wires.get(p)));
    }
    private static WireReadbackResult ok() {
        return new WireReadbackResult(List.of(), List.of(), "", null, "verified");
    }
    private static WireLoadVerifier.Evidence explicit(boolean voltage, boolean channel) {
        return new WireLoadVerifier.Evidence("rated-capacity+declared-load", true, true, voltage, channel);
    }

    @Test
    void defaultNoEvidenceLeavesEveryCellUnverifiedNeverInferredFromCableOrConnectedGraph() {
        WireLoadVerification result = WireLoadVerifier.none().verify(spec(true, false), route(), observed(), ok());
        assertEquals(Map.of(A, LoadState.UNVERIFIED, B, LoadState.UNVERIFIED), result.states());
        assertFalse(result.loadVerified());
        assertTrue(result.evidence().contains("verified=0"));
        assertTrue(result.evidence().contains("unverified=2"));
        assertFalse(result.evidence().contains(CABLE));
        assertFalse(result.evidence().contains("capacity="));
    }

    @Test
    void explicitEvidenceConfirmsOnlyCoveredCellsAndPartialNeverSetsLoadVerified() {
        Map<GridPos, WireLoadVerifier.Evidence> onlyA = Map.of(A, explicit(true, false));
        WireLoadVerification partial = WireLoadVerifier.withEvidence(onlyA).verify(spec(true, false), route(),
                observed(), ok());
        assertEquals(LoadState.VERIFIED, partial.states().get(A));
        assertEquals(LoadState.UNVERIFIED, partial.states().get(B));
        assertFalse(partial.loadVerified());
        assertTrue(partial.evidence().contains("verified=1"));
        assertTrue(partial.evidence().contains("unverified=1"));

        for (WireLoadVerifier.Evidence bad : List.of(
                new WireLoadVerifier.Evidence("", true, true, true, true),
                new WireLoadVerifier.Evidence("guess", false, true, true, true),
                new WireLoadVerifier.Evidence("guess", true, false, true, true),
                new WireLoadVerifier.Evidence("guess", true, true, false, true))) {
            WireLoadVerification rejected = WireLoadVerifier.withEvidence(Map.of(A, bad)).verify(spec(true, false),
                    route(), observed(), ok());
            assertEquals(LoadState.UNVERIFIED, rejected.states().get(A), bad.toString());
            assertFalse(rejected.loadVerified());
        }
    }

    @Test
    void allCellsExplicitlyVerifiedOnlyThenVerifiedAndBadReadbackBlocksLoadVerification() {
        Map<GridPos, WireLoadVerifier.Evidence> all = Map.of(A, explicit(true, false), B, explicit(true, false));
        WireLoadVerification verified = WireLoadVerifier.withEvidence(all).verify(spec(true, false), route(),
                observed(), ok());
        assertEquals(Set.of(LoadState.VERIFIED), new HashSet<>(verified.states().values()));
        assertTrue(verified.loadVerified());
        assertTrue(verified.evidence().contains("verified=2"));
        assertTrue(verified.evidence().contains("unverified=0"));

        WireReadbackResult bad = new WireReadbackResult(List.of(new WireRuleIssue(WireRuleIssue.WIRE_NO_ROUTE, B,
                "missing-block")), List.of(), WireRuleIssue.WIRE_NO_ROUTE, B, "missing-block");
        WireLoadVerification blocked = WireLoadVerifier.withEvidence(all).verify(spec(true, false), route(),
                observed(), bad);
        assertEquals(LoadState.UNVERIFIED, blocked.states().get(A));
        assertEquals(LoadState.UNVERIFIED, blocked.states().get(B));
        assertFalse(blocked.loadVerified());

        WireLoadVerification unobserved = WireLoadVerifier.withEvidence(all).verify(spec(true, false), route(),
                WireWorldView.unavailable(0), ok());
        assertFalse(unobserved.loadVerified());
    }

    @Test
    void aeRequiresExplicitChannelBoundaryAndNeverPromiseChannelFromCableIdOrVoltageAlone() {
        WiringSpec ae = new WiringSpec("wire-ae", 0, WiringFamily.AE_CABLE, CABLE, spec(true, false).endpoints(),
                spec(true, false).constraints(), true, false);
        Map<GridPos, WireLoadVerifier.Evidence> voltageOnly = Map.of(A, explicit(true, false),
                B, explicit(true, false));
        WireLoadVerification rejected = WireLoadVerifier.withEvidence(voltageOnly).verify(ae, route(), observed(), ok());
        assertEquals(LoadState.UNVERIFIED, rejected.states().get(A));
        assertEquals(LoadState.UNVERIFIED, rejected.states().get(B));
        assertFalse(rejected.loadVerified(), "AE cable identity/voltage alone never promises channel capacity");

        Map<GridPos, WireLoadVerifier.Evidence> channel = Map.of(A, explicit(false, true),
                B, explicit(false, true));
        WireLoadVerification accepted = WireLoadVerifier.withEvidence(channel).verify(ae, route(), observed(), ok());
        assertTrue(accepted.loadVerified());
        assertEquals(Set.of(LoadState.VERIFIED), new HashSet<>(accepted.states().values()));
    }

    @Test
    void receiptRejectsVerifiedBooleanWithMissingOrUnverifiedStatesAnd026DiagnosticKeyIsStable() {
        assertThrows(IllegalArgumentException.class, () -> receipt(Map.of(), true));
        assertThrows(IllegalArgumentException.class, () -> receipt(Map.of(A, LoadState.VERIFIED,
                B, LoadState.UNVERIFIED), true));
        WireExecReceipt ok = receipt(Map.of(A, LoadState.VERIFIED, B, LoadState.VERIFIED), true);
        assertTrue(ok.loadVerified());
        WireExecReceipt conservative = receipt(Map.of(A, LoadState.VERIFIED, B, LoadState.UNVERIFIED), false);
        assertFalse(conservative.loadVerified());
        assertEquals("rts.architect.wire.loadUnverified", WireExecMessages.LOAD_UNVERIFIED);
        assertEquals(WireExecMessages.LOAD_UNVERIFIED, WireExecMessages.keyFor(WireExecCodes.LOAD_UNVERIFIED));
        assertEquals("rts.architect.wire.crossNotConnected", WireExecMessages.keyFor(WireExecCodes.CROSS));
        assertEquals("rts.architect.wire.materialShortage", WireExecMessages.keyFor(WireExecCodes.SHORTAGE));
        assertEquals("rts.architect.wire.partial", WireExecMessages.keyFor(WireExecCodes.RETRIES_EXHAUSTED));
        assertEquals("rts.architect.wire.uncertain", WireExecMessages.UNCERTAIN);
        assertEquals("rts.architect.wire.reused", WireExecMessages.REUSED);
        assertEquals("rts.architect.wire.loadVerified", WireExecMessages.LOAD_VERIFIED);
    }

    private static WireExecReceipt receipt(Map<GridPos, LoadState> states, boolean verified) {
        return new WireExecReceipt("wire-1", TaskId.of(new UUID(0, 98)), 0, "rh", List.of(), List.of(), List.of(),
                List.of(), states, Map.of(ITEM, 1), Map.of(), null, null, "", verified, WireExecEvidence.empty(),
                1L, 1L);
    }
}

package com.gtnhrts.rts.automation.interact.diag;

import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.world.Observation;
import java.util.*;

/** Immutable identity/cursor evidence; contains no WindowSnapshot, slot list or container reference. */
public record WindowEvidence(String sessionId, InteractionTarget target, WindowIdentity expected, WindowIdentity actual,
        SessionState state, boolean fullySynced, CursorView cursor, int observedSlotCount, Observation observation) {
    public WindowEvidence {
        Objects.requireNonNull(sessionId, "sessionId");
        if (sessionId.isBlank()) throw new IllegalArgumentException("sessionId required");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(state, "state");
        if (observedSlotCount < 0) throw new IllegalArgumentException("observedSlotCount must be >= 0");
        if (cursor != null && cursor.count() < 0) throw new IllegalArgumentException("cursor invalid");
    }
    /** Deterministically ordered failing identity checks; missing actual mismatches all six. */
    public List<IdentityCheck> mismatches() {
        List<IdentityCheck> out = new ArrayList<>(6);
        if (actual == null || actual.windowId() != expected.windowId()) out.add(IdentityCheck.WINDOW_ID);
        if (actual == null || !actual.target().equals(expected.target())) out.add(IdentityCheck.TARGET);
        if (actual == null || !actual.containerType().equals(expected.containerType())) out.add(IdentityCheck.CONTAINER_TYPE);
        if (actual == null || actual.openSeq() != expected.openSeq()) out.add(IdentityCheck.OPEN_SEQ);
        if (actual == null || actual.slotCount() != expected.slotCount()) out.add(IdentityCheck.SLOT_COUNT);
        if (actual == null || !actual.layoutDigest().equals(expected.layoutDigest())) out.add(IdentityCheck.LAYOUT_DIGEST);
        return List.copyOf(out);
    }
    public boolean confirmed() {
        return actual != null && actual.windowId() != 0 && fullySynced && mismatches().isEmpty()
                && state != SessionState.OPENING && state != SessionState.FAILED && state != SessionState.CLOSED;
    }
    public boolean cursorPresent() { return cursor != null && cursor.count() > 0; }
}

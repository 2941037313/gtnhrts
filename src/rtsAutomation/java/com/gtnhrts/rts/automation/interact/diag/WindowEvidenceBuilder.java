package com.gtnhrts.rts.automation.interact.diag;

import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.world.Observation;
import java.util.Objects;

/** Pure expected-vs-observed window evidence construction; never reads or mutates a window. */
public final class WindowEvidenceBuilder {
    private WindowEvidenceBuilder() { }
    public static WindowEvidence build(String sessionId, InteractionTarget target, WindowIdentity expected,
            WindowSnapshot snapshot, SessionState state, CursorView cursor, Observation observation, long observedAtTick) {
        if (observedAtTick < 0) throw new IllegalArgumentException("observedAtTick must be >= 0");
        WindowIdentity actual = snapshot == null ? null : snapshot.identity();
        boolean synced = snapshot != null && snapshot.fullySynced();
        int slots = snapshot == null ? 0 : snapshot.slots().size();
        CursorView effectiveCursor = cursor != null ? cursor : snapshot == null ? null : snapshot.cursor();
        Observation effectiveObservation = observation != null ? observation : snapshot == null ? null : snapshot.observation();
        return new WindowEvidence(sessionId, target, expected, actual, state, synced, effectiveCursor, slots, effectiveObservation);
    }
    public static WindowEvidence build(String sessionId, InteractionTarget target, WindowIdentity expected,
            WindowSnapshot snapshot, SessionState state, CursorView cursor, Observation observation) {
        return build(sessionId, target, expected, snapshot, state, cursor, observation, 0L);
    }
    public static WindowEvidence buildExpected(String sessionId, InteractionTarget target, WindowIdentity expected,
            SessionState state, CursorView cursor, Observation observation, long observedAtTick) {
        if (observedAtTick < 0) throw new IllegalArgumentException("observedAtTick must be >= 0");
        return new WindowEvidence(sessionId, target, expected, null, state, false, cursor, 0, observation);
    }
    public static WindowEvidence buildExpected(String sessionId, InteractionTarget target, WindowIdentity expected,
            SessionState state, CursorView cursor, Observation observation) {
        return buildExpected(sessionId, target, expected, state, cursor, observation, 0L);
    }
}

package com.gtnhrts.rts.autocore.production.driver;

import com.gtnhrts.rts.api.plan.*;
import java.util.*;

/** Pure dispatch/wait/retry decision; P078 owns actual station choice and P068 owns claims. */
public final class MachineRunCoordinator {
    public static final int MACHINE_WAIT_TIMEOUT = 2400, RETRY_BACKOFF = 60, MAX_CONCURRENT = 32;
    public record Decision(boolean dispatch, boolean waitRequired, boolean retryable, String code, long nextTick) { }
    public Decision consider(StageRun stage, DispatchDecision dispatch, int activeMachines, long waitingSinceTick, long tick) {
        Objects.requireNonNull(stage, "stage"); Objects.requireNonNull(dispatch, "dispatch");
        if (tick < 0L || waitingSinceTick < 0L || activeMachines < 0) throw new IllegalArgumentException("dispatch counters");
        if (stage.state() != StageState.READY) return new Decision(false, true, false, "RTS-EXEC-030", tick);
        if (activeMachines >= MAX_CONCURRENT) return new Decision(false, true, true, "RTS-EXEC-007", tick + RETRY_BACKOFF);
        if (dispatch.stationId().isPresent()) return new Decision(true, false, false, "", tick);
        String code = valid(dispatch.reasonCode());
        if (tick - waitingSinceTick >= MACHINE_WAIT_TIMEOUT) return new Decision(false, false, false, "RTS-EXEC-024", tick);
        boolean waitRequired = dispatch.waitRequired() || "RTS-EXEC-004".equals(code) || "RTS-EXEC-005".equals(code) || "RTS-EXEC-007".equals(code) || "RTS-EXEC-024".equals(code);
        return waitRequired ? new Decision(false, true, true, code.isEmpty() ? "RTS-EXEC-004" : code, tick + RETRY_BACKOFF)
                : new Decision(false, false, false, code.isEmpty() ? "RTS-EXEC-004" : code, tick);
    }
    private static String valid(String code) { return code != null && code.matches("RTS-(EXEC|RES)-[0-9]{3}") ? code : ""; }
}

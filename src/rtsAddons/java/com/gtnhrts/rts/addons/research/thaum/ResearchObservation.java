package com.gtnhrts.rts.addons.research.thaum;

import com.gtnhrts.rts.api.interact.WindowIdentity;
import java.util.Objects;

/**
 * One read-only observation tied to a concrete interaction window. For READY, paper, rules,
 * window id and confirmed positive window identity are all mandatory. Other interface states
 * may omit paper/rules so an unavailable screen can be reported without fabricating data.
 */
public record ResearchObservation(String windowId, WindowIdentity windowIdentity, long tick,
        ResearchInterfaceState state, ResearchPaper paper, ResearchRules rules) {
    public ResearchObservation {
        Objects.requireNonNull(state, "state");
        if (tick < 0L) throw new IllegalArgumentException("tick must be >= 0");
        windowId = windowId == null ? "" : windowId;
        if (!windowId.isEmpty() && windowId.length() > 128) throw new IllegalArgumentException("windowId is too long");
        if (state == ResearchInterfaceState.READY) {
            if (windowId.isBlank() || windowIdentity == null || windowIdentity.windowId() <= 0
                    || paper == null || rules == null)
                throw new IllegalArgumentException("READY observation requires window identity, paper and rules");
        }
    }

    public static ResearchObservation ready(String windowId, WindowIdentity identity, long tick,
            ResearchPaper paper, ResearchRules rules) {
        return new ResearchObservation(windowId, identity, tick, ResearchInterfaceState.READY, paper, rules);
    }

    public static ResearchObservation unavailable(String windowId, WindowIdentity identity, long tick,
            ResearchInterfaceState state) {
        if (state == ResearchInterfaceState.READY) throw new IllegalArgumentException("unavailable state expected");
        return new ResearchObservation(windowId, identity, tick, state, null, null);
    }
}

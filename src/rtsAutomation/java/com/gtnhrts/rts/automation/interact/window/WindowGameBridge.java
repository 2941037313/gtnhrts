package com.gtnhrts.rts.automation.interact.window;

import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import java.util.Optional;

/** The only seam that sends MC GUI operations or observes live windows. Fakes are used by headless tests. */
public interface WindowGameBridge {
    record TargetFacts(boolean loaded, String containerType, long distanceMm) {}
    record ClickOutcome(ClickStatus status, int acceptedCount) {
        public ClickOutcome {
            if (status != ClickStatus.ACCEPTED && status != ClickStatus.PARTIAL && status != ClickStatus.REJECTED)
                throw new IllegalArgumentException("adapter outcome must be an observed terminal class");
            if (acceptedCount < 0 || (status == ClickStatus.REJECTED && acceptedCount != 0)) throw new IllegalArgumentException("outcome count");
        }
    }
    Optional<TargetFacts> inspectTarget(InteractionTarget target) throws Exception;
    String layoutDigestFor(InteractionTarget target) throws Exception;
    void activate(InteractionTarget target, long openSeq) throws Exception;
    WindowSnapshot readSnapshot(InteractionTarget target, long openSeq) throws Exception;
    void sendClick(ClickOp op) throws Exception;
    Optional<ClickOutcome> clickOutcome(ClickOp op) throws Exception;
    boolean windowOwnedBy(WindowIdentity identity) throws Exception;
    void closeOwnedWindow(WindowIdentity identity) throws Exception;
}

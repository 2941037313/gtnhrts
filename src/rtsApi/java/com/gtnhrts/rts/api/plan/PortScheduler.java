package com.gtnhrts.rts.api.plan;

import java.util.Optional;
import java.util.Set;

/** C05 explicit shared-port claim scheduler port. */
public interface PortScheduler {
    Optional<PortClaim> tryAcquire(String orderId, int stageIndex, String groupId, Set<String> ports, ClaimKind kind);

    void beginRelease(String claimId);

    void confirmReleased(String claimId);
}

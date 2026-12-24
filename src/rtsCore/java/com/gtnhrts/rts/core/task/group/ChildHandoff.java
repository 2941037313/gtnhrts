package com.gtnhrts.rts.core.task.group;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.ledger.ClaimState;
import com.gtnhrts.rts.api.ledger.SupplyClaim;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Read-only C02 child supply claim handoff classification. */
public final class ChildHandoff {
    private ChildHandoff() { }

    public static List<SupplyClaim> openClaims(Collection<SupplyClaim> claims) {
        Objects.requireNonNull(claims, "claims");
        List<SupplyClaim> open = new ArrayList<>();
        for (SupplyClaim claim : claims) {
            Objects.requireNonNull(claim, "claim");
            if (claim.state() == ClaimState.PENDING || claim.state() == ClaimState.AVAILABLE) open.add(claim);
        }
        open.sort(Comparator.comparing(c -> c.claimId().canonical()));
        return List.copyOf(open);
    }

    public static boolean usableByParent(SupplyClaim claim, TaskId parentId) {
        return claim != null && parentId != null && claim.state() == ClaimState.AVAILABLE
                && parentId.equals(claim.parentTaskId());
    }

    public static boolean linkValid(SupplyClaim claim, TaskId parentId, TaskId childId) {
        return claim != null && parentId != null && childId != null
                && parentId.equals(claim.parentTaskId()) && childId.equals(claim.childTaskId());
    }

    public static boolean requiresRelease(SupplyClaim claim, TaskId childId, TaskState childState) {
        if (claim == null || childId == null || childState == null) return false;
        if (childState != TaskState.FAILED && childState != TaskState.CANCELLED) return false;
        return childId.equals(claim.childTaskId())
                && (claim.state() == ClaimState.PENDING || claim.state() == ClaimState.AVAILABLE);
    }
}

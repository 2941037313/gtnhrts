package com.gtnhrts.rts.core.perm;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Result of one startup assembly pass. Issues are ordered and never mutate the retained policy. */
public record PermissionAssembly(PermissionPolicy policy, List<PermissionIssue> issues) {

    public PermissionAssembly {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(issues, "issues");
        List<PermissionIssue> copy = new ArrayList<>();
        for (PermissionIssue issue : issues) {
            copy.add(Objects.requireNonNull(issue, "issue"));
        }
        copy.sort(Comparator.comparing(PermissionIssue::subjectRef)
                .thenComparing(PermissionIssue::capability));
        issues = List.copyOf(copy);
    }
}

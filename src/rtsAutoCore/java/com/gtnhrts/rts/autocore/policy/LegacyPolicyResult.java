package com.gtnhrts.rts.autocore.policy;

import java.util.ArrayList;
import java.util.List;

public record LegacyPolicyResult(PolicyRules rules, List<PolicyImportIssue> issues) {
    public LegacyPolicyResult {
        if (rules == null || issues == null) throw new IllegalArgumentException(PolicyCodes.INVALID_PARAMETER);
        List<PolicyImportIssue> copy = new ArrayList<>();
        for (PolicyImportIssue issue : issues) {
            if (issue == null) throw new IllegalArgumentException(PolicyCodes.INVALID_RULE_MESSAGE_KEY);
            copy.add(issue);
        }
        issues = List.copyOf(copy);
    }

    public boolean hasUnmapped() {
        return !issues.isEmpty();
    }
}

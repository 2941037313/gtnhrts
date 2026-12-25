package com.gtnhrts.rts.archcore.wire.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Immutable deterministic issue collection; primary() uses C06 024&gt;025&gt;023&gt;022. */
public record WireRuleCheck(boolean valid, List<WireRuleIssue> issues) {

    private static final Comparator<WireRuleIssue> ORDER = Comparator.comparingInt(WireRuleIssue::priority)
            .thenComparing(issue -> issue.pos() == null ? Integer.MIN_VALUE : issue.pos().x())
            .thenComparing(issue -> issue.pos() == null ? Integer.MIN_VALUE : issue.pos().y())
            .thenComparing(issue -> issue.pos() == null ? Integer.MIN_VALUE : issue.pos().z())
            .thenComparing(WireRuleIssue::code).thenComparing(WireRuleIssue::detail);

    public WireRuleCheck {
        Objects.requireNonNull(issues, "issues");
        List<WireRuleIssue> copy = new ArrayList<>(issues);
        for (WireRuleIssue issue : copy) {
            Objects.requireNonNull(issue, "issue");
        }
        copy.sort(ORDER);
        issues = List.copyOf(copy);
        if (valid != issues.isEmpty()) {
            throw new IllegalArgumentException("valid must equal issues.isEmpty()");
        }
    }

    public static WireRuleCheck ok() {
        return new WireRuleCheck(true, List.of());
    }

    public static WireRuleCheck failed(List<WireRuleIssue> issues) {
        Objects.requireNonNull(issues, "issues");
        if (issues.isEmpty()) {
            throw new IllegalArgumentException("failed check needs at least one issue");
        }
        return new WireRuleCheck(false, issues);
    }

    public WireRuleIssue primary() {
        return issues.isEmpty() ? null : issues.get(0);
    }
}

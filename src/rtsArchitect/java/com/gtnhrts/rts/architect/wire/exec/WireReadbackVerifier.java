package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.archcore.wire.model.WireGraph;
import com.gtnhrts.rts.archcore.wire.model.WireGraphBuilder;
import com.gtnhrts.rts.archcore.wire.model.WireGraphValidator;
import com.gtnhrts.rts.archcore.wire.model.WireObservedView;
import com.gtnhrts.rts.archcore.wire.model.WireRuleCheck;
import com.gtnhrts.rts.archcore.wire.model.WireRuleIssue;
import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.api.wire.WireConstraints;
import com.gtnhrts.rts.api.wire.WireRoute;
import com.gtnhrts.rts.api.wire.WiringSpec;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/** Delegates expected graph construction and observed validation entirely to frozen P096. */
public final class WireReadbackVerifier {
    private WireReadbackVerifier() { }

    public static WireReadbackResult verify(WiringSpec spec, WireRoute route, WireTypeCatalog catalog,
            WireObservedView observed) {
        if (spec == null || route == null || catalog == null || observed == null) {
            return failed(new WireRuleIssue(WireRuleIssue.WIRE_NO_ROUTE, null, "observation-missing"));
        }
        // Placed/reused cells are now existing; validation uses the same spec with reuse enabled.
        WiringSpec readSpec = new WiringSpec(spec.wiringId(), spec.dimension(), spec.family(), spec.cableId(),
                spec.endpoints(), spec.constraints(), spec.junctionAllowed(), true);
        WireGraphBuilder.Result built;
        try {
            built = WireGraphBuilder.build(readSpec, route.path(), catalog, observed);
        } catch (RuntimeException malformed) {
            return failed(new WireRuleIssue(WireRuleIssue.WIRE_NO_ROUTE, null, "graph-build-failed"));
        }
        LinkedHashSet<WireRuleIssue> issues = new LinkedHashSet<>();
        if (built != null && !built.issues().isEmpty()) issues.addAll(built.issues());
        if (built != null && built.valid()) {
            WireGraph graph = built.graph().orElseThrow();
            WireRuleCheck checked = WireGraphValidator.validate(readSpec, graph, observed);
            if (checked != null && !checked.valid()) issues.addAll(checked.issues());
        }
        if (issues.isEmpty() && (built == null || !built.valid())) {
            issues.add(new WireRuleIssue(WireRuleIssue.WIRE_NO_ROUTE, null, "incomplete-readback"));
        }
        List<WireRuleIssue> all = new ArrayList<>(issues);
        if (all.isEmpty()) return new WireReadbackResult(List.of(), List.of(), "", null, "verified");
        WireRuleIssue primary = selectPrimary(all);
        List<WireRuleIssue> crosses = all.stream()
                .filter(i -> WireRuleIssue.WIRE_CROSS_NOT_CONNECTED.equals(i.code())).toList();
        return new WireReadbackResult(all, crosses, primary.code(), primary.pos(), primary.detail());
    }

    private static WireRuleIssue selectPrimary(List<WireRuleIssue> issues) {
        WireRuleIssue best = issues.get(0);
        for (WireRuleIssue issue : issues) {
            int a = issue.priority(), b = best.priority();
            if (a < b || (a == b && detailRank(issue.detail()) < detailRank(best.detail()))) best = issue;
        }
        return best;
    }
    private static int detailRank(String detail) {
        if ("unloaded".equals(detail)) return 0;
        if ("missing-block".equals(detail)) return 1;
        if ("cable-mismatch".equals(detail)) return 2;
        if ("wrong-meta".equals(detail) || "wrong-block".equals(detail)) return 3;
        if ("missing-connection".equals(detail) || "extra-connection".equals(detail)) return 4;
        return 5;
    }
    private static WireReadbackResult failed(WireRuleIssue issue) {
        return new WireReadbackResult(List.of(issue), List.of(), issue.code(), issue.pos(), issue.detail());
    }
}

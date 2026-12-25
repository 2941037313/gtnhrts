package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.recipe.direction.DirectionContext;
import com.gtnhrts.rts.autocore.recipe.direction.DirectionDecision;
import com.gtnhrts.rts.autocore.recipe.direction.DirectionFilter;
import com.gtnhrts.rts.autocore.recipe.direction.RouteOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** P056 direction filter plus P061-order hook application for one resource key. */
final class RouteExpander {

    record Expanded(DirectionDecision decision, List<RouteOption> ordered) {
        Expanded {
            Objects.requireNonNull(decision, "decision");
            ordered = List.copyOf(Objects.requireNonNull(ordered, "ordered"));
        }
    }

    private final PlanRequestView request;
    private final RouteOrder routeOrder;

    RouteExpander(PlanRequestView request, RouteOrder routeOrder) {
        this.request = Objects.requireNonNull(request, "request");
        this.routeOrder = Objects.requireNonNull(routeOrder, "routeOrder");
    }

    Expanded expand(ResourceKey key, int need, AllocationLedger ledger,
            Set<ResourceKey> reservedToolKeys, int stageIndex) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(ledger, "ledger");
        Objects.requireNonNull(reservedToolKeys, "reservedToolKeys");
        PlanPolicy policy = request.policy();
        Goal subGoal = new Goal(key, Math.max(1, need));
        DirectionContext context = new DirectionContext(key, subGoal, policy,
                ledger.availableForOrdering(), reservedToolKeys);
        DirectionDecision decision = DirectionFilter.evaluate(request.catalog(), context);
        List<RouteOption> ordered = new ArrayList<>(decision.eligible());
        ordered.sort((left, right) -> {
            int cmp = routeOrder.compare(new RouteOrder.RouteFacts(left, stageIndex),
                    new RouteOrder.RouteFacts(right, stageIndex));
            if (cmp != 0) {
                return cmp;
            }
            cmp = left.recipe().id().canonical().compareTo(right.recipe().id().canonical());
            if (cmp != 0) {
                return cmp;
            }
            return Comparator.comparingInt((RouteOption option) -> option.kind().ordinal())
                    .thenComparing(RouteOption::pinned)
                    .thenComparing(RouteOption::probabilistic)
                    .compare(left, right);
        });
        return new Expanded(decision, ordered);
    }

    /** Minimal immutable view over PlanRequest so helper classes do not alias public API types. */
    record PlanRequestView(com.gtnhrts.rts.api.recipe.RecipeCatalog catalog, PlanPolicy policy) {
        PlanRequestView {
            Objects.requireNonNull(catalog, "catalog");
            Objects.requireNonNull(policy, "policy");
        }
    }
}

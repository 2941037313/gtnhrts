package com.gtnhrts.rts.autocore.plan.cost;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

/**
 * Lexicographic per-term comparator. Terms are never summed, weighted, priced or converted;
 * only terms listed in policy.costOrder participate, in the policy's order.
 */
public final class CostModel {
    private CostModel() { }
    public static Comparator<RouteCandidate> comparator(PlanPolicy policy) {
        CostOrderValidator.validate(policy);
        final List<CostTerm> order = List.copyOf(policy.costOrder());
        return (left, right) -> compareValidated(left, right, order);
    }
    public static int compare(RouteCandidate left, RouteCandidate right, PlanPolicy policy) {
        CostOrderValidator.validate(policy);
        return compareValidated(left, right, policy.costOrder());
    }
    private static int compareValidated(RouteCandidate left, RouteCandidate right, List<CostTerm> order) {
        if (left == null || right == null)
            throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": candidates required");
        for (CostTerm term : order) {
            int comparison = switch (term) {
                case PIN -> Integer.compare(left.pinned() ? 0 : 1, right.pinned() ? 0 : 1);
                case RECYCLE -> Integer.compare(left.recycle() ? 1 : 0, right.recycle() ? 1 : 0);
                case TINKERS -> Integer.compare(left.tinkersUses(), right.tinkersUses());
                case MATERIAL -> compareMaterial(left.materialBase(), right.materialBase());
                case DURATION -> Long.compare(left.durationTicks(), right.durationTicks());
                case MACHINE_TIER -> Integer.compare(left.machineTier(), right.machineTier());
                case RECIPE_ID -> left.recipeId().canonical().compareTo(right.recipeId().canonical());
            };
            if (comparison != 0) return comparison;
        }
        return TieBreak.compare(left, right);
    }
    /** Compare canonical base-resource vectors key-by-key; units are never converted/summed. */
    public static int compareMaterial(Map<ResourceKey, Long> left, Map<ResourceKey, Long> right) {
        Map<ResourceKey, Long> a = CostVector.normalizeMaterial(left);
        Map<ResourceKey, Long> b = CostVector.normalizeMaterial(right);
        TreeSet<ResourceKey> union = new TreeSet<>(Comparator.comparing(ResourceKey::canonical));
        union.addAll(a.keySet());
        union.addAll(b.keySet());
        for (ResourceKey key : union) {
            int comparison = Long.compare(a.getOrDefault(key, 0L), b.getOrDefault(key, 0L));
            if (comparison != 0) return comparison;
        }
        return 0;
    }
}

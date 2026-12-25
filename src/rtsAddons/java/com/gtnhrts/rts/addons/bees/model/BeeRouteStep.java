package com.gtnhrts.rts.addons.bees.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * One mutation step in a planned route. {@code uncertain} is true whenever any declared condition
 * is not OBSERVED; source probabilities never appear as a boolean guarantee.
 */
public record BeeRouteStep(BeeSpeciesId parentA, BeeSpeciesId parentB, BeeSpeciesId child,
        List<BeeMutationRule.Condition> conditions, boolean uncertain, BeeEvidence evidence) {

    public BeeRouteStep {
        Objects.requireNonNull(parentA, "parentA");
        Objects.requireNonNull(parentB, "parentB");
        Objects.requireNonNull(child, "child");
        Objects.requireNonNull(evidence, "evidence");
        conditions = BeeMutationRule.normalizeConditions(conditions);
        for (BeeMutationRule.Condition condition : conditions) {
            if (condition.violated()) {
                throw new IllegalArgumentException("a route step cannot carry a violated rule condition");
            }
        }
        boolean anyUncertain = false;
        for (BeeMutationRule.Condition condition : conditions) {
            if (!condition.satisfied()) {
                anyUncertain = true;
            }
        }
        uncertain = uncertain || anyUncertain;
    }

    public static BeeRouteStep fromRule(BeeMutationRule rule) {
        Objects.requireNonNull(rule, "rule");
        if (rule.hasViolatedCondition()) {
            throw new IllegalArgumentException("violated rule cannot be planned");
        }
        String chance = rule.chance() == null ? "unknown" : Double.toString(rule.chance());
        BeeEvidence evidence = BeeEvidence.rule("catalog:" + rule.source(), rule.version(),
                "rule=" + rule.signature() + ";chance=" + chance);
        return new BeeRouteStep(rule.parentA(), rule.parentB(), rule.child(), rule.conditions(),
                !rule.conditionsSatisfied(), evidence);
    }

    /** Stable textual rule identity ({@code parentA+parentB->child}); no chance/condition suffix. */
    public String ruleSignature() {
        return parentA.canonical() + "+" + parentB.canonical() + "->" + child.canonical();
    }

    public List<String> uncertainConditionKeys() {
        List<String> keys = new ArrayList<>();
        for (BeeMutationRule.Condition condition : conditions) {
            if (!condition.satisfied()) {
                keys.add(condition.key());
            }
        }
        return List.copyOf(keys);
    }

    public long uncertainConditionCount() {
        return conditions.stream().filter(condition -> !condition.satisfied()).count();
    }

    public int knownConditionCount() {
        return conditions.size() - (int) uncertainConditionCount();
    }
}

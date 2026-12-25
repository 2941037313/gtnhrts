package com.gtnhrts.rts.addons.crops.model;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Declarative mutation path between an unordered parent pair and one child species. It carries a
 * relative positive weight (never a probability, percentage or guarantee), optional parent stat
 * thresholds and an optional environment requirement. No random sampling exists in this model.
 */
public final class MutationRule {

    private static final Pattern RULE_ID = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:-]{0,95}");

    private final String ruleId;
    private final ParentPair parents;
    private final CropSpeciesId child;
    private final CropStats minParentStats;
    private final CropRequirement environment;
    private final double weight;
    private final String sourceId;
    private final String sourceVersion;

    public MutationRule(String ruleId, ParentPair parents, CropSpeciesId child, CropStats minParentStats,
            CropRequirement environment, double weight, String sourceId, String sourceVersion) {
        this.ruleId = Objects.requireNonNull(ruleId, "ruleId");
        if (!RULE_ID.matcher(ruleId).matches()) {
            throw new IllegalArgumentException("invalid ruleId");
        }
        this.parents = Objects.requireNonNull(parents, "parents");
        this.child = Objects.requireNonNull(child, "child");
        this.minParentStats = Objects.requireNonNull(minParentStats, "minParentStats");
        this.environment = environment;
        if (!Double.isFinite(weight) || weight <= 0.0d) {
            throw new IllegalArgumentException("weight must be finite and > 0");
        }
        this.weight = weight;
        this.sourceId = CropSpecies.validateSourceId(sourceId);
        this.sourceVersion = CropSpecies.validateSourceVersion(sourceVersion);
    }

    public String ruleId() {
        return ruleId;
    }

    public ParentPair parents() {
        return parents;
    }

    public CropSpeciesId child() {
        return child;
    }

    public CropStats minParentStats() {
        return minParentStats;
    }

    /** Optional environment requirement; null means no environment condition was declared. */
    public CropRequirement environment() {
        return environment;
    }

    public double weight() {
        return weight;
    }

    public String sourceId() {
        return sourceId;
    }

    public String sourceVersion() {
        return sourceVersion;
    }

    public String signature() {
        return ruleId + "@" + sourceId + ":" + sourceVersion;
    }

    public boolean requiresParentStats() {
        return !minParentStats.isZero();
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof MutationRule rule)) {
            return false;
        }
        return ruleId.equals(rule.ruleId) && parents.equals(rule.parents) && child.equals(rule.child)
                && minParentStats.equals(rule.minParentStats) && Objects.equals(environment, rule.environment)
                && Double.compare(weight, rule.weight) == 0 && sourceId.equals(rule.sourceId)
                && sourceVersion.equals(rule.sourceVersion);
    }

    @Override
    public int hashCode() {
        return Objects.hash(ruleId, parents, child, minParentStats, environment, weight, sourceId, sourceVersion);
    }

    @Override
    public String toString() {
        return "MutationRule[" + signature() + " " + parents.canonical() + "->" + child.canonical() + "]";
    }
}

package com.gtnhrts.rts.addons.crops.model;

import java.util.Objects;

/**
 * One structurally possible mutation path. A candidate is not a guaranteed result and is not
 * ordered as a prediction; {@link #weight()} is only source-declared relative metadata.
 */
public record MutationCandidate(MutationRule rule) {

    public MutationCandidate {
        Objects.requireNonNull(rule, "rule");
    }

    public String ruleId() {
        return rule.ruleId();
    }

    public ParentPair parents() {
        return rule.parents();
    }

    public CropSpeciesId child() {
        return rule.child();
    }

    public double weight() {
        return rule.weight();
    }

    public String sourceId() {
        return rule.sourceId();
    }

    public String sourceVersion() {
        return rule.sourceVersion();
    }
}

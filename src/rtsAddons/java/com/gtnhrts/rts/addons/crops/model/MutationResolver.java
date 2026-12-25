package com.gtnhrts.rts.addons.crops.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.TreeSet;

/**
 * Structural mutation resolver: returns every rule-declared, structurally possible candidate for
 * an unordered parent pair. It never samples, never calculates probabilities, never picks a
 * unique result and never falls back to a similar name. Missing parent species/stats/unknown
 * environment produce explicit unknown/unavailable reasons and no candidate for that rule.
 */
public final class MutationResolver {

    public record Resolution(CropSpeciesId parentA, CropSpeciesId parentB, List<MutationCandidate> candidates,
            List<String> unknownRequirements, List<String> unavailableReasons) {

        public Resolution {
            Objects.requireNonNull(parentA, "parentA");
            Objects.requireNonNull(parentB, "parentB");
            List<MutationCandidate> candidateCopy = new ArrayList<>();
            for (MutationCandidate candidate : Objects.requireNonNull(candidates, "candidates")) {
                candidateCopy.add(Objects.requireNonNull(candidate, "candidate"));
            }
            candidateCopy.sort((left, right) -> {
                int byWeight = Double.compare(right.weight(), left.weight());
                if (byWeight != 0) {
                    return byWeight;
                }
                int byRule = left.ruleId().compareTo(right.ruleId());
                return byRule != 0 ? byRule : left.child().compareTo(right.child());
            });
            candidates = Collections.unmodifiableList(candidateCopy);
            unknownRequirements = tokens(unknownRequirements);
            unavailableReasons = tokens(unavailableReasons);
        }

        private static List<String> tokens(List<String> raw) {
            TreeSet<String> sorted = new TreeSet<>();
            for (String token : Objects.requireNonNull(raw, "tokens")) {
                String present = Objects.requireNonNull(token, "token").trim();
                if (present.isEmpty() || present.length() > 180) {
                    throw new IllegalArgumentException("reason token must be 1..180 characters");
                }
                for (int i = 0; i < present.length(); i++) {
                    char c = present.charAt(i);
                    if (c < 0x20 || c == 0x7f) {
                        throw new IllegalArgumentException("reason token must not contain control characters");
                    }
                }
                sorted.add(present);
            }
            return Collections.unmodifiableList(new ArrayList<>(sorted));
        }

        public boolean hasCandidates() {
            return !candidates.isEmpty();
        }

        public List<MutationCandidate> candidatesFor(CropSpeciesId child) {
            List<MutationCandidate> matches = new ArrayList<>();
            for (MutationCandidate candidate : candidates) {
                if (candidate.child().equals(child)) {
                    matches.add(candidate);
                }
            }
            return List.copyOf(matches);
        }

        public OptionalDouble highestWeight() {
            if (candidates.isEmpty()) {
                return OptionalDouble.empty();
            }
            return OptionalDouble.of(candidates.get(0).weight());
        }
    }

    private MutationResolver() {
    }

    public static Resolution resolve(CropCatalog catalog, CropSpeciesId parentA, CropSpeciesId parentB,
            CropStats parentAStats, CropStats parentBStats) {
        return resolve(catalog, parentA, parentB, parentAStats, parentBStats, null);
    }

    /**
     * @param parentAStats observed stats of parentA; null means attributes unknown
     * @param parentBStats observed stats of parentB; null means attributes unknown
     * @param environmentSite optional observed environment for rules that declare an environment
     *                        requirement; null means environment unknown for such rules
     */
    public static Resolution resolve(CropCatalog catalog, CropSpeciesId parentA, CropSpeciesId parentB,
            CropStats parentAStats, CropStats parentBStats, CropSite environmentSite) {
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(parentA, "parentA");
        Objects.requireNonNull(parentB, "parentB");
        ParentPair pair = ParentPair.of(parentA, parentB);
        TreeSet<String> unavailable = new TreeSet<>();
        TreeSet<String> unknown = new TreeSet<>();
        boolean parentAKnown = catalog.speciesById(parentA).isPresent();
        boolean parentBKnown = catalog.speciesById(parentB).isPresent();
        if (!parentAKnown) {
            unavailable.add("unknownParent:" + parentA.canonical());
        }
        if (!parentBKnown) {
            unavailable.add("unknownParent:" + parentB.canonical());
        }
        if (!parentAKnown || !parentBKnown) {
            return new Resolution(parentA, parentB, List.of(), List.copyOf(unknown), List.copyOf(unavailable));
        }
        List<MutationRule> rules = catalog.mutationsFor(pair);
        if (rules.isEmpty()) {
            unavailable.add("noRuleForPair:" + pair.canonical());
            return new Resolution(parentA, parentB, List.of(), List.of(), List.copyOf(unavailable));
        }
        List<MutationCandidate> candidates = new ArrayList<>();
        for (MutationRule rule : rules) {
            boolean ruleUnknown = false;
            boolean ruleRejected = false;
            if (rule.requiresParentStats()) {
                for (CropSpeciesId species : List.of(pair.first(), pair.second())) {
                    if (!rule.parents().contains(species)) {
                        continue;
                    }
                    CropStats observed = statsOf(species, parentA, parentB, parentAStats, parentBStats);
                    if (observed == null) {
                        unknown.add("statsUnknown:" + rule.ruleId() + ":" + species.canonical());
                        ruleUnknown = true;
                    } else if (!observed.meets(rule.minParentStats())) {
                        unavailable.add("statsBelowThreshold:" + rule.ruleId() + ":" + species.canonical());
                        ruleRejected = true;
                    }
                }
            }
            if (ruleUnknown) {
                continue;
            }
            if (ruleRejected) {
                continue;
            }
            if (rule.environment() != null) {
                if (environmentSite == null) {
                    unknown.add("environmentUnknown:" + rule.ruleId());
                    continue;
                }
                CropRequirementEvaluator.RequirementCheck check =
                        CropRequirementEvaluator.check(rule.environment(), environmentSite);
                if (check.status() == FieldEvaluation.Status.INVALID) {
                    unavailable.add("environmentUnsatisfied:" + rule.ruleId());
                    continue;
                }
                if (check.status() == FieldEvaluation.Status.UNKNOWN) {
                    unknown.add("environmentUnknown:" + rule.ruleId());
                    continue;
                }
            }
            candidates.add(new MutationCandidate(rule));
        }
        return new Resolution(parentA, parentB, candidates, new ArrayList<>(unknown), new ArrayList<>(unavailable));
    }

    private static CropStats statsOf(CropSpeciesId species, CropSpeciesId parentA, CropSpeciesId parentB,
            CropStats parentAStats, CropStats parentBStats) {
        if (species.equals(parentA) && species.equals(parentB)) {
            return parentAStats != null ? parentAStats : parentBStats;
        }
        if (species.equals(parentA)) {
            return parentAStats;
        }
        if (species.equals(parentB)) {
            return parentBStats;
        }
        return null;
    }
}

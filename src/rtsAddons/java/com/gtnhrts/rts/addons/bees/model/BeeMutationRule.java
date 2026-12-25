package com.gtnhrts.rts.addons.bees.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One directed mutation declaration read from source data: the species pair
 * {@code parentA}/{@code parentB} may produce {@code child}. Either parent may be the princess or
 * the drone; the pair is symmetric as a breeding combination (selfing only if a rule declares
 * parentA == parentB). {@code chance} is nullable source data and is never treated as a promise.
 */
public final class BeeMutationRule {

    private static final Pattern CONDITION_KEY = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:/-]{0,127}");
    private static final int MAX_CONDITIONS = 32;
    private static final Pattern SOURCE = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:/-]{0,63}");
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:+-]{0,31}");

    /**
     * Observed state of one condition. OBSERVED means observed and satisfied; UNOBSERVED means it
     * was not observed yet; UNKNOWN means it cannot be determined from the source. VIOLATED is an
     * extra, additive state meaning observed but not satisfied, needed to report BLOCKED hives.
     */
    public enum ConditionState {
        OBSERVED,
        UNOBSERVED,
        UNKNOWN,
        VIOLATED
    }

    /** One canonical condition token. Never localized text and never a source display name. */
    public record Condition(String key, ConditionState state) {

        public Condition {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(state, "state");
            if (!CONDITION_KEY.matcher(key).matches()) {
                throw new IllegalArgumentException("invalid condition key");
            }
        }

        public static Condition observed(String key) {
            return new Condition(key, ConditionState.OBSERVED);
        }

        public static Condition unobserved(String key) {
            return new Condition(key, ConditionState.UNOBSERVED);
        }

        public static Condition unknown(String key) {
            return new Condition(key, ConditionState.UNKNOWN);
        }

        public static Condition violated(String key) {
            return new Condition(key, ConditionState.VIOLATED);
        }

        public boolean satisfied() {
            return state == ConditionState.OBSERVED;
        }

        public boolean uncertain() {
            return state == ConditionState.UNOBSERVED || state == ConditionState.UNKNOWN;
        }

        public boolean violated() {
            return state == ConditionState.VIOLATED;
        }
    }

    private final BeeSpeciesId parentA;
    private final BeeSpeciesId parentB;
    private final BeeSpeciesId child;
    private final List<Condition> conditions;
    private final Double chance;
    private final String source;
    private final String version;
    private final String signature;

    public BeeMutationRule(BeeSpeciesId parentA, BeeSpeciesId parentB, BeeSpeciesId child,
            Collection<Condition> conditions, Double chance, String source, String version) {
        this.parentA = Objects.requireNonNull(parentA, "parentA");
        this.parentB = Objects.requireNonNull(parentB, "parentB");
        this.child = Objects.requireNonNull(child, "child");
        this.conditions = normalizeConditions(conditions);
        if (chance != null && (!Double.isFinite(chance) || chance < 0.0d || chance > 1.0d)) {
            throw new IllegalArgumentException("chance must be null or in [0, 1]");
        }
        this.chance = chance;
        this.source = requireToken(source, SOURCE, "source");
        this.version = requireToken(version, VERSION, "version");
        this.signature = parentA.canonical() + "+" + parentB.canonical() + "->" + child.canonical()
                + "@" + this.source + ":" + this.version;
    }

    static List<Condition> normalizeConditions(Collection<Condition> conditions) {
        Objects.requireNonNull(conditions, "conditions");
        if (conditions.size() > MAX_CONDITIONS) {
            throw new IllegalArgumentException("too many conditions");
        }
        List<Condition> copy = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (Condition condition : conditions) {
            Condition present = Objects.requireNonNull(condition, "condition");
            if (!keys.add(present.key())) {
                throw new IllegalArgumentException("duplicate condition key");
            }
            copy.add(present);
        }
        copy.sort(Comparator.comparing(Condition::key).thenComparing(condition -> condition.state().ordinal()));
        return Collections.unmodifiableList(copy);
    }

    private static String requireToken(String value, Pattern pattern, String name) {
        Objects.requireNonNull(value, name);
        if (!pattern.matcher(value).matches()) {
            throw new IllegalArgumentException("invalid " + name);
        }
        return value;
    }

    public BeeSpeciesId parentA() {
        return parentA;
    }

    public BeeSpeciesId parentB() {
        return parentB;
    }

    public BeeSpeciesId child() {
        return child;
    }

    public List<Condition> conditions() {
        return conditions;
    }

    /** Source-declared chance in [0, 1], or null when unknown; never a guarantee. */
    public Double chance() {
        return chance;
    }

    public String source() {
        return source;
    }

    public String version() {
        return version;
    }

    public String signature() {
        return signature;
    }

    public boolean conditionsSatisfied() {
        for (Condition condition : conditions) {
            if (!condition.satisfied()) {
                return false;
            }
        }
        return true;
    }

    public boolean hasViolatedCondition() {
        for (Condition condition : conditions) {
            if (condition.violated()) {
                return true;
            }
        }
        return false;
    }

    public List<String> uncertainConditionKeys() {
        List<String> keys = new ArrayList<>();
        for (Condition condition : conditions) {
            if (condition.uncertain()) {
                keys.add(condition.key());
            }
        }
        return List.copyOf(keys);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof BeeMutationRule rule)) {
            return false;
        }
        return parentA.equals(rule.parentA) && parentB.equals(rule.parentB) && child.equals(rule.child)
                && conditions.equals(rule.conditions) && Objects.equals(chance, rule.chance)
                && source.equals(rule.source) && version.equals(rule.version);
    }

    @Override
    public int hashCode() {
        return Objects.hash(parentA, parentB, child, conditions, chance, source, version);
    }

    @Override
    public String toString() {
        return signature;
    }
}

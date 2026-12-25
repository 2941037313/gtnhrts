package com.gtnhrts.rts.addons.bees.model;

import com.gtnhrts.rts.api.resource.ResourceAmount;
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
 * One product declaration for a species. Outputs are canonical P030/P050 resource keys; an output
 * key unknown to other catalogs is preserved verbatim and never remapped by display name.
 * {@code chance} is nullable source data and never predicts actual production.
 */
public final class BeeProductRule {

    private static final Pattern SOURCE = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:/-]{0,63}");
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:+-]{0,31}");
    private static final int MAX_OUTPUTS = 16;

    private final BeeSpeciesId species;
    private final List<ResourceAmount> outputs;
    private final List<BeeMutationRule.Condition> conditions;
    private final Double chance;
    private final String source;
    private final String version;
    private final String signature;

    public BeeProductRule(BeeSpeciesId species, Collection<ResourceAmount> outputs,
            Collection<BeeMutationRule.Condition> conditions, Double chance, String source, String version) {
        this.species = Objects.requireNonNull(species, "species");
        Objects.requireNonNull(outputs, "outputs");
        if (outputs.isEmpty() || outputs.size() > MAX_OUTPUTS) {
            throw new IllegalArgumentException("outputs must contain 1.." + MAX_OUTPUTS + " entries");
        }
        List<ResourceAmount> sorted = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (ResourceAmount output : outputs) {
            ResourceAmount present = Objects.requireNonNull(output, "output");
            if (present.amount() <= 0) {
                throw new IllegalArgumentException("product output amount must be > 0");
            }
            if (!keys.add(present.key().canonical())) {
                throw new IllegalArgumentException("duplicate product output key");
            }
            sorted.add(present);
        }
        sorted.sort(Comparator.comparing((ResourceAmount amount) -> amount.key().canonical())
                .thenComparing(amount -> amount.unit().name()));
        this.outputs = Collections.unmodifiableList(sorted);
        this.conditions = BeeMutationRule.normalizeConditions(conditions);
        if (chance != null && (!Double.isFinite(chance) || chance < 0.0d || chance > 1.0d)) {
            throw new IllegalArgumentException("chance must be null or in [0, 1]");
        }
        this.chance = chance;
        Objects.requireNonNull(source, "source");
        if (!SOURCE.matcher(source).matches()) {
            throw new IllegalArgumentException("invalid source");
        }
        Objects.requireNonNull(version, "version");
        if (!VERSION.matcher(version).matches()) {
            throw new IllegalArgumentException("invalid version");
        }
        this.source = source;
        this.version = version;
        StringBuilder builder = new StringBuilder(species.canonical()).append("->");
        for (ResourceAmount output : sorted) {
            builder.append(output.key().canonical()).append('#').append(output.amount()).append(';');
        }
        this.signature = builder.append('@').append(source).append(':').append(version).toString();
    }

    public BeeSpeciesId species() {
        return species;
    }

    public List<ResourceAmount> outputs() {
        return outputs;
    }

    public List<BeeMutationRule.Condition> conditions() {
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
        for (BeeMutationRule.Condition condition : conditions) {
            if (!condition.satisfied()) {
                return false;
            }
        }
        return true;
    }

    public boolean hasViolatedCondition() {
        for (BeeMutationRule.Condition condition : conditions) {
            if (condition.violated()) {
                return true;
            }
        }
        return false;
    }

    public List<String> uncertainConditionKeys() {
        List<String> keys = new ArrayList<>();
        for (BeeMutationRule.Condition condition : conditions) {
            if (condition.uncertain()) {
                keys.add(condition.key());
            }
        }
        return List.copyOf(keys);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof BeeProductRule rule)) {
            return false;
        }
        return species.equals(rule.species) && outputs.equals(rule.outputs)
                && conditions.equals(rule.conditions) && Objects.equals(chance, rule.chance)
                && source.equals(rule.source) && version.equals(rule.version);
    }

    @Override
    public int hashCode() {
        return Objects.hash(species, outputs, conditions, chance, source, version);
    }

    @Override
    public String toString() {
        return signature;
    }
}

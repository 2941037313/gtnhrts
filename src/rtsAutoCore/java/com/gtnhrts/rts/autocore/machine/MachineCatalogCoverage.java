package com.gtnhrts.rts.autocore.machine;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** Comparison between the groups promised by a catalog and the groups actually published. */
public record MachineCatalogCoverage(Set<String> expected, Set<String> actual, Set<String> missing) {

    public MachineCatalogCoverage {
        expected = sortedSet(expected, "expected");
        actual = sortedSet(actual, "actual");
        missing = sortedSet(missing, "missing");
        TreeSet<String> computedMissing = new TreeSet<>(expected);
        computedMissing.removeAll(actual);
        if (!computedMissing.equals(new TreeSet<>(missing))) {
            throw new IllegalArgumentException("missing groups must equal expected minus actual");
        }
    }

    public static MachineCatalogCoverage compare(Collection<String> expectedGroups,
            MachineCatalog catalog) {
        Objects.requireNonNull(expectedGroups, "expectedGroups");
        Objects.requireNonNull(catalog, "catalog");
        TreeSet<String> expected = new TreeSet<>();
        for (String group : expectedGroups) {
            if (group == null || group.isBlank()) {
                throw new IllegalArgumentException("expected group must not be blank");
            }
            expected.add(group);
        }
        TreeSet<String> actual = new TreeSet<>(catalog.groups());
        TreeSet<String> missing = new TreeSet<>(expected);
        missing.removeAll(actual);
        return new MachineCatalogCoverage(expected, actual, missing);
    }

    public boolean complete() {
        return missing.isEmpty();
    }

    public List<PlanDiagnostic> diagnostics() {
        List<PlanDiagnostic> result = new ArrayList<>();
        for (String group : missing) {
            result.add(MachineDiagnostics.coverageMissing(group));
        }
        return MachineDiagnostics.sorted(result);
    }

    private static Set<String> sortedSet(Set<String> source, String name) {
        Objects.requireNonNull(source, name);
        TreeSet<String> sorted = new TreeSet<>();
        for (String value : source) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(name + " must not contain blank values");
            }
            sorted.add(value);
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(sorted));
    }
}

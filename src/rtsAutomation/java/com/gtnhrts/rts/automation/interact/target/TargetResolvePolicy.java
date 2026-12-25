package com.gtnhrts.rts.automation.interact.target;

import com.gtnhrts.rts.autocore.interact.ReachPolicy;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Injected shape/type sources plus immutable capability and reach policy; no concrete tables. */
public record TargetResolvePolicy(TargetShapeSource shapeSource, TargetTypeClassifier typeClassifier,
        ReachPolicy reachPolicy, Set<String> requiredCapabilities, Set<String> availableCapabilities) {
    public TargetResolvePolicy {
        if (shapeSource == null || typeClassifier == null || reachPolicy == null) {
            throw new IllegalArgumentException("resolver policy ports");
        }
        requiredCapabilities = copy(requiredCapabilities, "requiredCapabilities");
        availableCapabilities = copy(availableCapabilities, "availableCapabilities");
    }

    public static TargetResolvePolicy defaults(TargetShapeSource shapeSource) {
        return new TargetResolvePolicy(shapeSource, new DefaultTargetTypeClassifier(), ReachPolicy.defaults(),
                Set.of(), Set.of());
    }

    public static TargetResolvePolicy of(TargetShapeSource shapeSource, TargetTypeClassifier classifier,
            ReachPolicy reach) {
        return new TargetResolvePolicy(shapeSource, classifier, reach, Set.of(), Set.of());
    }

    public boolean capabilitiesSupported() {
        return availableCapabilities.containsAll(requiredCapabilities);
    }

    private static Set<String> copy(Set<String> source, String name) {
        if (source == null) throw new IllegalArgumentException(name);
        LinkedHashSet<String> copy = new LinkedHashSet<>();
        for (String value : source) {
            if (value == null || value.isEmpty()) throw new IllegalArgumentException(name);
            copy.add(value);
        }
        return Collections.unmodifiableSet(copy);
    }
}

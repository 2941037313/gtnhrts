package com.gtnhrts.rts.archcore.blueprint.model;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintLimits;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable P093 capture policy: standard limits, allow-list, forbidden roots and pivot defaults.
 * It describes data policy only; P079 performs no world capture, NBT/JSON parsing or material lookup.
 */
public record BlueprintCaptureSpec(BlueprintLimits limits, Set<String> allowedBeFields,
        Set<String> forbiddenRoots, PivotRule singleBlockRule, PivotRule multiblockRule) {
    public BlueprintCaptureSpec {
        Objects.requireNonNull(limits); Objects.requireNonNull(singleBlockRule); Objects.requireNonNull(multiblockRule);
        allowedBeFields = Set.copyOf(Objects.requireNonNull(allowedBeFields)); forbiddenRoots = Set.copyOf(Objects.requireNonNull(forbiddenRoots));
    }
    public static BlueprintCaptureSpec standard() {
        return new BlueprintCaptureSpec(BlueprintLimitsSupport.standard(), BlueprintKeys.BE_FIELDS,
                BlueprintKeys.FORBIDDEN_ROOTS, PivotRule.ORIGIN, PivotRule.CONTROLLER);
    }
    public boolean isForbidden(String path) { return path != null && (forbiddenRoots.contains(BlueprintKeys.root(path)) || BlueprintKeys.isForbidden(path)); }
    public boolean isAllowedField(String path) { return !isForbidden(path) && (allowedBeFields.contains(path) || BlueprintKeys.isAllowedBeField(path)); }
    public PivotRule ruleFor(boolean multiblock) { return multiblock ? multiblockRule : singleBlockRule; }
    public PivotRule ruleFor(Blueprint blueprint) { return ruleFor(BlueprintRoles.isMultiblock(blueprint)); }
    /** Appends extra allow-list entries except any path whose root is forbidden; forbidden always wins. */
    public BlueprintCaptureSpec withExtraAllowedBeFields(Collection<String> extra) {
        LinkedHashSet<String> next = new LinkedHashSet<>(allowedBeFields);
        if (extra != null) for (String s : extra) if (s != null && !s.isEmpty() && !isForbidden(s)) next.add(s);
        return new BlueprintCaptureSpec(limits, Collections.unmodifiableSet(next), forbiddenRoots, singleBlockRule, multiblockRule);
    }
}

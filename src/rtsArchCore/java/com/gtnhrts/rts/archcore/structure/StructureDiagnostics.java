package com.gtnhrts.rts.archcore.structure;

import com.gtnhrts.rts.api.blueprint.StructureRole;
import com.gtnhrts.rts.api.build.StructurePart;
import java.util.*;

/** Field-only diagnostics for a template; no localized text, players, inventory or mutable data. */
public record StructureDiagnostics(String templateId, StructureFamily family,
        Map<StructureRole, Integer> roleCounts, List<String> codes) {
    public StructureDiagnostics {
        templateId = templateId == null ? "" : templateId;
        Objects.requireNonNull(family, "family");
        EnumMap<StructureRole, Integer> counts = new EnumMap<>(StructureRole.class);
        for (Map.Entry<StructureRole, Integer> e : Objects.requireNonNull(roleCounts, "roleCounts").entrySet()) {
            Objects.requireNonNull(e.getKey(), "role");
            Objects.requireNonNull(e.getValue(), "count");
            counts.put(e.getKey(), e.getValue());
        }
        roleCounts = Collections.unmodifiableMap(counts);
        codes = List.copyOf(Objects.requireNonNull(codes, "codes"));
    }
    public static StructureDiagnostics of(StructureTemplate template, StructureValidation validation) {
        Objects.requireNonNull(template, "template");
        Objects.requireNonNull(validation, "validation");
        EnumMap<StructureRole, Integer> counts = new EnumMap<>(StructureRole.class);
        if (!template.variable()) {
            for (StructurePart part : template.spec().parts().values())
                counts.merge(part.role(), 1, Integer::sum);
        }
        return new StructureDiagnostics(template.templateId(), template.family(), counts, validation.codes());
    }
}

package com.gtnhrts.rts.archcore.structure;

import java.util.*;

/** Variable Tinkers rules validator; never guesses a fixed template for oversized/unreadable layouts. */
public final class StructureRules {
    public record Observation(int innerWidth, int innerDepth, int innerHeight, int wallHeight, int wallLayers,
            boolean controllerPresent, boolean fuelTankPresent, boolean drainPresent, boolean readable) { }
    private StructureRules() { }
    public static StructureValidation validate(StructureRuleSet rules, Observation observation) {
        Objects.requireNonNull(rules, "rules");
        if (observation == null || !observation.readable())
            return StructureValidation.invalid(StructureCodes.UNREADABLE, "tinkers_layout_unreadable");
        if (observation.innerWidth() < rules.minInnerSide() || observation.innerWidth() > rules.maxInnerSide()
                || observation.innerDepth() < rules.minInnerSide() || observation.innerDepth() > rules.maxInnerSide()
                || observation.innerHeight() <= 0 || observation.wallHeight() < rules.minTotalHeight()
                || observation.wallLayers() < rules.minWallLayers())
            return StructureValidation.invalid(StructureCodes.UNREADABLE, "tinkers_layout_outside_rule_or_unclassifiable");
        List<String> missingCodes = new ArrayList<>();
        List<String> details = new ArrayList<>();
        if (!observation.controllerPresent()) { missingCodes.add(StructureCodes.MISSING); details.add("missing_controller"); }
        if (!observation.fuelTankPresent()) { missingCodes.add(StructureCodes.MISSING); details.add("missing_fuel_tank"); }
        if (!observation.drainPresent()) { missingCodes.add(StructureCodes.MISSING); details.add("missing_drain"); }
        if (!missingCodes.isEmpty()) return StructureValidation.invalid(missingCodes, details);
        return StructureValidation.ok();
    }
}

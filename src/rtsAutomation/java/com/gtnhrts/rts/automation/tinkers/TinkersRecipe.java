package com.gtnhrts.rts.automation.tinkers;

import com.gtnhrts.rts.api.plan.ToolOperation;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Neutral recipe/definition view consumed by the planner. Sources may be P053's smeltery catalogue
 * or the read-only reflective definition probe; this type never reads registries itself.
 */
public record TinkersRecipe(
        String recipeId,
        ToolOperation operation,
        String toolClass,
        String targetSlot,
        String targetMaterial,
        String targetUpgrade,
        List<TinkersStep> steps) {

    public TinkersRecipe {
        TinkersStep.requireToken(recipeId, "recipeId");
        Objects.requireNonNull(operation, "operation");
        if (operation != ToolOperation.REPLACE_PART && operation != ToolOperation.BUILD_NEW) {
            throw new IllegalArgumentException("recipe operation must be REPLACE_PART or BUILD_NEW");
        }
        TinkersStep.requireToken(toolClass, "toolClass");
        targetSlot = TinkersStep.optionalToken(targetSlot, "targetSlot");
        targetMaterial = TinkersStep.optionalToken(targetMaterial, "targetMaterial");
        targetUpgrade = TinkersStep.optionalToken(targetUpgrade, "targetUpgrade");
        steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
        if (steps.isEmpty()) throw new IllegalArgumentException("a recipe needs at least one step");
        Set<String> ids = new HashSet<>();
        for (TinkersStep step : steps) {
            Objects.requireNonNull(step, "step");
            if (!ids.add(step.stepId())) throw new IllegalArgumentException("duplicate stepId " + step.stepId());
        }
        for (TinkersStep step : steps) {
            for (String dependency : step.dependsOn()) {
                if (!ids.contains(dependency)) throw new IllegalArgumentException("unknown dependency " + dependency);
            }
        }
        if (operation == ToolOperation.BUILD_NEW && (!targetSlot.isEmpty() || !targetMaterial.isEmpty()
                || !targetUpgrade.isEmpty())) {
            throw new IllegalArgumentException("BUILD_NEW recipe must not target an existing tool slot");
        }
    }
}

package com.gtnhrts.rts.automation.tinkers;

import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.plan.ToolOperation;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One planned workshop step. All consumed/reused resources are explicit side-effect descriptors;
 * this record never computes recipe yield or performs I/O.
 */
public record TinkersStep(
        String stepId,
        ToolOperation operation,
        TinkersStationType stationType,
        String actionKey,
        String targetSlot,
        String targetMaterial,
        String targetUpgrade,
        Map<ItemKey, Integer> consumeItems,
        Map<FluidKey, Integer> consumeFluids,
        Map<ItemKey, Integer> reusableItems,
        Map<FluidKey, Integer> reusableFluids,
        List<String> dependsOn,
        int windowSlot,
        ClickKind clickKind,
        int button,
        int expectedCount) {

    public TinkersStep {
        requireToken(stepId, "stepId");
        Objects.requireNonNull(operation, "operation");
        if (operation == ToolOperation.INSPECT) throw new IllegalArgumentException("a step cannot be INSPECT");
        Objects.requireNonNull(stationType, "stationType");
        Objects.requireNonNull(actionKey, "actionKey");
        if (!actionKey.startsWith("rts.automation.tinkers.")) throw new IllegalArgumentException("actionKey must be an rts.tinkers key");
        targetSlot = optionalToken(targetSlot, "targetSlot");
        targetMaterial = optionalToken(targetMaterial, "targetMaterial");
        targetUpgrade = optionalToken(targetUpgrade, "targetUpgrade");
        consumeItems = copyItems(consumeItems);
        consumeFluids = copyFluids(consumeFluids);
        reusableItems = copyItems(reusableItems);
        reusableFluids = copyFluids(reusableFluids);
        dependsOn = List.copyOf(Objects.requireNonNull(dependsOn, "dependsOn"));
        if (dependsOn.contains(stepId)) throw new IllegalArgumentException("a step cannot depend on itself");
        Objects.requireNonNull(clickKind, "clickKind");
        if (windowSlot < 0 || button < 0 || expectedCount < 0) {
            throw new IllegalArgumentException("windowSlot/button/expectedCount must be >= 0");
        }
    }

    static void requireToken(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > 128 || !value.matches("[A-Za-z0-9_.:/-]+")) {
            throw new IllegalArgumentException("invalid " + name);
        }
    }

    static String optionalToken(String value, String name) {
        Objects.requireNonNull(value, name);
        if (!value.isEmpty() && (value.length() > 128 || !value.matches("[A-Za-z0-9_.:/-]+"))) {
            throw new IllegalArgumentException("invalid " + name);
        }
        return value;
    }

    private static Map<ItemKey, Integer> copyItems(Map<ItemKey, Integer> source) {
        Map<ItemKey, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> entry : source.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) {
                throw new IllegalArgumentException("item quantities must be positive");
            }
            copy.put(entry.getKey(), entry.getValue());
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Map<FluidKey, Integer> copyFluids(Map<FluidKey, Integer> source) {
        Map<FluidKey, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<FluidKey, Integer> entry : source.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) {
                throw new IllegalArgumentException("fluid quantities must be positive");
            }
            copy.put(entry.getKey(), entry.getValue());
        }
        return Collections.unmodifiableMap(copy);
    }
}

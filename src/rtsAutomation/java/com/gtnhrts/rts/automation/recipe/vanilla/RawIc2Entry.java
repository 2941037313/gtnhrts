package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;
import java.util.Objects;

public record RawIc2Entry(String machineId, List<ItemKey> inputAlternatives, int inputCount,
        List<RawIc2Output> outputs, int durationTicks) {
    public RawIc2Entry {
        if (machineId == null || machineId.isBlank()) throw new IllegalArgumentException("machineId required");
        Objects.requireNonNull(inputAlternatives, "inputAlternatives");
        List<ItemKey> alts = new java.util.ArrayList<>();
        for (ItemKey key : inputAlternatives) {
            if (key == null) throw new NullPointerException("alternative key");
            alts.add(key);
        }
        inputAlternatives = List.copyOf(alts);
        Objects.requireNonNull(outputs, "outputs");
        List<RawIc2Output> outs = new java.util.ArrayList<>();
        for (RawIc2Output out : outputs) {
            if (out == null) throw new NullPointerException("output");
            outs.add(out);
        }
        outputs = List.copyOf(outs);
    }
}

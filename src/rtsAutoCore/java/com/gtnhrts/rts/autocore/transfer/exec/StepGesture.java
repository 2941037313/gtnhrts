package com.gtnhrts.rts.autocore.transfer.exec;

import java.util.List;
import java.util.Objects;

/** Ordered clicks for one step, or one stable fail-closed code with zero clicks. */
public record StepGesture(int stepIndex, List<ClickIntent> intents, String unsupportedCode) {
    public StepGesture {
        if (stepIndex < 0) throw new IllegalArgumentException("stepIndex");
        intents = List.copyOf(Objects.requireNonNull(intents, "intents"));
        if (unsupportedCode != null) {
            if (unsupportedCode.isBlank() || !unsupportedCode.matches("RTS-(RES|INT)-[0-9]{3}") || !intents.isEmpty()) throw new IllegalArgumentException("unsupported gesture shape");
        } else if (intents.isEmpty()) throw new IllegalArgumentException("gesture needs clicks or failure code");
    }
    public boolean supported() { return unsupportedCode == null; }
    public static StepGesture unsupported(int stepIndex, String code) { return new StepGesture(stepIndex, List.of(), Objects.requireNonNull(code)); }
}

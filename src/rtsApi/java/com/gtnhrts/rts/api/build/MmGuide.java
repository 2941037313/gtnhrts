package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import java.util.List;
import java.util.Objects;

/**
 * Guide mapped only from a {@link BuildPlan}: place mode, source corner A, target corner C,
 * transform, array span ({@code count - 1} per axis) and wire material are shown to the player,
 * who executes them with native tool controls. Both {@code steps} and {@code confirmations} are
 * non-empty immutable lists. RTS never simulates right clicks through this type and never charges
 * native execution against a native plan concurrently.
 */
public record MmGuide(
        String placeMode,
        GridPos coordA,
        GridPos coordB,
        GridPos coordC,
        GridPos arraySpan,
        Transform transform,
        List<String> steps,
        List<String> confirmations) {

    public MmGuide {
        Objects.requireNonNull(placeMode, "placeMode");
        Objects.requireNonNull(coordA, "coordA");
        Objects.requireNonNull(coordB, "coordB");
        Objects.requireNonNull(coordC, "coordC");
        Objects.requireNonNull(arraySpan, "arraySpan");
        Objects.requireNonNull(transform, "transform");
        steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
        confirmations = List.copyOf(Objects.requireNonNull(confirmations, "confirmations"));
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("steps must not be empty");
        }
        if (confirmations.isEmpty()) {
            throw new IllegalArgumentException("confirmations must not be empty");
        }
    }
}

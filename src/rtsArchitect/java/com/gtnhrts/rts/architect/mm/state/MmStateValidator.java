package com.gtnhrts.rts.architect.mm.state;

import com.gtnhrts.rts.api.build.MmState;
import com.gtnhrts.rts.api.build.ToolCapability;
import com.gtnhrts.rts.api.build.ToolKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Cross-checks an {@link MmState} with its {@link ToolCapability} for the P100 read-only MM
 * snapshot. It detects contradictory states (undetected without denial, executable with denial,
 * executable with invalid transform or empty mode, mismatched kind/tier/charge/deniedReasons).
 */
public final class MmStateValidator {

    private MmStateValidator() {
    }

    /** Sorted stable problem tokens; empty when the pair is consistent. */
    public static List<String> problems(MmState state, ToolCapability capability) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(capability, "capability");
        List<String> problems = new ArrayList<>();
        if (state.kind() != ToolKind.MATTER_MANIPULATOR) {
            problems.add("kindNotMatterManipulator");
        }
        if (capability.kind() != ToolKind.MATTER_MANIPULATOR) {
            problems.add("capabilityKindNotMatterManipulator");
        }
        if (state.kind() != capability.kind()) {
            problems.add("kindMismatch");
        }
        if (!state.deniedReasons().equals(capability.deniedReasons())) {
            problems.add("deniedReasonsMismatch");
        }
        if (state.tier() != capability.tier()) {
            problems.add("tierMismatch");
        }
        if (state.charge() != capability.charge()) {
            problems.add("chargeMismatch");
        }
        if (!state.detected() && state.deniedReasons().isEmpty()) {
            problems.add("undetectedWithoutDenial");
        }
        if (!capability.canExecute() && capability.deniedReasons().isEmpty()) {
            problems.add("nonExecutableWithoutDenial");
        }
        if (capability.canExecute()) {
            if (capability.readOnly()) {
                problems.add("executableReadOnlyContradiction");
            }
            if (!state.detected()) {
                problems.add("executableUndetectedContradiction");
            }
            if (!state.deniedReasons().isEmpty() || !capability.deniedReasons().isEmpty()) {
                problems.add("executableWithDenial");
            }
            if (state.placeMode().isEmpty()) {
                problems.add("executableWithoutPlaceMode");
            }
            if (!MmTransformReader.isValid(state.transform())) {
                problems.add("executableWithInvalidTransform");
            }
            if (state.charge() <= 0L) {
                problems.add("executableWithoutCharge");
            }
            if (capability.energySufficient() == false) {
                problems.add("executableWithoutEnergy");
            }
            if (state.tier() <= 0) {
                problems.add("executableWithoutTier");
            }
        }
        if (state.detected() && state.deniedReasons().isEmpty() && !MmTransformReader.isValid(state.transform())) {
            problems.add("invalidTransformWithoutDenial");
        }
        problems.sort(String::compareTo);
        return List.copyOf(problems);
    }

    public static boolean isValid(MmState state, ToolCapability capability) {
        return problems(state, capability).isEmpty();
    }

    public static void requireValid(MmState state, ToolCapability capability) {
        List<String> problems = problems(state, capability);
        if (!problems.isEmpty()) {
            throw new IllegalStateException("inconsistent MM state/capability: " + problems);
        }
    }
}

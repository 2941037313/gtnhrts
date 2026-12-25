package com.gtnhrts.rts.architect.mm.state;

import com.gtnhrts.rts.api.build.ToolCapability;
import com.gtnhrts.rts.api.build.ToolKind;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Pure capability evaluation: tier/upgrades/energy/mode/permissions → ToolCapability facts. Any
 * missing, unknown or insufficient fact denies ({@code RTS-BLD-028}); having charge alone is never
 * treated as executable. Denials are complete and sorted. This class never executes anything.
 */
public final class MmCapabilityEvaluator {

    public static final String DENIED_CODE = MmPermission.DENIED_CODE;
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}");

    /**
     * Vocabulary/threshold policy. Baseline recognizes only the explicitly contracted
     * {@code MOVING} mode and no upgrade names; unknown modes/upgrades are denied. P147 updates
     * this policy after recording real MM 0.1.77 values; the evaluator never guesses.
     */
    public record Requirements(int minTier, Set<String> requiredUpgrades, Set<String> knownUpgrades,
            Set<String> knownModes) {

        public Requirements {
            if (minTier < 1 || minTier > 1_000_000) {
                throw new IllegalArgumentException("minTier must be in [1, 1000000]");
            }
            requiredUpgrades = tokens(requiredUpgrades, "requiredUpgrades");
            knownUpgrades = tokens(knownUpgrades, "knownUpgrades");
            knownModes = tokens(knownModes, "knownModes");
            if (!knownUpgrades.containsAll(requiredUpgrades)) {
                throw new IllegalArgumentException("requiredUpgrades must be a subset of knownUpgrades");
            }
        }

        public static Requirements baseline() {
            return new Requirements(1, Set.of(), Set.of(), Set.of("MOVING"));
        }
    }

    public record Input(int tier, long charge, boolean energySufficient, String placeMode,
            Set<String> upgrades, Set<String> modes, int rangeBlocks, MmPermission permission) {

        public Input {
            if (tier < 0 || tier > 1_000_000) {
                throw new IllegalArgumentException("tier must be in [0, 1000000]");
            }
            if (charge < 0) {
                throw new IllegalArgumentException("charge must be >= 0");
            }
            Objects.requireNonNull(placeMode, "placeMode");
            upgrades = tokens(upgrades, "upgrades");
            modes = tokens(modes, "modes");
            if (rangeBlocks < 0 || rangeBlocks > 1_000_000) {
                throw new IllegalArgumentException("rangeBlocks must be in [0, 1000000]");
            }
            Objects.requireNonNull(permission, "permission");
        }
    }

    public record Result(boolean readOnly, boolean canExecute, int tier, int rangeBlocks, long charge,
            boolean energySufficient, Set<String> modes, List<String> deniedReasons) {

        public Result {
            Objects.requireNonNull(modes, "modes");
            Objects.requireNonNull(deniedReasons, "deniedReasons");
            if (canExecute && readOnly) {
                throw new IllegalArgumentException("a read-only tool cannot execute");
            }
            if (canExecute && !deniedReasons.isEmpty()) {
                throw new IllegalArgumentException("canExecute requires empty deniedReasons");
            }
            if (!canExecute && deniedReasons.isEmpty()) {
                throw new IllegalArgumentException("non-executable result requires deniedReasons");
            }
            modes = tokens(modes, "modes");
            deniedReasons = sortedDistinct(deniedReasons);
        }

        public ToolCapability toToolCapability() {
            return new ToolCapability(ToolKind.MATTER_MANIPULATOR, readOnly, canExecute, tier, rangeBlocks,
                    charge, energySufficient, modes, deniedReasons);
        }
    }

    private MmCapabilityEvaluator() {
    }

    public static Result evaluate(Input input, Requirements requirements) {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(requirements, "requirements");
        TreeSet<String> denied = new TreeSet<>();
        if (input.tier() < requirements.minTier()) {
            denied.add(DENIED_CODE + ":tierInsufficient");
        }
        for (String required : requirements.requiredUpgrades()) {
            if (!input.upgrades().contains(required)) {
                denied.add(DENIED_CODE + ":requiredUpgradeMissing:" + required);
            }
        }
        for (String installed : input.upgrades()) {
            if (!requirements.knownUpgrades().contains(installed)) {
                denied.add(DENIED_CODE + ":unknownUpgrade:" + installed);
            }
        }
        if (!input.energySufficient()) {
            denied.add(DENIED_CODE + ":energyInsufficient");
        }
        if (input.charge() <= 0L) {
            denied.add(DENIED_CODE + ":chargeEmpty");
        }
        if (input.rangeBlocks() <= 0) {
            denied.add(DENIED_CODE + ":rangeUnknown");
        }
        if (input.placeMode().isEmpty()) {
            denied.add(DENIED_CODE + ":placeModeMissing");
        } else if (!requirements.knownModes().contains(input.placeMode())) {
            denied.add(DENIED_CODE + ":modeUnknown:" + input.placeMode());
        } else if (!input.modes().contains(input.placeMode())) {
            denied.add(DENIED_CODE + ":modeNotAdvertised:" + input.placeMode());
        }
        for (String advertised : input.modes()) {
            if (!requirements.knownModes().contains(advertised)) {
                denied.add(DENIED_CODE + ":unknownMode:" + advertised);
            }
        }
        denied.addAll(input.permission().deniedReasons());
        boolean canExecute = denied.isEmpty();
        return new Result(!canExecute, canExecute, input.tier(), input.rangeBlocks(), input.charge(),
                input.energySufficient(), input.modes(), new ArrayList<>(denied));
    }

    static Set<String> tokens(Set<String> values, String name) {
        Objects.requireNonNull(values, name);
        if (values.size() > 256) {
            throw new IllegalArgumentException(name + " exceeds 256 entries");
        }
        TreeSet<String> sorted = new TreeSet<>();
        for (String value : values) {
            String present = Objects.requireNonNull(value, name + " entry");
            if (!TOKEN.matcher(present).matches()) {
                throw new IllegalArgumentException("invalid token in " + name);
            }
            sorted.add(present);
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(sorted));
    }

    static List<String> sortedDistinct(List<String> values) {
        Objects.requireNonNull(values, "values");
        TreeSet<String> sorted = new TreeSet<>();
        for (String value : values) {
            String present = Objects.requireNonNull(value, "value").trim();
            if (present.isEmpty() || present.length() > 200) {
                throw new IllegalArgumentException("token must be 1..200 characters");
            }
            for (int i = 0; i < present.length(); i++) {
                char c = present.charAt(i);
                if (c < 0x20 || c == 0x7f) {
                    throw new IllegalArgumentException("token must not contain control characters");
                }
            }
            sorted.add(present);
        }
        return List.copyOf(sorted);
    }
}

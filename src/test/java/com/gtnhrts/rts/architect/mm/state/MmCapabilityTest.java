package com.gtnhrts.rts.architect.mm.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.build.ToolCapability;
import com.gtnhrts.rts.api.build.ToolKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P100 capability evaluation: tier, upgrades, energy/charge, modes, permissions and 028 codes. */
final class MmCapabilityTest {

    private static final MmCapabilityEvaluator.Requirements REQUIREMENTS = new MmCapabilityEvaluator.Requirements(
            2, Set.of("speed"), Set.of("speed", "range"), Set.of("MOVING", "ROTATE"));

    private static MmCapabilityEvaluator.Input input(int tier, long charge, boolean energy, String mode,
            Set<String> upgrades, Set<String> modes, int range, MmPermission permission) {
        return new MmCapabilityEvaluator.Input(tier, charge, energy, mode, upgrades, modes, range, permission);
    }

    private static MmCapabilityEvaluator.Input good() {
        return input(2, 100L, true, "MOVING", Set.of("speed", "range"), Set.of("MOVING", "ROTATE"), 8,
                MmPermission.allAllowed("tooltip"));
    }

    @Test
    void sufficientCapabilitiesAllowOnlyWhenEveryObservedFactIsSufficient() {
        MmCapabilityEvaluator.Result result = MmCapabilityEvaluator.evaluate(good(), REQUIREMENTS);
        assertTrue(result.canExecute());
        assertFalse(result.readOnly());
        assertTrue(result.deniedReasons().isEmpty());
        assertEquals(2, result.tier());
        assertEquals(100L, result.charge());
        assertEquals(8, result.rangeBlocks());
        assertTrue(result.energySufficient());
        assertEquals(Set.of("MOVING", "ROTATE"), result.modes());
        ToolCapability capability = result.toToolCapability();
        assertEquals(ToolKind.MATTER_MANIPULATOR, capability.kind());
        assertFalse(capability.readOnly());
        assertTrue(capability.canExecute());
        assertTrue(capability.deniedReasons().isEmpty());
        assertEquals(2, capability.tier());
        assertEquals(8, capability.rangeBlocks());
        assertEquals(100L, capability.charge());
        assertTrue(capability.energySufficient());
        assertEquals(Set.of("MOVING", "ROTATE"), capability.modes());
        assertThrows(UnsupportedOperationException.class, () -> result.modes().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.deniedReasons().clear());
        assertEquals(MmCapabilityEvaluator.Requirements.baseline().minTier(), 1);
        assertEquals(Set.of("MOVING"), MmCapabilityEvaluator.Requirements.baseline().knownModes());
    }

    @Test
    void tierAndUpgradeShortfallsAreAllPreservedAsStable028Reasons() {
        MmCapabilityEvaluator.Result tier = MmCapabilityEvaluator.evaluate(
                input(1, 100L, true, "MOVING", Set.of("speed"), Set.of("MOVING"), 8,
                        MmPermission.allAllowed("tooltip")), REQUIREMENTS);
        assertFalse(tier.canExecute());
        assertTrue(tier.readOnly());
        assertEquals(List.of("RTS-BLD-028:tierInsufficient"), tier.deniedReasons());

        MmCapabilityEvaluator.Result upgrades = MmCapabilityEvaluator.evaluate(
                input(2, 100L, true, "MOVING", Set.of("bogus"), Set.of("MOVING"), 8,
                        MmPermission.allAllowed("tooltip")), REQUIREMENTS);
        assertFalse(upgrades.canExecute());
        assertTrue(upgrades.deniedReasons().contains("RTS-BLD-028:requiredUpgradeMissing:speed"));
        assertTrue(upgrades.deniedReasons().contains("RTS-BLD-028:unknownUpgrade:bogus"));
        assertEquals(2, upgrades.deniedReasons().size());
        assertTrue(upgrades.deniedReasons().get(0).compareTo(upgrades.deniedReasons().get(1)) < 0);

        MmCapabilityEvaluator.Result unknownZeroTier = MmCapabilityEvaluator.evaluate(
                input(0, 100L, true, "MOVING", Set.of("speed"), Set.of("MOVING"), 8,
                        MmPermission.allAllowed("tooltip")), REQUIREMENTS);
        assertTrue(unknownZeroTier.deniedReasons().contains("RTS-BLD-028:tierInsufficient"));
        assertFalse(unknownZeroTier.canExecute());
    }

    @Test
    void energyAndChargeAreBothRequiredAndHavingChargeAloneNeverExecutes() {
        MmCapabilityEvaluator.Result energyOnly = MmCapabilityEvaluator.evaluate(
                input(2, 100L, false, "MOVING", Set.of("speed", "range"), Set.of("MOVING"), 8,
                        MmPermission.allAllowed("tooltip")), REQUIREMENTS);
        assertFalse(energyOnly.canExecute());
        assertEquals(List.of("RTS-BLD-028:energyInsufficient"), energyOnly.deniedReasons());

        MmCapabilityEvaluator.Result chargeOnly = MmCapabilityEvaluator.evaluate(
                input(2, 0L, true, "MOVING", Set.of("speed", "range"), Set.of("MOVING"), 8,
                        MmPermission.allAllowed("tooltip")), REQUIREMENTS);
        assertFalse(chargeOnly.canExecute());
        assertEquals(List.of("RTS-BLD-028:chargeEmpty"), chargeOnly.deniedReasons());
        assertTrue(chargeOnly.energySufficient());
        assertEquals(0L, chargeOnly.charge());

        MmCapabilityEvaluator.Result neither = MmCapabilityEvaluator.evaluate(
                input(2, 0L, false, "MOVING", Set.of("speed", "range"), Set.of("MOVING"), 8,
                        MmPermission.allAllowed("tooltip")), REQUIREMENTS);
        assertFalse(neither.canExecute());
        assertEquals(List.of("RTS-BLD-028:chargeEmpty", "RTS-BLD-028:energyInsufficient"),
                neither.deniedReasons());

        MmCapabilityEvaluator.Result justEnough = MmCapabilityEvaluator.evaluate(
                input(2, 1L, true, "MOVING", Set.of("speed"), Set.of("MOVING"), 1,
                        MmPermission.allAllowed("tooltip")), REQUIREMENTS);
        assertTrue(justEnough.canExecute());
        assertTrue(justEnough.deniedReasons().isEmpty());
    }

    @Test
    void onlyKnownModesThatAreAdvertisedCanExecuteAndUnknownAdvertisedModesDeny() {
        MmCapabilityEvaluator.Result missing = MmCapabilityEvaluator.evaluate(
                input(2, 100L, true, "", Set.of("speed"), Set.of("MOVING"), 8,
                        MmPermission.allAllowed("tooltip")), REQUIREMENTS);
        assertFalse(missing.canExecute());
        assertTrue(missing.deniedReasons().contains("RTS-BLD-028:placeModeMissing"));

        MmCapabilityEvaluator.Result unknown = MmCapabilityEvaluator.evaluate(
                input(2, 100L, true, "TELEPORT", Set.of("speed"), Set.of("MOVING"), 8,
                        MmPermission.allAllowed("tooltip")), REQUIREMENTS);
        assertTrue(unknown.deniedReasons().contains("RTS-BLD-028:modeUnknown:TELEPORT"));
        assertFalse(unknown.canExecute());

        MmCapabilityEvaluator.Result notAdvertised = MmCapabilityEvaluator.evaluate(
                input(2, 100L, true, "ROTATE", Set.of("speed"), Set.of("MOVING"), 8,
                        MmPermission.allAllowed("tooltip")), REQUIREMENTS);
        assertTrue(notAdvertised.deniedReasons().contains("RTS-BLD-028:modeNotAdvertised:ROTATE"));
        assertFalse(notAdvertised.canExecute());

        MmCapabilityEvaluator.Result unknownAdvertised = MmCapabilityEvaluator.evaluate(
                input(2, 100L, true, "MOVING", Set.of("speed"), Set.of("MOVING", "WARP"), 8,
                        MmPermission.allAllowed("tooltip")), REQUIREMENTS);
        assertTrue(unknownAdvertised.deniedReasons().contains("RTS-BLD-028:unknownMode:WARP"));
        assertFalse(unknownAdvertised.canExecute());

        // A known and advertised non-default mode is fine when the requirements declare it.
        MmCapabilityEvaluator.Result rotate = MmCapabilityEvaluator.evaluate(
                input(2, 100L, true, "ROTATE", Set.of("speed"), Set.of("MOVING", "ROTATE"), 8,
                        MmPermission.allAllowed("tooltip")), REQUIREMENTS);
        assertTrue(rotate.canExecute());
        assertEquals(Set.of("MOVING", "ROTATE"), rotate.modes());
    }

    @Test
    void missingOrUnknownRangeIsDeniedBeforeAnyRangeExecution() {
        MmCapabilityEvaluator.Result unknownRange = MmCapabilityEvaluator.evaluate(
                input(2, 100L, true, "MOVING", Set.of("speed"), Set.of("MOVING"), 0,
                        MmPermission.allAllowed("tooltip")), REQUIREMENTS);
        assertFalse(unknownRange.canExecute());
        assertEquals(List.of("RTS-BLD-028:rangeUnknown"), unknownRange.deniedReasons());
        assertEquals(0, unknownRange.rangeBlocks());
    }

    @Test
    void everyPermissionMustBeExplicitlyAllowedOrUnknownAndDeniedBothReject() {
        MmPermission unknown = MmPermission.unknown("tooltip");
        assertFalse(unknown.allAllowed());
        List<String> unknownReasons = unknown.deniedReasons();
        assertEquals(5, unknownReasons.size());
        assertTrue(unknownReasons.contains("RTS-BLD-028:permissionOwnerUnknown"));
        assertTrue(unknownReasons.contains("RTS-BLD-028:permissionSecurityUnknown"));
        assertTrue(unknownReasons.contains("RTS-BLD-028:permissionClaimUnknown"));
        assertTrue(unknownReasons.contains("RTS-BLD-028:permissionAeUnknown"));
        assertTrue(unknownReasons.contains("RTS-BLD-028:permissionUplinkUnknown"));

        MmPermission denied = new MmPermission(MmPermission.Access.DENIED, MmPermission.Access.ALLOWED,
                MmPermission.Access.UNKNOWN, MmPermission.Access.DENIED, MmPermission.Access.ALLOWED, "chat");
        List<String> deniedReasons = denied.deniedReasons();
        assertEquals(List.of("RTS-BLD-028:permissionAeDenied", "RTS-BLD-028:permissionClaimUnknown",
                "RTS-BLD-028:permissionOwnerDenied"), deniedReasons);
        assertTrue(MmPermission.allAllowed("tooltip").allAllowed());
        assertTrue(MmPermission.allAllowed("tooltip").deniedReasons().isEmpty());

        MmCapabilityEvaluator.Result unknownResult = MmCapabilityEvaluator.evaluate(
                input(2, 100L, true, "MOVING", Set.of("speed"), Set.of("MOVING"), 8, unknown), REQUIREMENTS);
        assertFalse(unknownResult.canExecute());
        assertTrue(unknownResult.readOnly());
        assertTrue(unknownResult.deniedReasons().containsAll(unknownReasons));

        MmCapabilityEvaluator.Result deniedResult = MmCapabilityEvaluator.evaluate(
                input(2, 100L, true, "MOVING", Set.of("speed"), Set.of("MOVING"), 8, denied), REQUIREMENTS);
        assertFalse(deniedResult.canExecute());
        assertTrue(deniedResult.deniedReasons().containsAll(deniedReasons));
        assertFalse(MmPermission.allAllowed("tooltip").deniedReasons().contains("RTS-BLD-028:permissionOwnerDenied"));
    }

    @Test
    void multipleDenialsAreCompleteReadOnlyAndRequirementsAreValidated() {
        MmCapabilityEvaluator.Result multiple = MmCapabilityEvaluator.evaluate(
                input(1, 0L, false, "WARP", Set.of("bogus"), Set.of("MOVING", "WARP"), 0,
                        MmPermission.unknown("tooltip")), REQUIREMENTS);
        assertFalse(multiple.canExecute());
        assertTrue(multiple.readOnly());
        List<String> reasons = multiple.deniedReasons();
        for (String expected : List.of("RTS-BLD-028:tierInsufficient", "RTS-BLD-028:requiredUpgradeMissing:speed",
                "RTS-BLD-028:unknownUpgrade:bogus", "RTS-BLD-028:energyInsufficient", "RTS-BLD-028:chargeEmpty",
                "RTS-BLD-028:rangeUnknown", "RTS-BLD-028:modeUnknown:WARP", "RTS-BLD-028:unknownMode:WARP",
                "RTS-BLD-028:permissionOwnerUnknown")) {
            assertTrue(reasons.contains(expected), expected);
        }
        List<String> sorted = new ArrayList<>(reasons);
        sorted.sort(String::compareTo);
        assertEquals(sorted, reasons);
        assertTrue(reasons.stream().allMatch(reason -> reason.startsWith("RTS-BLD-028:")));
        ToolCapability capability = multiple.toToolCapability();
        assertTrue(capability.readOnly());
        assertFalse(capability.canExecute());
        assertEquals(reasons, capability.deniedReasons());

        assertThrows(IllegalArgumentException.class, () -> new MmCapabilityEvaluator.Requirements(0, Set.of(),
                Set.of(), Set.of("MOVING")));
        assertThrows(IllegalArgumentException.class, () -> new MmCapabilityEvaluator.Requirements(1, Set.of("speed"),
                Set.of(), Set.of("MOVING")));
        assertThrows(IllegalArgumentException.class, () -> new MmCapabilityEvaluator.Requirements(1, Set.of(),
                Set.of("bad upgrade"), Set.of("MOVING")));
        assertThrows(IllegalArgumentException.class, () -> new MmCapabilityEvaluator.Requirements(1, Set.of(),
                Set.of(), Set.of("bad mode!")));
        assertThrows(NullPointerException.class, () -> new MmCapabilityEvaluator.Requirements(1, null, Set.of(),
                Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new MmCapabilityEvaluator.Input(-1, 1, true, "MOVING",
                Set.of(), Set.of(), 1, MmPermission.allAllowed("t")));
        assertThrows(IllegalArgumentException.class, () -> new MmCapabilityEvaluator.Input(1, -1, true, "MOVING",
                Set.of(), Set.of(), 1, MmPermission.allAllowed("t")));
        assertThrows(IllegalArgumentException.class, () -> new MmCapabilityEvaluator.Input(1, 1, true, "MOVING",
                Set.of(), Set.of(), -1, MmPermission.allAllowed("t")));
        assertThrows(NullPointerException.class, () -> MmCapabilityEvaluator.evaluate(null, REQUIREMENTS));
        assertThrows(NullPointerException.class, () -> MmCapabilityEvaluator.evaluate(input(2, 1, true, "MOVING",
                Set.of(), Set.of(), 1, MmPermission.allAllowed("t")), null));
        assertThrows(NullPointerException.class, () -> new MmCapabilityEvaluator.Input(2, 1, true, null, Set.of(),
                Set.of(), 1, MmPermission.allAllowed("t")));
        assertThrows(NullPointerException.class, () -> new MmCapabilityEvaluator.Input(2, 1, true, "MOVING",
                Set.of(), Set.of(), 1, null));
        assertThrows(IllegalArgumentException.class, () -> new MmCapabilityEvaluator.Result(true, true, 1, 1, 1,
                true, Set.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new MmCapabilityEvaluator.Result(false, true, 1, 1, 1,
                true, Set.of(), List.of("RTS-BLD-028:x")));
        assertThrows(IllegalArgumentException.class, () -> new MmCapabilityEvaluator.Result(true, false, 1, 1, 1,
                true, Set.of(), List.of()));
    }
}

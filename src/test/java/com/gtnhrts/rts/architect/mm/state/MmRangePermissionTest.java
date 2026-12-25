package com.gtnhrts.rts.architect.mm.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P100 per-cell range checks (boundary 5) and fail-closed permission reading (boundary 4). */
final class MmRangePermissionTest {

    private static MmCoordinates.Result coordinates(int dimension, GridPos a, GridPos b, GridPos c) {
        MmSelection selection = new MmSelection(Optional.empty(), Optional.ofNullable(a), Optional.ofNullable(b),
                Optional.ofNullable(c), Optional.empty());
        return MmCoordinates.resolve(selection, dimension);
    }

    private static WorldSnapshot snapshot(int dimension, BlockPos eye, Map<BlockPos, Boolean> blocks) {
        return MmReadOnlyAdapterTest.Fixtures.snapshot(dimension, 2L, 30L, eye, blocks);
    }

    private static Map<BlockPos, Boolean> loaded(BlockPos... positions) {
        Map<BlockPos, Boolean> blocks = new LinkedHashMap<>();
        for (BlockPos pos : positions) {
            blocks.put(pos, true);
        }
        return blocks;
    }

    @Test
    void rangeIsCheckedPerCellAgainstPlayerEyeWithInclusiveBoundary() {
        Map<BlockPos, Boolean> blocks = loaded(new BlockPos(1, 64, 0), new BlockPos(2, 64, 0),
                new BlockPos(4, 64, 0), new BlockPos(5, 64, 0));
        WorldSnapshot snapshot = snapshot(0, new BlockPos(0, 64, 0), blocks);
        MmRangeCheck.Result within = MmRangeCheck.check(coordinates(0, new GridPos(1, 64, 0),
                new GridPos(2, 64, 0), null), snapshot, 4);
        assertTrue(within.allowed());
        assertEquals(2, within.checkedCells());
        assertTrue(within.rejectedCells().isEmpty());
        assertTrue(within.evidenceCodes().isEmpty());
        assertTrue(within.deniedReasons().isEmpty());

        // Distance exactly equal to range is within range (cell at dx=4).
        MmRangeCheck.Result edge = MmRangeCheck.check(coordinates(0, new GridPos(4, 64, 0), null, null),
                snapshot, 4);
        assertTrue(edge.allowed());
        assertEquals(1, edge.checkedCells());
        // One block further is explicitly rejected and listed, never clamped or dropped.
        MmRangeCheck.Result outside = MmRangeCheck.check(coordinates(0, new GridPos(5, 64, 0), null, null),
                snapshot, 4);
        assertFalse(outside.allowed());
        assertEquals(1, outside.checkedCells());
        assertEquals(List.of(new MmRangeCheck.RejectedCell(new GridPos(5, 64, 0),
                List.of("RTS-BLD-029:OUT_OF_RANGE"))), outside.rejectedCells());
        assertEquals(List.of("RTS-BLD-029"), outside.evidenceCodes());
        assertEquals(List.of("RTS-BLD-029:CELL_REJECTED", "RTS-BLD-029:OUT_OF_RANGE"), outside.deniedReasons());

        // Negative coordinates work with the same per-cell arithmetic.
        Map<BlockPos, Boolean> negativeBlocks = loaded(new BlockPos(-6, 64, -5), new BlockPos(-7, 64, -5));
        WorldSnapshot negativeSnapshot = snapshot(0, new BlockPos(-5, 64, -5), negativeBlocks);
        MmRangeCheck.Result negative = MmRangeCheck.check(coordinates(0, new GridPos(-6, 64, -5),
                new GridPos(-7, 64, -5), null), negativeSnapshot, 4);
        assertTrue(negative.allowed());
        assertEquals(2, negative.checkedCells());

        // No coordinates present means no cells to check, explicitly allowed with zero cells.
        MmRangeCheck.Result empty = MmRangeCheck.check(coordinates(0, null, null, null), snapshot, 4);
        assertTrue(empty.allowed());
        assertEquals(0, empty.checkedCells());
        assertTrue(empty.rejectedCells().isEmpty());

        // Bounding box takes the full min..max extents of all present coordinates.
        MmRangeCheck.Result box = MmRangeCheck.check(coordinates(0, new GridPos(1, 64, 0),
                new GridPos(2, 64, 0), new GridPos(1, 65, 0)), snapshot, 4);
        assertFalse(box.allowed());
        assertEquals(4, box.checkedCells());
        assertEquals(List.of(new GridPos(1, 65, 0), new GridPos(2, 65, 0)),
                box.rejectedCells().stream().map(MmRangeCheck.RejectedCell::pos).toList());
        for (MmRangeCheck.RejectedCell cell : box.rejectedCells()) {
            assertEquals(List.of("RTS-BLD-016:CHUNK_UNLOADED"), cell.reasons());
        }
    }

    @Test
    void unloadedMissingAndMixedCellsAreAllListedAndNoPartialAcceptanceHappens() {
        BlockPos eye = new BlockPos(0, 64, 0);
        // Cell (1,64,0) loaded in range; cell (2,64,0) explicitly unloaded (loaded=false).
        Map<BlockPos, Boolean> oneUnloaded = new LinkedHashMap<>();
        oneUnloaded.put(new BlockPos(1, 64, 0), true);
        oneUnloaded.put(new BlockPos(2, 64, 0), false);
        MmRangeCheck.Result unloaded = MmRangeCheck.check(coordinates(0, new GridPos(1, 64, 0),
                new GridPos(2, 64, 0), null), snapshot(0, eye, oneUnloaded), 2);
        assertFalse(unloaded.allowed());
        assertEquals(2, unloaded.checkedCells());
        assertEquals(1, unloaded.rejectedCells().size());
        assertEquals(new GridPos(2, 64, 0), unloaded.rejectedCells().get(0).pos());
        assertEquals(List.of("RTS-BLD-016:CHUNK_UNLOADED"), unloaded.rejectedCells().get(0).reasons());
        assertEquals(List.of("RTS-BLD-016", "RTS-BLD-029"), unloaded.evidenceCodes());
        assertEquals(List.of("RTS-BLD-016:CHUNK_UNLOADED", "RTS-BLD-029:CELL_REJECTED"),
                unloaded.deniedReasons());

        // An absent BlockView is just as unloaded/unknown as loaded=false, never air/pass.
        MmRangeCheck.Result missing = MmRangeCheck.check(coordinates(0, new GridPos(1, 64, 0), null, null),
                snapshot(0, eye, loaded()), 4);
        assertFalse(missing.allowed());
        assertEquals(List.of("RTS-BLD-016:CHUNK_UNLOADED"), missing.rejectedCells().get(0).reasons());

        // One cell can carry both out-of-range and unloaded evidence.
        MmRangeCheck.Result mixed = MmRangeCheck.check(coordinates(0, new GridPos(2, 64, 0), null, null),
                snapshot(0, eye, loaded()), 1);
        assertEquals(1, mixed.rejectedCells().size());
        assertEquals(List.of("RTS-BLD-016:CHUNK_UNLOADED", "RTS-BLD-029:OUT_OF_RANGE"),
                mixed.rejectedCells().get(0).reasons());
        assertEquals(List.of("RTS-BLD-016", "RTS-BLD-029"), mixed.evidenceCodes());
        assertEquals(List.of("RTS-BLD-016:CHUNK_UNLOADED", "RTS-BLD-029:CELL_REJECTED",
                "RTS-BLD-029:OUT_OF_RANGE"), mixed.deniedReasons());

        // Three bad cells are all listed in coordinate order (no silent skip/partial accept).
        MmRangeCheck.Result allBad = MmRangeCheck.check(coordinates(0, new GridPos(1, 64, 0),
                new GridPos(3, 64, 0), null), snapshot(0, eye, loaded()), 1);
        assertFalse(allBad.allowed());
        assertEquals(3, allBad.checkedCells());
        assertEquals(List.of(new GridPos(1, 64, 0), new GridPos(2, 64, 0), new GridPos(3, 64, 0)),
                allBad.rejectedCells().stream().map(MmRangeCheck.RejectedCell::pos).toList());
        // x=1 is at distance 1 (in range) but missing; x=2 and x=3 are both missing and out of range.
        assertEquals(List.of("RTS-BLD-016:CHUNK_UNLOADED"), allBad.rejectedCells().get(0).reasons());
        assertEquals(List.of("RTS-BLD-016:CHUNK_UNLOADED", "RTS-BLD-029:OUT_OF_RANGE"),
                allBad.rejectedCells().get(1).reasons());
        assertEquals(List.of("RTS-BLD-016:CHUNK_UNLOADED", "RTS-BLD-029:OUT_OF_RANGE"),
                allBad.rejectedCells().get(2).reasons());
    }

    @Test
    void crossDimensionAndOversizedSelectionsAreRejectedAsAWholeWithFrozenEvidence() {
        Map<BlockPos, Boolean> blocks = loaded(new BlockPos(1, 64, 0), new BlockPos(2, 64, 0));
        WorldSnapshot snapshot = snapshot(0, new BlockPos(0, 64, 0), blocks);
        // Coordinates selected in dimension 1 while the player/snapshot is in dimension 0.
        MmCoordinates.Result wrongDimension = coordinates(1, new GridPos(1, 64, 0), new GridPos(2, 64, 0), null);
        MmRangeCheck.Result cross = MmRangeCheck.check(wrongDimension, snapshot, 8);
        assertFalse(cross.allowed());
        assertEquals(2, cross.checkedCells());
        assertEquals(2, cross.rejectedCells().size());
        for (MmRangeCheck.RejectedCell cell : cross.rejectedCells()) {
            assertEquals(List.of("RTS-BLD-015:DIMENSION_MISMATCH"), cell.reasons());
        }
        assertEquals(List.of("RTS-BLD-015", "RTS-BLD-029"), cross.evidenceCodes());
        assertEquals(List.of("RTS-BLD-015:DIMENSION_MISMATCH", "RTS-BLD-029:CELL_REJECTED"),
                cross.deniedReasons());
        assertTrue(cross.deniedReasons().stream().noneMatch(reason -> reason.contains("OUT_OF_RANGE")));

        // More than the frozen MAX_CELLS bound is refused as a whole; no partial evaluation.
        MmCoordinates.Result huge = coordinates(0, new GridPos(0, 64, 0), new GridPos(600, 64, 600), null);
        assertTrue(huge.valid());
        MmRangeCheck.Result tooLarge = MmRangeCheck.check(huge, snapshot, 64);
        assertFalse(tooLarge.allowed());
        assertEquals(0, tooLarge.checkedCells());
        assertTrue(tooLarge.rejectedCells().isEmpty());
        assertEquals(List.of("RTS-BLD-029"), tooLarge.evidenceCodes());
        assertEquals(List.of("RTS-BLD-029:SELECTION_TOO_LARGE"), tooLarge.deniedReasons());
        assertEquals(262_144, MmRangeCheck.MAX_CHECKED_CELLS);

        assertThrows(IllegalArgumentException.class, () -> MmRangeCheck.check(
                MmCoordinates.resolve(new MmSelection(Optional.empty(), Optional.of(new GridPos(40_000_000, 0, 0)),
                        Optional.empty(), Optional.empty(), Optional.empty()), 0), snapshot, 8));
        assertThrows(IllegalArgumentException.class, () -> MmRangeCheck.check(
                coordinates(0, new GridPos(1, 64, 0), null, null), snapshot, -1));
        assertThrows(NullPointerException.class, () -> MmRangeCheck.check(null, snapshot, 8));
        assertThrows(NullPointerException.class, () -> MmRangeCheck.check(
                coordinates(0, new GridPos(1, 64, 0), null, null), null, 8));
        assertThrows(IllegalArgumentException.class, () -> new MmRangeCheck.RejectedCell(new GridPos(0, 0, 0),
                List.of()));
        assertThrows(IllegalArgumentException.class, () -> new MmRangeCheck.Result(true, 1,
                List.of(new MmRangeCheck.RejectedCell(new GridPos(0, 0, 0), List.of("RTS-BLD-029:OUT_OF_RANGE"))),
                List.of(), List.of()));
    }

    @Test
    void permissionMarkersAreReadOnlyCaseInsensitiveAndFailClosed() {
        MmPermission allowed = MmPermissionReader.parse(
                "Matter Manipulator\nowner=ALLOW security=ALLOWED", "claim=allow ae=Allowed uplink=ALLOWED", "tooltip+chat");
        assertTrue(allowed.allAllowed());
        assertTrue(allowed.deniedReasons().isEmpty());
        assertEquals("tooltip+chat", allowed.source());
        assertEquals(5, MmPermissionReader.keys().size());

        MmPermission missing = MmPermissionReader.parse("Matter Manipulator", "", "tooltip");
        assertFalse(missing.allAllowed());
        assertEquals(MmPermission.Access.UNKNOWN, missing.owner());
        assertEquals(MmPermission.Access.UNKNOWN, missing.security());
        assertEquals(MmPermission.Access.UNKNOWN, missing.claim());
        assertEquals(MmPermission.Access.UNKNOWN, missing.ae());
        assertEquals(MmPermission.Access.UNKNOWN, missing.uplink());
        assertEquals(5, missing.deniedReasons().size());
        assertTrue(missing.deniedReasons().contains("RTS-BLD-028:permissionUplinkUnknown"));

        MmPermission denied = MmPermissionReader.parse(
                "owner=DENY security=ALLOW claim=ALLOW ae=ALLOW uplink=ALLOW", "", "tooltip");
        assertFalse(denied.allAllowed());
        assertEquals(MmPermission.Access.DENIED, denied.owner());
        assertTrue(denied.deniedReasons().contains("RTS-BLD-028:permissionOwnerDenied"));

        // Same key with conflicting tooltip/chat values is UNKNOWN (fail-closed), as is a bad value.
        MmPermission conflict = MmPermissionReader.parse(
                "owner=ALLOW security=ALLOW claim=ALLOW ae=ALLOW uplink=ALLOW", "owner=DENY", "tooltip+chat");
        assertEquals(MmPermission.Access.UNKNOWN, conflict.owner());
        assertTrue(conflict.deniedReasons().contains("RTS-BLD-028:permissionOwnerUnknown"));
        MmPermission badValue = MmPermissionReader.parse(
                "owner=ALLOWEDNESS security=ALLOW claim=ALLOW ae=MAYBE uplink=ALLOW", "", "tooltip");
        assertEquals(MmPermission.Access.UNKNOWN, badValue.owner());
        assertEquals(MmPermission.Access.UNKNOWN, badValue.ae());
        // Repeating the same value in both texts is not a conflict.
        MmPermission repeated = MmPermissionReader.parse(
                "owner=ALLOW security=ALLOW claim=ALLOW ae=ALLOW uplink=ALLOW", "owner=allow", "tooltip+chat");
        assertEquals(MmPermission.Access.ALLOWED, repeated.owner());

        MmHeldItemProbe.Facts facts = MmReadOnlyAdapterTest.Fixtures.facts(true, "mm:matter_manipulator",
                "com.example.MatterManipulatorItem", MmReadOnlyAdapterTest.Fixtures.MM_TOOLTIP, "", "0.1.77", 2,
                8, true, Set.of("MOVING"), MmReadOnlyAdapterTest.Fixtures.fullNbt());
        MmPermission fromFacts = MmPermissionReader.read(facts);
        assertTrue(fromFacts.allAllowed());
        assertEquals(MmReadOnlyAdapterTest.Fixtures.SOURCE, fromFacts.source());
        assertThrows(NullPointerException.class, () -> MmPermissionReader.read(null));
        assertThrows(NullPointerException.class, () -> MmPermissionReader.parse(null, "", "s"));
        assertThrows(NullPointerException.class, () -> MmPermissionReader.parse("", null, "s"));
        assertThrows(NullPointerException.class, () -> MmPermissionReader.parse("", "", null));
        assertThrows(NullPointerException.class, () -> new MmPermission(null, MmPermission.Access.ALLOWED,
                MmPermission.Access.ALLOWED, MmPermission.Access.ALLOWED, MmPermission.Access.ALLOWED, "s"));
    }

    @Test
    void adapterRefusesUnknownOrDeniedPermissionsAndAllowsOnlyExplicitAgreement() {
        WorldSnapshot snapshot = MmReadOnlyAdapterTest.Fixtures.goodSnapshot();
        MmReadOnlyAdapter adapter = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(
                MmReadOnlyAdapterTest.Fixtures.facts(true, "mm:matter_manipulator",
                        "com.example.MatterManipulatorItem", "Matter Manipulator", "", "0.1.77", 2, 8, true,
                        Set.of("MOVING"), MmReadOnlyAdapterTest.Fixtures.fullNbt())));
        MmReadOnlyAdapter.ReadResult unknown = adapter.read(snapshot);
        assertEquals("RTS-BLD-028", unknown.primaryCode());
        assertFalse(unknown.capability().canExecute());
        assertTrue(unknown.capability().readOnly());
        assertTrue(unknown.state().detected());
        for (String reason : List.of("RTS-BLD-028:permissionOwnerUnknown", "RTS-BLD-028:permissionSecurityUnknown",
                "RTS-BLD-028:permissionClaimUnknown", "RTS-BLD-028:permissionAeUnknown",
                "RTS-BLD-028:permissionUplinkUnknown")) {
            assertTrue(unknown.deniedReasons().contains(reason), reason);
            assertTrue(unknown.capability().deniedReasons().contains(reason), reason);
        }
        assertEquals(List.of("RTS-BLD-028"), unknown.evidence().codes());
        assertTrue(MmStateValidator.isValid(unknown.state(), unknown.capability()));
        assertFalse(unknown.success());

        MmReadOnlyAdapter denied = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(
                MmReadOnlyAdapterTest.Fixtures.facts(true, "mm:matter_manipulator",
                        "com.example.MatterManipulatorItem",
                        "Matter Manipulator\nowner=ALLOW security=ALLOW claim=ALLOW ae=DENY uplink=ALLOW", "",
                        "0.1.77", 2, 8, true, Set.of("MOVING"), MmReadOnlyAdapterTest.Fixtures.fullNbt())));
        MmReadOnlyAdapter.ReadResult deniedResult = denied.read(snapshot);
        assertEquals("RTS-BLD-028", deniedResult.primaryCode());
        assertTrue(deniedResult.deniedReasons().contains("RTS-BLD-028:permissionAeDenied"));
        assertFalse(deniedResult.deniedReasons().contains("RTS-BLD-028:permissionOwnerDenied"));
        assertFalse(deniedResult.capability().canExecute());

        MmReadOnlyAdapter conflict = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(
                MmReadOnlyAdapterTest.Fixtures.facts(true, "mm:matter_manipulator",
                        "com.example.MatterManipulatorItem",
                        "Matter Manipulator\nowner=ALLOW security=ALLOW claim=ALLOW ae=ALLOW uplink=ALLOW", "owner=DENY",
                        "0.1.77", 2, 8, true, Set.of("MOVING"), MmReadOnlyAdapterTest.Fixtures.fullNbt())));
        MmReadOnlyAdapter.ReadResult conflictResult = conflict.read(snapshot);
        assertEquals("RTS-BLD-028", conflictResult.primaryCode());
        assertTrue(conflictResult.deniedReasons().contains("RTS-BLD-028:permissionOwnerUnknown"));

        // Explicit ALLOW across tooltip and chat is the only path to canExecute=true.
        MmReadOnlyAdapter explicit = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(
                MmReadOnlyAdapterTest.Fixtures.facts(true, "mm:matter_manipulator",
                        "com.example.MatterManipulatorItem",
                        "Matter Manipulator\nowner=ALLOW security=ALLOW", "claim=ALLOWED\nae=allow\nuplink=ALLOWED",
                        "0.1.77", 2, 8, true, Set.of("MOVING"), MmReadOnlyAdapterTest.Fixtures.fullNbt())));
        MmReadOnlyAdapter.ReadResult allowed = explicit.read(snapshot);
        assertTrue(allowed.success());
        assertEquals("", allowed.primaryCode());
        assertTrue(allowed.capability().canExecute());
        assertFalse(allowed.capability().readOnly());
        assertTrue(MmStateValidator.isValid(allowed.state(), allowed.capability()));
    }

    @Test
    void adapterReportsPerCellRangeFailuresAndPreservesAllSimultaneousReasons() {
        // Allowed permissions/capabilities but one unloaded coordinate cell -> primary 029 with cell list.
        Map<BlockPos, Boolean> oneUnloaded = MmReadOnlyAdapterTest.Fixtures.goodBlocks();
        oneUnloaded.put(new BlockPos(2, 64, 0), false);
        WorldSnapshot unloadedSnapshot = MmReadOnlyAdapterTest.Fixtures.snapshot(0, 2L, 50L,
                new BlockPos(0, 64, 0), oneUnloaded);
        MmReadOnlyAdapter adapter = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(
                MmReadOnlyAdapterTest.Fixtures.goodFacts()));
        MmReadOnlyAdapter.ReadResult unloaded = adapter.read(unloadedSnapshot);
        assertEquals("RTS-BLD-029", unloaded.primaryCode());
        assertFalse(unloaded.success());
        assertTrue(unloaded.state().detected());
        assertTrue(unloaded.deniedReasons().contains("RTS-BLD-016:CHUNK_UNLOADED"));
        assertTrue(unloaded.deniedReasons().contains("RTS-BLD-029:CELL_REJECTED"));
        assertEquals(unloaded.deniedReasons(), unloaded.state().deniedReasons());
        assertEquals(unloaded.deniedReasons(), unloaded.capability().deniedReasons());
        assertFalse(unloaded.capability().canExecute());
        assertTrue(unloaded.capability().readOnly());
        assertEquals("RTS-BLD-029", unloaded.evidence().primaryCode());
        assertTrue(unloaded.evidence().hasCode("RTS-BLD-029"));
        assertTrue(unloaded.evidence().hasCode("RTS-BLD-016"));
        assertEquals(List.of(new GridPos(2, 64, 0)), unloaded.evidence().rejectedCells());
        assertEquals(3, unloaded.evidence().checkedCells());
        assertEquals(3, unloaded.evidence().checkedCells());
        assertTrue(MmStateValidator.isValid(unloaded.state(), unloaded.capability()));

        // Range 1 with coords at x=1..3: cells x=2 and x=3 are both explicitly rejected.
        MmHeldItemProbe.Facts shortRange = MmReadOnlyAdapterTest.Fixtures.facts(true, "mm:matter_manipulator",
                "com.example.MatterManipulatorItem", MmReadOnlyAdapterTest.Fixtures.MM_TOOLTIP, "", "0.1.77", 2, 1,
                true, Set.of("MOVING"), MmReadOnlyAdapterTest.Fixtures.fullNbt());
        MmReadOnlyAdapter.ReadResult outOfRange = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(shortRange))
                .read(MmReadOnlyAdapterTest.Fixtures.goodSnapshot());
        assertEquals("RTS-BLD-029", outOfRange.primaryCode());
        assertTrue(outOfRange.deniedReasons().contains("RTS-BLD-029:OUT_OF_RANGE"));
        assertEquals(List.of(new GridPos(2, 64, 0), new GridPos(3, 64, 0)),
                outOfRange.evidence().rejectedCells());
        assertEquals(3, outOfRange.evidence().checkedCells());
        assertFalse(outOfRange.capability().canExecute());
        assertTrue(MmStateValidator.isValid(outOfRange.state(), outOfRange.capability()));

        // Simultaneous capability failure (unknown mode 028) and range failure (016/029):
        // primary stays 028, but every observed reason/code is preserved.
        Map<String, Object> badMode = MmReadOnlyAdapterTest.Fixtures.fullNbt();
        badMode.put("placeMode", "TELEPORT");
        MmHeldItemProbe.Facts modeAndRange = MmReadOnlyAdapterTest.Fixtures.facts(true, "mm:matter_manipulator",
                "com.example.MatterManipulatorItem", MmReadOnlyAdapterTest.Fixtures.MM_TOOLTIP, "", "0.1.77", 2, 8,
                true, Set.of("MOVING"), badMode);
        MmReadOnlyAdapter.ReadResult simultaneous = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(modeAndRange))
                .read(unloadedSnapshot);
        assertEquals("RTS-BLD-028", simultaneous.primaryCode());
        assertTrue(simultaneous.deniedReasons().contains("RTS-BLD-028:modeUnknown:TELEPORT"));
        assertTrue(simultaneous.deniedReasons().contains("RTS-BLD-016:CHUNK_UNLOADED"));
        assertTrue(simultaneous.deniedReasons().contains("RTS-BLD-029:CELL_REJECTED"));
        assertEquals("RTS-BLD-028", simultaneous.evidence().primaryCode());
        assertTrue(simultaneous.evidence().hasCode("RTS-BLD-028"));
        assertTrue(simultaneous.evidence().hasCode("RTS-BLD-029"));
        assertTrue(simultaneous.evidence().hasCode("RTS-BLD-016"));
        assertEquals(List.of(new GridPos(2, 64, 0)), simultaneous.evidence().rejectedCells());
        assertFalse(simultaneous.capability().canExecute());
        assertTrue(simultaneous.capability().readOnly());
        assertTrue(MmStateValidator.isValid(simultaneous.state(), simultaneous.capability()));
    }
}

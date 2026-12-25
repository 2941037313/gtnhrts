package com.gtnhrts.rts.architect.blueprint.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintLimits;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintCaptureSpec;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintPrivacy;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintValidator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** P093 anchor/role/bounds/reverse-selection/determinism tests (boundaries 5 and 9). */
final class CaptureAnchorTest {

    private static BlockEntityCapture.BlockObservation casingObs() {
        return new BlockEntityCapture.BlockObservation(true, true, 0, Map.of("facing", "north"), "", Map.of(),
                Map.of(), CaptureAnchorResolver.RoleProbe.of(StructureRole.CASING));
    }

    private static BlockEntityCapture.BlockObservation controllerObs() {
        return new BlockEntityCapture.BlockObservation(true, true, 1000, Map.of("facing", "east"),
                "gt.metatile.electric_blast_furnace", Map.of("machineId", "gt.electric_blast_furnace"), Map.of(),
                CaptureAnchorResolver.RoleProbe.of(StructureRole.CONTROLLER));
    }

    @Test
    void reverseSelectionProducesIdenticalBoundsBlueprintAnchorAndKeepsFirstCornerEvidence() {
        BlockPos ebfPos = new BlockPos(10, 64, 20);
        BlockPos casingPos = new BlockPos(11, 64, 20);
        List<BlockView> blocks = List.of(
                CapturePrivacyTest.Fixtures.block(ebfPos, "gregtech:gt.blockmachines", "meta:1000", true),
                CapturePrivacyTest.Fixtures.block(casingPos, "gregtech:gt.blockcasings", "meta:0", true));
        WorldSnapshot snapshot = CapturePrivacyTest.Fixtures.snapshot(0, 5L, blocks);
        Map<BlockPos, BlockEntityCapture.BlockObservation> facts = new LinkedHashMap<>();
        facts.put(ebfPos, controllerObs());
        facts.put(casingPos, casingObs());
        AtomicInteger forwardReads = new AtomicInteger();
        AtomicInteger reverseReads = new AtomicInteger();
        CaptureResult forward = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, ebfPos, casingPos, "ebf"), snapshot,
                CapturePrivacyTest.Fixtures.source(facts, forwardReads), CapturePrivacyTest.Fixtures.catalog());
        CaptureResult reverse = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, casingPos, ebfPos, "ebf"), snapshot,
                CapturePrivacyTest.Fixtures.source(facts, reverseReads), CapturePrivacyTest.Fixtures.catalog());

        assertTrue(forward.success());
        assertTrue(reverse.success());
        Blueprint a = forward.blueprint().orElseThrow();
        Blueprint b = reverse.blueprint().orElseThrow();
        assertEquals(a, b);
        assertEquals(a.blueprintId(), b.blueprintId());
        assertTrue(a.blueprintId().startsWith("bp_"));
        assertTrue(a.meta().sourceHash().startsWith("sha256:"));
        assertEquals(new GridPos(2, 1, 1), a.size());
        assertEquals(new GridPos(0, 0, 0), a.anchor().pivot().local());
        assertEquals(Optional.of(new GridPos(0, 0, 0)), a.anchor().controllerCell());
        assertEquals(ebfPos, forward.evidence().firstCorner());
        assertEquals(casingPos, forward.evidence().secondCorner());
        assertEquals(casingPos, reverse.evidence().firstCorner());
        assertEquals(ebfPos, reverse.evidence().secondCorner());
        assertEquals(forward.evidence().revision(), reverse.evidence().revision());
        assertEquals(new GridPos(2, 1, 1), forward.evidence().size());
        assertEquals(new GridPos(2, 1, 1), reverse.evidence().size());
        assertEquals(CapturePrivacyTest.Fixtures.standardRequest(0, ebfPos, casingPos, "x").bounds(),
                CapturePrivacyTest.Fixtures.standardRequest(0, casingPos, ebfPos, "x").bounds());
        assertEquals(2, forwardReads.get());
        assertEquals(2, reverseReads.get());
        assertTrue(BlueprintPrivacy.assertClean(a).isEmpty());
        assertTrue(BlueprintValidator.blocking(a).isEmpty());
        assertEquals(Set.of(StructureRole.CONTROLLER),
                new HashSet<>(a.cells().get(new GridPos(0, 0, 0)).roles()));
        assertEquals(Set.of(StructureRole.CASING),
                new HashSet<>(a.cells().get(new GridPos(1, 0, 0)).roles()));
        // The single machine block has only valid whitelisted config and no forbidden fields.
        assertTrue(forward.evidence().codes().isEmpty());
        assertEquals(0, forward.evidence().privacyFieldsDropped());
        assertEquals(0, forward.evidence().missingCount());
    }

    @Test
    void controllerPivotUsesRealControllerPositionNotFirstClickedCorner() {
        BlockPos first = new BlockPos(22, 64, 20);
        BlockPos second = new BlockPos(20, 64, 20);
        BlockPos controller = new BlockPos(21, 64, 20);
        List<BlockView> blocks = List.of(
                CapturePrivacyTest.Fixtures.block(new BlockPos(20, 64, 20), "gregtech:gt.blockcasings", "meta:0", true),
                CapturePrivacyTest.Fixtures.block(controller, "gregtech:gt.blockmachines", "meta:1000", true),
                CapturePrivacyTest.Fixtures.block(first, "gregtech:gt.blockcasings", "meta:0", true));
        WorldSnapshot snapshot = CapturePrivacyTest.Fixtures.snapshot(0, 6L, blocks);
        Map<BlockPos, BlockEntityCapture.BlockObservation> facts = new LinkedHashMap<>();
        facts.put(new BlockPos(20, 64, 20), casingObs());
        facts.put(controller, controllerObs());
        facts.put(first, casingObs());
        CaptureResult result = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, first, second, "asm"), snapshot,
                CapturePrivacyTest.Fixtures.source(facts, null), CapturePrivacyTest.Fixtures.catalog());
        assertTrue(result.success());
        Blueprint blueprint = result.blueprint().orElseThrow();
        assertEquals(new GridPos(3, 1, 1), blueprint.size());
        assertEquals(new GridPos(1, 0, 0), blueprint.anchor().pivot().local());
        assertEquals(Optional.of(new GridPos(1, 0, 0)), blueprint.anchor().controllerCell());
        assertEquals(0L, BlueprintValidator.validate(blueprint).stream()
                .filter(i -> i.code().equals("RTS-BLD-011")).count());
        assertEquals(new GridPos(1, 0, 0), blueprint.cells().values().stream()
                .filter(c -> c.roles().contains(StructureRole.CONTROLLER)).findFirst().orElseThrow().local());
        // First corner is the rightmost world cell, but local origin is always the normalized min corner.
        assertFalse(blueprint.cells().get(new GridPos(0, 0, 0)).config().containsKey("machineId"));
        assertEquals("gt.electric_blast_furnace",
                blueprint.cells().get(new GridPos(1, 0, 0)).config().get("machineId"));
    }

    @Test
    void noControllerUsesP079OriginDefaultOnlyWhenNoStructureIsExpected() {
        BlockPos a = new BlockPos(0, 0, 0);
        BlockPos b = new BlockPos(1, 0, 0);
        WorldSnapshot snapshot = CapturePrivacyTest.Fixtures.snapshot(0, 1L, List.of(
                CapturePrivacyTest.Fixtures.block(a, "minecraft:stone", "", true),
                CapturePrivacyTest.Fixtures.block(b, "minecraft:stone", "", true)));
        Map<BlockPos, BlockEntityCapture.BlockObservation> facts = new LinkedHashMap<>();
        facts.put(a, CapturePrivacyTest.Fixtures.plainObs(0, Map.of(), Map.of()));
        facts.put(b, CapturePrivacyTest.Fixtures.plainObs(0, Map.of(), Map.of()));
        CaptureResult result = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, b, a, "stones"), snapshot,
                CapturePrivacyTest.Fixtures.source(facts, null), CapturePrivacyTest.Fixtures.catalog());
        assertTrue(result.success());
        Blueprint blueprint = result.blueprint().orElseThrow();
        assertEquals(new GridPos(0, 0, 0), blueprint.anchor().pivot().local());
        assertTrue(blueprint.anchor().controllerCell().isEmpty());
        assertEquals(new GridPos(2, 1, 1), blueprint.size());
        for (BlueprintCell cell : blueprint.cells().values()) {
            assertEquals(List.of(StructureRole.ANY), cell.roles());
            assertTrue(cell.config().isEmpty());
        }
        assertTrue(result.evidence().codes().isEmpty());
    }

    @Test
    void missingUnreadableOrAmbiguousControllerFails014WithNoPartialBlueprint() {
        // Casing role without any controller in the selection: a structure is present, so no guess.
        BlockPos casingPos = new BlockPos(0, 0, 0);
        WorldSnapshot casingSnapshot = CapturePrivacyTest.Fixtures.snapshot(0, 2L,
                List.of(CapturePrivacyTest.Fixtures.block(casingPos, "gregtech:gt.blockcasings", "meta:0", true)));
        Map<BlockPos, BlockEntityCapture.BlockObservation> casingFacts = Map.of(casingPos, casingObs());
        CaptureResult missing = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, casingPos, casingPos, "casing"), casingSnapshot,
                CapturePrivacyTest.Fixtures.source(casingFacts, null), CapturePrivacyTest.Fixtures.catalog());
        assertEquals("RTS-BLD-014", missing.failureCode());
        assertTrue(missing.blueprint().isEmpty());
        assertFalse(missing.success());
        assertTrue(missing.evidence().codes().contains("RTS-BLD-014"));

        // Catalog-identified multiblock whose controller role is unreadable.
        BlockPos ebfPos = new BlockPos(4, 5, 6);
        WorldSnapshot ebfSnapshot = CapturePrivacyTest.Fixtures.snapshot(0, 2L,
                List.of(CapturePrivacyTest.Fixtures.block(ebfPos, "gregtech:gt.blockmachines", "meta:1000", true)));
        BlockEntityCapture.BlockObservation unreadableRole = new BlockEntityCapture.BlockObservation(true, true,
                1000, Map.of("facing", "north"), "gt.metatile.electric_blast_furnace",
                Map.of("machineId", "gt.electric_blast_furnace"), Map.of(),
                CaptureAnchorResolver.RoleProbe.unreadable());
        CaptureResult unreadable = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, ebfPos, ebfPos, "ebf"), ebfSnapshot,
                CapturePrivacyTest.Fixtures.source(Map.of(ebfPos, unreadableRole), null),
                CapturePrivacyTest.Fixtures.catalog());
        assertEquals("RTS-BLD-014", unreadable.failureCode());
        assertTrue(unreadable.blueprint().isEmpty());
        assertTrue(unreadable.evidence().codes().contains("RTS-BLD-014"));

        // Catalog says a structure is required, but no CONTROLLER role was observed in the selection.
        BlockEntityCapture.BlockObservation missingRole = new BlockEntityCapture.BlockObservation(true, true, 1000,
                Map.of("facing", "north"), "gt.metatile.electric_blast_furnace",
                Map.of("machineId", "gt.electric_blast_furnace"), Map.of(), CaptureAnchorResolver.RoleProbe.none());
        CaptureResult noController = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, ebfPos, ebfPos, "ebf"), ebfSnapshot,
                CapturePrivacyTest.Fixtures.source(Map.of(ebfPos, missingRole), null),
                CapturePrivacyTest.Fixtures.catalog());
        assertEquals("RTS-BLD-014", noController.failureCode());
        assertTrue(noController.blueprint().isEmpty());
        assertTrue(noController.evidence().codes().contains("RTS-BLD-014"));

        // Two controller cells cannot be disambiguated.
        BlockPos secondPos = new BlockPos(5, 5, 6);
        WorldSnapshot twoSnapshot = CapturePrivacyTest.Fixtures.snapshot(0, 2L, List.of(
                CapturePrivacyTest.Fixtures.block(ebfPos, "gregtech:gt.blockmachines", "meta:1000", true),
                CapturePrivacyTest.Fixtures.block(secondPos, "gregtech:gt.blockmachines", "meta:1000", true)));
        Map<BlockPos, BlockEntityCapture.BlockObservation> twoFacts = Map.of(ebfPos, controllerObs(),
                secondPos, controllerObs());
        CaptureResult two = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, ebfPos, secondPos, "two"), twoSnapshot,
                CapturePrivacyTest.Fixtures.source(twoFacts, null), CapturePrivacyTest.Fixtures.catalog());
        assertEquals("RTS-BLD-014", two.failureCode());
        assertTrue(two.blueprint().isEmpty());
        assertTrue(two.evidence().codes().contains("RTS-BLD-014"));
    }

    @Test
    void anchorOutOfBoundsAndInvalidSizeFail001Or006WithoutGuessing() {
        CaptureIssueCollector collector = new CaptureIssueCollector();
        CaptureAnchorResolver.Outcome outOfBounds = CaptureAnchorResolver.resolve(new GridPos(1, 1, 1),
                Map.of(new GridPos(2, 0, 0), CaptureAnchorResolver.RoleProbe.of(StructureRole.CONTROLLER)),
                false, BlueprintCaptureSpec.standard(), collector);
        assertEquals("RTS-BLD-001", outOfBounds.failureCode());
        assertTrue(outOfBounds.anchor().isEmpty());
        assertTrue(outOfBounds.multiblock());
        assertTrue(collector.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-001")));

        CaptureIssueCollector sizeCollector = new CaptureIssueCollector();
        CaptureAnchorResolver.Outcome invalidSize = CaptureAnchorResolver.resolve(new GridPos(0, 1, 1),
                Map.of(), false, BlueprintCaptureSpec.standard(), sizeCollector);
        assertEquals("RTS-BLD-006", invalidSize.failureCode());
        assertTrue(invalidSize.anchor().isEmpty());
        assertTrue(sizeCollector.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-006")));

        // Invalid/unreadable role probes are rejected at the value boundary.
        assertThrows(IllegalArgumentException.class, () -> CaptureAnchorResolver.RoleProbe.of(
                StructureRole.ANY, StructureRole.CONTROLLER));
        assertThrows(IllegalArgumentException.class, () -> new CaptureAnchorResolver.RoleProbe(false,
                Set.of(StructureRole.CASING)));
        assertThrows(NullPointerException.class, () -> CaptureAnchorResolver.RoleProbe.of((StructureRole[]) null));
    }

    @Test
    void repeatedCaptureOnSameRevisionIsDeterministicAndReadsOnlySelectedCellsOnce() {
        BlockPos a = new BlockPos(-2, 70, 5);
        BlockPos b = new BlockPos(-1, 70, 5);
        WorldSnapshot snapshot = CapturePrivacyTest.Fixtures.snapshot(0, 11L, List.of(
                CapturePrivacyTest.Fixtures.block(a, "minecraft:stone", "", true),
                CapturePrivacyTest.Fixtures.block(b, "minecraft:stone", "", true)));
        Map<BlockPos, BlockEntityCapture.BlockObservation> facts = Map.of(
                a, CapturePrivacyTest.Fixtures.plainObs(0, Map.of("facing", "west"),
                        Map.of("color", "{\"string\":\"gray\"}")),
                b, CapturePrivacyTest.Fixtures.plainObs(0, Map.of("facing", "east"),
                        Map.of("color", "{\"string\":\"gray\"}")));
        AtomicInteger reads1 = new AtomicInteger();
        AtomicInteger reads2 = new AtomicInteger();
        CaptureResult first = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, a, b, "repeat"), snapshot,
                CapturePrivacyTest.Fixtures.source(facts, reads1), CapturePrivacyTest.Fixtures.catalog());
        CaptureResult second = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, a, b, "repeat"), snapshot,
                CapturePrivacyTest.Fixtures.source(facts, reads2), CapturePrivacyTest.Fixtures.catalog());
        assertTrue(first.success());
        assertTrue(second.success());
        assertEquals(first.blueprint(), second.blueprint());
        assertEquals(first.evidence(), second.evidence());
        assertEquals(2, reads1.get());
        assertEquals(2, reads2.get());
        assertEquals(a, first.evidence().firstCorner());
        assertEquals("west", first.blueprint().orElseThrow().cells().get(new GridPos(0, 0, 0)).props().get("facing")
                .toLowerCase(java.util.Locale.ROOT));
    }
}

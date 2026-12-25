package com.gtnhrts.rts.architect.blueprint.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintLimits;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Severity;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintPrivacy;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintValidator;
import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import com.gtnhrts.rts.autocore.machine.MachinePowerKind;
import com.gtnhrts.rts.autocore.machine.MachineSignature;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * P093 headless machine/cover/config/orientation/unknown/unloaded/limit tests (boundaries 1-4, 8).
 * Uses neutral injected read-only facts and P029/P054 pure records; not an in-game/runClient proof.
 */
final class CaptureTest {

    private static final BlockPos EBF_POS = new BlockPos(100, 70, -20);

    @Test
    void capturesMachineModelTierOrientationConfigAndPerFaceCoversReadOnly() {
        WorldSnapshot snapshot = CapturePrivacyTest.Fixtures.snapshot(0, 9L,
                List.of(CapturePrivacyTest.Fixtures.block(EBF_POS, "gregtech:gt.blockmachines", "meta:1000", true)));
        Map<Face, CoverCapture.Probe> covers = new EnumMap<>(Face.class);
        covers.put(Face.DOWN, CapturePrivacyTest.Fixtures.cover("mm:cover", 1, Map.of("color", "red")));
        covers.put(Face.UP, CapturePrivacyTest.Fixtures.cover("cover:glass", 2,
                Map.of("ae_facing", "UP", "color", "green", "output_face", "NORTH")));
        covers.put(Face.NORTH, CapturePrivacyTest.Fixtures.cover("mm:cover", 1,
                Map.of("Items", "SECRET_COVER_VALUE")));
        covers.put(Face.SOUTH, CoverCapture.Probe.absent());
        covers.put(Face.WEST, CoverCapture.Probe.unreadable("readFailed"));
        covers.put(Face.EAST, CoverCapture.Probe.unsupported("unsupportedCoverType"));
        BlockEntityCapture.BlockObservation observation = CapturePrivacyTest.Fixtures.ebfObs(Map.of(), covers,
                CaptureAnchorResolver.RoleProbe.of(StructureRole.CONTROLLER));
        AtomicInteger reads = new AtomicInteger();
        CaptureResult result = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, EBF_POS, EBF_POS, "C:\\tmp/EBF primary!"),
                snapshot, CapturePrivacyTest.Fixtures.source(Map.of(EBF_POS, observation), reads),
                CapturePrivacyTest.Fixtures.catalog());

        assertTrue(result.success());
        assertEquals("", result.failureCode());
        Blueprint blueprint = result.blueprint().orElseThrow();
        assertEquals("EBF_primary", blueprint.meta().sourceName());
        assertEquals(1, blueprint.cells().size());
        assertEquals(new GridPos(1, 1, 1), blueprint.size());
        BlueprintCell cell = blueprint.cells().get(new GridPos(0, 0, 0));
        assertEquals("gregtech:gt.blockmachines", cell.blockId());
        assertEquals(1000, cell.meta());
        String coverFaces = "DOWN=mm:cover@1{color=red};UP=cover:glass@2{ae_facing=UP,color=green,output_face=NORTH};"
                + "NORTH=mm:cover@1";
        assertEquals(Map.of("facing", "EAST", "cover_faces", coverFaces), cell.props());
        Map<String, String> expectedConfig = new LinkedHashMap<>();
        expectedConfig.put("machineId", "gt.electric_blast_furnace");
        expectedConfig.put("tier", "3");
        expectedConfig.put("circuit", "5");
        expectedConfig.put("voltageTier", "2");
        expectedConfig.put("parallel", "4");
        expectedConfig.put("overclock", "0");
        expectedConfig.put("recipe", "gt.recipe.blastfurnace");
        expectedConfig.put("mode", "auto");
        expectedConfig.put("enabled", "true");
        expectedConfig.put("autoInput", "false");
        expectedConfig.put("autoOutput", "true");
        expectedConfig.put("inputMode", "single");
        expectedConfig.put("outputMode", "auto");
        expectedConfig.put("maintenance", "true");
        assertEquals(expectedConfig, cell.config());
        assertEquals(Set.of("color", "signal"), cell.beFields().keySet());
        assertEquals(List.of(StructureRole.CONTROLLER), cell.roles());
        assertEquals(new GridPos(0, 0, 0), blueprint.anchor().pivot().local());
        assertEquals(Optional.of(new GridPos(0, 0, 0)), blueprint.anchor().controllerCell());
        assertEquals(3, blueprint.issues().size(), blueprint.issues().toString());
        assertTrue(blueprint.issues().stream().allMatch(i -> i.code().equals("RTS-BLD-014")));
        assertTrue(blueprint.issues().stream().allMatch(i -> i.severity() == Severity.WARNING));
        assertTrue(blueprint.issues().stream().allMatch(i -> i.local().equals(Optional.of(new GridPos(0, 0, 0)))));
        List<String> details = blueprint.issues().stream().map(i -> i.detail()).toList();
        assertTrue(details.contains("cover EAST unsupportedCoverType"));
        assertTrue(details.contains("cover WEST readFailed"));
        assertTrue(details.contains("cover NORTH config Items"));
        assertEquals(2, result.evidence().privacyFieldsDropped());
        assertEquals(List.of("RTS-BLD-014"), result.evidence().codes());
        assertEquals(0, result.evidence().missingCount());
        assertEquals(1, result.evidence().cellCount());
        assertEquals(9L, result.evidence().revision());
        assertEquals("EBF_primary", CapturePrivacyFilter.sanitizeSourceName("/tmp/EBF primary!"));
        assertEquals(1, reads.get());
        assertTrue(BlueprintPrivacy.assertClean(blueprint).isEmpty());
        assertTrue(BlueprintValidator.blocking(blueprint).isEmpty());
        String output = blueprint.toString() + "|" + result.evidence().toString();
        for (String secret : List.of("SECRET_", "SECRET_COVER_VALUE", "SOUTH", "facing=SOUTH")) {
            assertFalse(output.contains(secret), "leaked or trusted raw value " + secret);
        }
    }

    @Test
    void capturesRailcraftCokeOvenAndPlainBlocksWithoutInventingDefaults() {
        BlockPos ovenPos = new BlockPos(0, 70, 0);
        BlockPos stonePos = new BlockPos(1, 70, 0);
        WorldSnapshot snapshot = CapturePrivacyTest.Fixtures.snapshot(0, 4L, List.of(
                CapturePrivacyTest.Fixtures.block(ovenPos, "railcraft:coke.oven", "meta:0", true),
                CapturePrivacyTest.Fixtures.block(stonePos, "minecraft:stone", "meta:3", true)));
        Map<BlockPos, BlockEntityCapture.BlockObservation> facts = new LinkedHashMap<>();
        facts.put(ovenPos, new BlockEntityCapture.BlockObservation(true, true, 0, Map.of("facing", "west"), "",
                Map.of("mode", "auto", "color", "{\"string\":\"brown\"}"), Map.of(),
                CaptureAnchorResolver.RoleProbe.none()));
        facts.put(stonePos, CapturePrivacyTest.Fixtures.plainObs(3, Map.of("axis", "x"), Map.of()));
        CaptureResult result = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, ovenPos, stonePos, "coke"), snapshot,
                CapturePrivacyTest.Fixtures.source(facts, null), CapturePrivacyTest.Fixtures.catalog());
        assertTrue(result.success());
        Blueprint blueprint = result.blueprint().orElseThrow();
        assertEquals(new GridPos(2, 1, 1), blueprint.size());
        BlueprintCell oven = blueprint.cells().get(new GridPos(0, 0, 0));
        assertEquals("railcraft:coke.oven", oven.blockId());
        assertEquals(0, oven.meta());
        assertEquals(Map.of("facing", "WEST"), oven.props());
        assertEquals(Map.of("machineId", "railcraft.coke_oven", "mode", "auto"), oven.config());
        assertFalse(oven.config().containsKey("tier"));
        assertEquals(Set.of("color"), oven.beFields().keySet());
        assertEquals(List.of(StructureRole.ANY), oven.roles());
        BlueprintCell stone = blueprint.cells().get(new GridPos(1, 0, 0));
        assertEquals("minecraft:stone", stone.blockId());
        assertEquals(3, stone.meta());
        assertEquals(Map.of("axis", "x"), stone.props());
        assertTrue(stone.config().isEmpty());
        assertTrue(stone.beFields().isEmpty());
        assertEquals(List.of(StructureRole.ANY), stone.roles());
        assertEquals(new GridPos(0, 0, 0), blueprint.anchor().pivot().local());
        assertTrue(blueprint.anchor().controllerCell().isEmpty());
        assertTrue(blueprint.issues().isEmpty(), blueprint.issues().toString());
        assertTrue(result.evidence().codes().isEmpty());
        assertEquals(0, result.evidence().privacyFieldsDropped());
        assertTrue(BlueprintPrivacy.assertClean(blueprint).isEmpty());
        assertTrue(BlueprintValidator.blocking(blueprint).isEmpty());
    }

    @Test
    void unknownBlockIsPreservedAsMissing011AndNeverTreatedAsAir() {
        BlockPos pos = new BlockPos(0, 0, 0);
        WorldSnapshot snapshot = CapturePrivacyTest.Fixtures.snapshot(0, 1L,
                List.of(CapturePrivacyTest.Fixtures.block(pos, "mod:unknown_machine", "meta:7", true)));
        BlockEntityCapture.BlockObservation unknown = new BlockEntityCapture.BlockObservation(false, true, 7,
                Map.of("facing", "north"), "mod:tile", Map.of("Items", "SECRET_UNKNOWN"), Map.of(),
                CaptureAnchorResolver.RoleProbe.none());
        CaptureResult result = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, pos, pos, "mystery"), snapshot,
                CapturePrivacyTest.Fixtures.source(Map.of(pos, unknown), null),
                CapturePrivacyTest.Fixtures.catalog());
        assertTrue(result.success());
        Blueprint blueprint = result.blueprint().orElseThrow();
        BlueprintCell cell = blueprint.cells().get(new GridPos(0, 0, 0));
        assertEquals("mod:unknown_machine", cell.blockId());
        assertEquals(7, cell.meta());
        assertTrue(cell.props().isEmpty());
        assertTrue(cell.config().isEmpty());
        assertTrue(cell.beFields().isEmpty());
        assertEquals(List.of(StructureRole.ANY), cell.roles());
        assertEquals(1, blueprint.issues().size());
        assertEquals("RTS-BLD-011", blueprint.issues().get(0).code());
        assertEquals(Severity.WARNING, blueprint.issues().get(0).severity());
        assertEquals(Optional.of(new GridPos(0, 0, 0)), blueprint.issues().get(0).local());
        assertEquals(1, blueprint.meta().missingCount());
        assertEquals(1, result.evidence().missingCount());
        assertEquals(1, result.evidence().cellCount());
        assertEquals(List.of("RTS-BLD-011"), result.evidence().codes());
        assertEquals(0, result.evidence().privacyFieldsDropped());
        assertTrue(BlueprintPrivacy.assertClean(blueprint).isEmpty());
        assertTrue(BlueprintValidator.blocking(blueprint).isEmpty());
        assertFalse((blueprint.toString() + result.evidence()).contains("SECRET_UNKNOWN"));
    }

    @Test
    void unreadablePlainBlockKeepsIdentityWith014WhileUnreadableControllerFails014() {
        BlockPos furnacePos = new BlockPos(2, 3, 4);
        WorldSnapshot furnaceSnapshot = CapturePrivacyTest.Fixtures.snapshot(0, 2L,
                List.of(CapturePrivacyTest.Fixtures.block(furnacePos, "minecraft:furnace", "meta:2", true)));
        BlockEntityCapture.BlockObservation unreadable = BlockEntityCapture.BlockObservation.unreadable(2,
                Map.of("facing", "south"), "");
        CaptureResult furnace = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, furnacePos, furnacePos, "furnace"), furnaceSnapshot,
                CapturePrivacyTest.Fixtures.source(Map.of(furnacePos, unreadable), null),
                CapturePrivacyTest.Fixtures.catalog());
        assertTrue(furnace.success());
        BlueprintCell cell = furnace.blueprint().orElseThrow().cells().get(new GridPos(0, 0, 0));
        assertEquals("minecraft:furnace", cell.blockId());
        assertEquals(2, cell.meta());
        assertEquals(Map.of("facing", "SOUTH"), cell.props());
        assertTrue(cell.config().isEmpty());
        assertTrue(cell.beFields().isEmpty());
        assertEquals(1, furnace.blueprint().orElseThrow().issues().size());
        assertEquals("RTS-BLD-014", furnace.blueprint().orElseThrow().issues().get(0).code());
        assertEquals("block entity unreadable", furnace.blueprint().orElseThrow().issues().get(0).detail());
        assertEquals(List.of("RTS-BLD-014"), furnace.evidence().codes());
        assertTrue(BlueprintPrivacy.assertClean(furnace.blueprint().orElseThrow()).isEmpty());

        BlockPos ebfPos = new BlockPos(5, 6, 7);
        WorldSnapshot ebfSnapshot = CapturePrivacyTest.Fixtures.snapshot(0, 2L,
                List.of(CapturePrivacyTest.Fixtures.block(ebfPos, "gregtech:gt.blockmachines", "meta:1000", true)));
        BlockEntityCapture.BlockObservation unreadableEbf = BlockEntityCapture.BlockObservation.unreadable(1000,
                Map.of("facing", "east"), "gt.metatile.electric_blast_furnace");
        CaptureResult failed = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, ebfPos, ebfPos, "ebf"), ebfSnapshot,
                CapturePrivacyTest.Fixtures.source(Map.of(ebfPos, unreadableEbf), null),
                CapturePrivacyTest.Fixtures.catalog());
        assertEquals("RTS-BLD-014", failed.failureCode());
        assertTrue(failed.blueprint().isEmpty());
        assertTrue(failed.evidence().codes().contains("RTS-BLD-014"));
    }

    @Test
    void missingInvalidOrConflictingOrientationIs002AndNeverDefaultsNorth() {
        BlockPos p0 = new BlockPos(0, 10, 0);
        BlockPos p1 = new BlockPos(1, 10, 0);
        BlockPos p2 = new BlockPos(2, 10, 0);
        BlockPos p3 = new BlockPos(3, 10, 0);
        WorldSnapshot snapshot = CapturePrivacyTest.Fixtures.snapshot(0, 3L, List.of(
                CapturePrivacyTest.Fixtures.block(p0, "gregtech:gt.blockmachines", "meta:1000", true),
                CapturePrivacyTest.Fixtures.block(p1, "minecraft:stone", "", true),
                CapturePrivacyTest.Fixtures.block(p2, "minecraft:stone", "", true),
                CapturePrivacyTest.Fixtures.block(p3, "minecraft:stone", "", true)));
        Map<BlockPos, BlockEntityCapture.BlockObservation> facts = new LinkedHashMap<>();
        facts.put(p0, new BlockEntityCapture.BlockObservation(true, true, 1000, Map.of(),
                "gt.metatile.electric_blast_furnace", Map.of("machineId", "gt.electric_blast_furnace"), Map.of(),
                CaptureAnchorResolver.RoleProbe.of(StructureRole.CONTROLLER)));
        facts.put(p1, CapturePrivacyTest.Fixtures.plainObs(0, Map.of("facing", "sideways"), Map.of()));
        facts.put(p2, CapturePrivacyTest.Fixtures.plainObs(0, Map.of("facing", "NORTH", "frontfacing", "SOUTH"),
                Map.of()));
        facts.put(p3, CapturePrivacyTest.Fixtures.plainObs(0, Map.of("facing", " east "), Map.of()));
        CaptureResult result = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, p0, p3, "orient"), snapshot,
                CapturePrivacyTest.Fixtures.source(facts, null), CapturePrivacyTest.Fixtures.catalog());
        assertTrue(result.success());
        Blueprint blueprint = result.blueprint().orElseThrow();
        assertEquals(new GridPos(4, 1, 1), blueprint.size());
        assertEquals(3, blueprint.issues().size(), blueprint.issues().toString());
        assertTrue(blueprint.issues().stream().allMatch(i -> i.code().equals("RTS-BLD-002")));
        assertTrue(blueprint.issues().stream().allMatch(i -> i.severity() == Severity.WARNING));
        assertEquals(Set.of(new GridPos(0, 0, 0), new GridPos(1, 0, 0), new GridPos(2, 0, 0)),
                blueprint.issues().stream().map(i -> i.local().orElseThrow()).collect(java.util.stream.Collectors.toSet()));
        assertFalse(blueprint.cells().get(new GridPos(0, 0, 0)).props().containsKey("facing"));
        assertFalse(blueprint.cells().get(new GridPos(1, 0, 0)).props().containsKey("facing"));
        assertFalse(blueprint.cells().get(new GridPos(2, 0, 0)).props().containsKey("facing"));
        assertEquals("EAST", blueprint.cells().get(new GridPos(3, 0, 0)).props().get("facing"));
        assertEquals(List.of("RTS-BLD-002"), result.evidence().codes());
        assertEquals("gt.electric_blast_furnace",
                blueprint.cells().get(new GridPos(0, 0, 0)).config().get("machineId"));
        assertEquals(new GridPos(0, 0, 0), blueprint.anchor().pivot().local());
        assertTrue(BlueprintPrivacy.assertClean(blueprint).isEmpty());
    }

    @Test
    void unloadedOrMissingSelectedCellRejects016BeforeAnyCellReadOrBlueprint() {
        BlockPos a = new BlockPos(0, 0, 0);
        BlockPos b = new BlockPos(1, 0, 0);
        List<WorldSnapshot> snapshots = List.of(
                CapturePrivacyTest.Fixtures.snapshot(0, 1L, List.of(
                        CapturePrivacyTest.Fixtures.block(a, "minecraft:stone", "", true),
                        CapturePrivacyTest.Fixtures.block(b, "minecraft:stone", "", false))),
                CapturePrivacyTest.Fixtures.snapshot(0, 1L, List.of(
                        CapturePrivacyTest.Fixtures.block(a, "minecraft:stone", "", true))));
        for (WorldSnapshot snapshot : snapshots) {
            AtomicInteger reads = new AtomicInteger();
            CaptureResult result = BlueprintCapture.capture(
                    CapturePrivacyTest.Fixtures.standardRequest(0, a, b, "unloaded"), snapshot,
                    (worldPos, block) -> {
                        reads.incrementAndGet();
                        return CapturePrivacyTest.Fixtures.plainObs(0, Map.of(), Map.of());
                    }, CapturePrivacyTest.Fixtures.catalog());
            assertEquals("RTS-BLD-016", result.failureCode());
            assertTrue(result.blueprint().isEmpty());
            assertTrue(result.evidence().codes().contains("RTS-BLD-016"));
            assertTrue(result.evidence().notes().contains("unloadedCells:1"));
            assertEquals(new GridPos(2, 1, 1), result.evidence().size());
            assertEquals(0, result.evidence().cellCount());
            assertEquals(0, reads.get());
            assertFalse(result.success());
        }
    }

    @Test
    void invalidDimensionAndLimitsReject006Or007WithoutTruncationAndBytesAreP082Concern() {
        BlockPos a = new BlockPos(0, 0, 0);
        BlockPos b = new BlockPos(2, 0, 0);
        WorldSnapshot dimOne = CapturePrivacyTest.Fixtures.snapshot(1, 1L, List.of(
                CapturePrivacyTest.Fixtures.block(a, "minecraft:stone", "", true)));
        AtomicInteger reads = new AtomicInteger();
        CaptureResult dimension = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, a, a, "dim"), dimOne,
                CapturePrivacyTest.Fixtures.source(Map.of(), reads), CapturePrivacyTest.Fixtures.catalog());
        assertEquals("RTS-BLD-006", dimension.failureCode());
        assertTrue(dimension.blueprint().isEmpty());
        assertTrue(dimension.evidence().codes().contains("RTS-BLD-006"));
        assertTrue(dimension.evidence().notes().contains("dimensionMismatch"));
        assertEquals(0, reads.get());

        List<BlockView> three = List.of(
                CapturePrivacyTest.Fixtures.block(new BlockPos(0, 0, 0), "minecraft:stone", "", true),
                CapturePrivacyTest.Fixtures.block(new BlockPos(1, 0, 0), "minecraft:stone", "", true),
                CapturePrivacyTest.Fixtures.block(new BlockPos(2, 0, 0), "minecraft:stone", "", true));
        WorldSnapshot snapshot = CapturePrivacyTest.Fixtures.snapshot(0, 1L, three);
        // maxDimension=2 for 3 cells.
        CaptureResult maxDim = BlueprintCapture.capture(
                new CaptureRequest(0, a, b, "dimlimit", new BlueprintLimits(1024, 100, 2, 32)), snapshot,
                CapturePrivacyTest.Fixtures.source(Map.of(), reads), CapturePrivacyTest.Fixtures.catalog());
        assertEquals("RTS-BLD-007", maxDim.failureCode());
        assertTrue(maxDim.blueprint().isEmpty());
        assertTrue(maxDim.evidence().codes().contains("RTS-BLD-007"));
        assertTrue(maxDim.evidence().notes().contains("limitExceeded"));
        assertEquals(0, reads.get());
        // maxCells=2 for 3 cells.
        CaptureResult maxCells = BlueprintCapture.capture(
                new CaptureRequest(0, a, b, "celllimit", new BlueprintLimits(1024, 2, 8, 32)), snapshot,
                CapturePrivacyTest.Fixtures.source(Map.of(), reads), CapturePrivacyTest.Fixtures.catalog());
        assertEquals("RTS-BLD-007", maxCells.failureCode());
        assertTrue(maxCells.blueprint().isEmpty());
        assertEquals(0, reads.get());
        // Frozen standard MAX_DIM=512 on a 513-cell axis (limits checked before loading/reading).
        WorldSnapshot empty = CapturePrivacyTest.Fixtures.snapshot(0, 1L, List.of());
        CaptureResult standardDim = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, new BlockPos(0, 0, 0), new BlockPos(512, 0, 0),
                        "too-big"), empty, CapturePrivacyTest.Fixtures.source(Map.of(), reads),
                CapturePrivacyTest.Fixtures.catalog());
        assertEquals("RTS-BLD-007", standardDim.failureCode());
        assertTrue(standardDim.blueprint().isEmpty());
        // Frozen standard MAX_CELLS=262144: 64*64*65 = 266240 cells, each axis <= 512.
        CaptureResult standardCells = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, new BlockPos(0, 0, 0),
                        new BlockPos(63, 63, 64), "too-many"), empty,
                CapturePrivacyTest.Fixtures.source(Map.of(), reads), CapturePrivacyTest.Fixtures.catalog());
        assertEquals("RTS-BLD-007", standardCells.failureCode());
        assertTrue(standardCells.blueprint().isEmpty());
        assertEquals(0, reads.get());

        // MAX_BYTES/MAX_NBT_DEPTH are P082 export/decoding limits, not capture gates.
        WorldSnapshot one = CapturePrivacyTest.Fixtures.snapshot(0, 1L,
                List.of(CapturePrivacyTest.Fixtures.block(a, "minecraft:stone", "", true)));
        CaptureResult tinyBytes = BlueprintCapture.capture(
                new CaptureRequest(0, a, a, "tiny", new BlueprintLimits(1, 10, 4, 1)), one,
                (worldPos, block) -> CapturePrivacyTest.Fixtures.plainObs(0, Map.of(), Map.of()),
                CapturePrivacyTest.Fixtures.catalog());
        assertTrue(tinyBytes.success());
        assertEquals(1, tinyBytes.blueprint().orElseThrow().cells().size());
    }

    @Test
    void nullOrThrowingSourceFails014WithoutLeakingExceptionOrPartialBlueprint() {
        BlockPos pos = new BlockPos(0, 0, 0);
        WorldSnapshot snapshot = CapturePrivacyTest.Fixtures.snapshot(0, 1L,
                List.of(CapturePrivacyTest.Fixtures.block(pos, "minecraft:stone", "", true)));
        CaptureResult throwing = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, pos, pos, "throw"), snapshot,
                (worldPos, block) -> {
                    throw new IllegalStateException("SECRET_EXCEPTION_TEXT");
                }, CapturePrivacyTest.Fixtures.catalog());
        assertEquals("RTS-BLD-014", throwing.failureCode());
        assertTrue(throwing.blueprint().isEmpty());
        assertTrue(throwing.evidence().codes().contains("RTS-BLD-014"));
        assertTrue(throwing.evidence().notes().contains("sourceFailed"));
        assertFalse(throwing.toString().contains("SECRET_EXCEPTION_TEXT"));
        assertFalse((throwing.blueprint().toString() + throwing.evidence()).contains("SECRET_EXCEPTION_TEXT"));

        CaptureResult nullObs = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, pos, pos, "null"), snapshot,
                (worldPos, block) -> null, CapturePrivacyTest.Fixtures.catalog());
        assertEquals("RTS-BLD-014", nullObs.failureCode());
        assertTrue(nullObs.blueprint().isEmpty());
        assertTrue(nullObs.evidence().notes().contains("sourceFailed"));
    }

    @Test
    void unknownOrAmbiguousMachineCatalogIs014WithoutInventedMachineIdentity() {
        BlockPos pos = new BlockPos(7, 8, 9);
        WorldSnapshot snapshot = CapturePrivacyTest.Fixtures.snapshot(0, 2L,
                List.of(CapturePrivacyTest.Fixtures.block(pos, "gregtech:gt.blockmachines", "meta:9999", true)));
        BlockEntityCapture.BlockObservation unknown = new BlockEntityCapture.BlockObservation(true, true, 9999,
                Map.of("facing", "north"), "gt.metatile.unknown",
                Map.of("machineId", "guessed:unknown_machine", "tier", "2", "mode", "auto"), Map.of(),
                CaptureAnchorResolver.RoleProbe.none());
        CaptureResult result = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, pos, pos, "unknown-machine"), snapshot,
                CapturePrivacyTest.Fixtures.source(Map.of(pos, unknown), null),
                CapturePrivacyTest.Fixtures.catalog());
        assertTrue(result.success());
        Blueprint blueprint = result.blueprint().orElseThrow();
        BlueprintCell cell = blueprint.cells().get(new GridPos(0, 0, 0));
        assertEquals("gregtech:gt.blockmachines", cell.blockId());
        assertEquals(9999, cell.meta());
        assertEquals(Map.of("facing", "NORTH"), cell.props());
        assertEquals(Map.of("mode", "auto"), cell.config());
        assertFalse(cell.config().containsKey("machineId"));
        assertFalse(cell.config().containsKey("tier"));
        assertEquals(1, blueprint.issues().size());
        assertEquals("RTS-BLD-014", blueprint.issues().get(0).code());
        assertEquals("machine catalog unknown", blueprint.issues().get(0).detail());
        assertTrue(blueprint.issues().get(0).severity() == Severity.WARNING);
        assertFalse(blueprint.toString().contains("guessed:unknown_machine"));
        assertTrue(blueprint.anchor().controllerCell().isEmpty());
        assertTrue(BlueprintPrivacy.assertClean(blueprint).isEmpty());
        assertTrue(BlueprintValidator.blocking(blueprint).isEmpty());

        MachineSpec spec1 = new MachineSpec("dup.one", "dup", Set.of(RecipeKind.MACHINE), 1, 0, false, false,
                1, 1, 0, 0, 0, 0);
        MachineSpec spec2 = new MachineSpec("dup.two", "dup", Set.of(RecipeKind.MACHINE), 1, 0, false, false,
                1, 1, 0, 0, 0, 0);
        MachineCatalogEntry e1 = new MachineCatalogEntry(spec1, MachinePowerKind.NONE, Set.of(),
                Set.of(new MachineSignature("dup:machine", null, null)), false,
                MachineCatalogEntry.MaintenanceMode.NONE, null);
        MachineCatalogEntry e2 = new MachineCatalogEntry(spec2, MachinePowerKind.NONE, Set.of(),
                Set.of(new MachineSignature("dup:machine", null, null)), false,
                MachineCatalogEntry.MaintenanceMode.NONE, null);
        MachineCatalog ambiguousCatalog = new MachineCatalog("ambiguous", 1L, List.of(e1, e2));
        WorldSnapshot ambiguousSnapshot = CapturePrivacyTest.Fixtures.snapshot(0, 2L,
                List.of(CapturePrivacyTest.Fixtures.block(pos, "dup:machine", "", true)));
        BlockEntityCapture.BlockObservation ambiguousObs = CapturePrivacyTest.Fixtures.plainObs(0,
                Map.of("facing", "north"), Map.of("mode", "auto"));
        CaptureResult ambiguous = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, pos, pos, "ambiguous"), ambiguousSnapshot,
                CapturePrivacyTest.Fixtures.source(Map.of(pos, ambiguousObs), null), ambiguousCatalog);
        assertTrue(ambiguous.success());
        BlueprintCell ambiguousCell = ambiguous.blueprint().orElseThrow().cells().get(new GridPos(0, 0, 0));
        assertEquals("dup:machine", ambiguousCell.blockId());
        assertEquals(Map.of("mode", "auto"), ambiguousCell.config());
        assertEquals(1, ambiguous.blueprint().orElseThrow().issues().size());
        assertEquals("machine catalog ambiguous", ambiguous.blueprint().orElseThrow().issues().get(0).detail());
        assertFalse(ambiguousCell.config().containsKey("machineId"));
    }

    @Test
    void invalidMachineConfigValuesAreDroppedWith014FieldOnlyNoValueLeak() {
        BlockPos pos = new BlockPos(1, 2, 3);
        WorldSnapshot snapshot = CapturePrivacyTest.Fixtures.snapshot(0, 2L,
                List.of(CapturePrivacyTest.Fixtures.block(pos, "gregtech:gt.blockmachines", "meta:1000", true)));
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("machineId", "some.other.machine");
        raw.put("tier", "99");
        raw.put("circuit", "x");
        raw.put("enabled", "maybe");
        raw.put("autoInput", "false");
        raw.put("voltageTier", "9");
        raw.put("color", "{\"string\":\"red\"}");
        BlockEntityCapture.BlockObservation observation = new BlockEntityCapture.BlockObservation(true, true, 1000,
                Map.of("facing", "east"), "gt.metatile.electric_blast_furnace", raw, Map.of(),
                CaptureAnchorResolver.RoleProbe.of(StructureRole.CONTROLLER));
        CaptureResult result = BlueprintCapture.capture(
                CapturePrivacyTest.Fixtures.standardRequest(0, pos, pos, "bad-config"), snapshot,
                CapturePrivacyTest.Fixtures.source(Map.of(pos, observation), null),
                CapturePrivacyTest.Fixtures.catalog());
        assertTrue(result.success());
        Blueprint blueprint = result.blueprint().orElseThrow();
        BlueprintCell cell = blueprint.cells().get(new GridPos(0, 0, 0));
        assertEquals(Map.of("machineId", "gt.electric_blast_furnace", "autoInput", "false"), cell.config());
        assertEquals(Set.of("color"), cell.beFields().keySet());
        assertEquals(5, blueprint.issues().size(), blueprint.issues().toString());
        assertTrue(blueprint.issues().stream().allMatch(i -> i.code().equals("RTS-BLD-014")));
        List<String> details = blueprint.issues().stream().map(i -> i.detail()).toList();
        assertTrue(details.contains("field machineId conflict"));
        assertTrue(details.contains("field tier"));
        assertTrue(details.contains("field circuit"));
        assertTrue(details.contains("field enabled"));
        assertTrue(details.contains("field voltageTier"));
        String output = blueprint.toString() + "|" + result.evidence().toString();
        for (String value : List.of("some.other.machine", "maybe", "99", "voltageTier=9")) {
            assertFalse(output.contains(value), "leaked invalid value " + value);
        }
        assertEquals(List.of("RTS-BLD-014"), result.evidence().codes());
        assertTrue(BlueprintPrivacy.assertClean(blueprint).isEmpty());
    }
}

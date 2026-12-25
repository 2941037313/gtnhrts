package com.gtnhrts.rts.architect.blueprint.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintLimits;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Severity;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintPrivacy;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintValidator;
import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import com.gtnhrts.rts.autocore.machine.MachinePowerKind;
import com.gtnhrts.rts.autocore.machine.MachineSignature;
import com.gtnhrts.rts.api.machine.MachineSpec;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** P093 privacy boundary 6/7 and read-only evidence tests (headless, no real MC/GT instance). */
final class CapturePrivacyTest {

    static final class Fixtures {
        private Fixtures() {
        }

        static BlockPos p(int x, int y, int z) {
            return new BlockPos(x, y, z);
        }

        static BlockView block(BlockPos pos, String blockId, String stateKey, boolean loaded) {
            return new BlockView(pos, blockId, stateKey, loaded, loaded, loaded, false, loaded, loaded, java.util.Set.of(),
                    new Observation(9L, 5L, "test", Confidence.OBSERVED));
        }

        static WorldSnapshot snapshot(int dimension, long revision, List<BlockView> blocks) {
            BlockPos eye = new BlockPos(0, 64, 0);
            WorldPos eyePos = new WorldPos(dimension, eye);
            PlayerView player = new PlayerView(eyePos, eyePos, BlockFace.NORTH, true, false, 0L);
            return new WorldSnapshot(revision, dimension, 77L,
                    new Observation(77L, revision, "test", Confidence.OBSERVED), player, blocks, List.of());
        }

        static MachineCatalog catalog() {
            MachineSpec ebfSpec = new MachineSpec("gt.electric_blast_furnace", "gt.multiblock",
                    java.util.Set.of(RecipeKind.MACHINE), 5, 10800, true, true, 1, 1, 1, 1, 1000, 1000);
            MachineCatalogEntry ebf = new MachineCatalogEntry(ebfSpec, MachinePowerKind.ELECTRIC,
                    java.util.Set.of(), java.util.Set.of(new MachineSignature("gregtech:gt.blockmachines",
                    "meta:1000", "gt.metatile.electric_blast_furnace")), true,
                    MachineCatalogEntry.MaintenanceMode.REQUIRED, new MachineCatalogEntry.CircuitRange(1, 24));
            MachineSpec cokeSpec = new MachineSpec("railcraft.coke_oven", "railcraft",
                    java.util.Set.of(RecipeKind.SMELTING), 0, 0, false, false, 1, 1, 0, 0, 0, 0);
            MachineCatalogEntry coke = new MachineCatalogEntry(cokeSpec, MachinePowerKind.NONE,
                    java.util.Set.of(), java.util.Set.of(new MachineSignature("railcraft:coke.oven", null, null)),
                    false, MachineCatalogEntry.MaintenanceMode.NONE, null);
            return new MachineCatalog("test-catalog", 7L, List.of(ebf, coke));
        }

        static BlockEntityCapture.BlockObservation plainObs(int meta, Map<String, String> properties,
                Map<String, String> rawFields) {
            return new BlockEntityCapture.BlockObservation(true, true, meta, properties, "", rawFields, Map.of(),
                    CaptureAnchorResolver.RoleProbe.none());
        }

        static BlockEntityCapture.BlockObservation ebfObs(Map<String, String> extraRaw,
                Map<com.gtnhrts.rts.api.blueprint.Face, CoverCapture.Probe> covers,
                CaptureAnchorResolver.RoleProbe role) {
            Map<String, String> raw = new LinkedHashMap<>();
            raw.put("machineId", "gt.electric_blast_furnace");
            raw.put("tier", "3");
            raw.put("circuit", "5");
            raw.put("voltageTier", "2");
            raw.put("parallel", "4");
            raw.put("overclock", "0");
            raw.put("recipe", "gt.recipe.blastfurnace");
            raw.put("mode", "auto");
            raw.put("enabled", "TRUE");
            raw.put("autoInput", "false");
            raw.put("autoOutput", "true");
            raw.put("inputMode", "single");
            raw.put("outputMode", "auto");
            raw.put("maintenance", "true");
            raw.put("color", "{\"string\":\"red\"}");
            raw.put("signal", "{\"int\":5}");
            raw.put("facing", "SOUTH");
            raw.put("Items", "SECRET_ITEMS");
            raw.put("Energy", "SECRET_ENERGY");
            raw.putAll(extraRaw);
            return new BlockEntityCapture.BlockObservation(true, true, 1000,
                    Map.of("facing", "east"), "gt.metatile.electric_blast_furnace", raw, covers, role);
        }

        static CoverCapture.Probe cover(String coverId, int tier, Map<String, String> config) {
            return CoverCapture.Probe.present(new CoverCapture.CoverReading(coverId, tier, config));
        }

        static CaptureRequest request(int dim, BlockPos first, BlockPos second, String sourceName,
                BlueprintLimits limits) {
            return new CaptureRequest(dim, first, second, sourceName, limits);
        }

        static CaptureRequest standardRequest(int dim, BlockPos first, BlockPos second, String sourceName) {
            return new CaptureRequest(dim, first, second, sourceName, new BlueprintLimits(16777216, 262144, 512, 32));
        }

        static BlockEntityCapture.ReadSource source(Map<BlockPos, BlockEntityCapture.BlockObservation> facts,
                AtomicInteger reads) {
            return (worldPos, block) -> {
                if (reads != null) {
                    reads.incrementAndGet();
                }
                return facts.get(worldPos);
            };
        }
    }

    @Test
    void forbiddenPrivacyFieldsAreDroppedCountedAndNeverAppearInBlueprintOrEvidence() {
        BlockPos pos = Fixtures.p(5, 6, 7);
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("Items", "SECRET_ITEMS_VALUE");
        raw.put("Inventory", "SECRET_INVENTORY");
        raw.put("Fluid", "SECRET_FLUID");
        raw.put("Energy", "SECRET_ENERGY");
        raw.put("network", "SECRET_NETWORK");
        raw.put("AE", "SECRET_AE");
        raw.put("owner", "SECRET_OWNER");
        raw.put("player", "Alice");
        raw.put("chat", "SECRET_CHAT");
        raw.put("team", "SECRET_TEAM");
        raw.put("uuid", "SECRET_UUID");
        raw.put("pos", "SECRET_POS");
        raw.put("world", "SECRET_WORLD");
        raw.put("dimension", "SECRET_DIM");
        raw.put("color", "{\"string\":\"red\"}");
        Map<String, String> original = new LinkedHashMap<>(raw);
        Map<BlockPos, BlockEntityCapture.BlockObservation> facts = new LinkedHashMap<>();
        facts.put(pos, Fixtures.plainObs(4, Map.of("facing", "north"), raw));
        AtomicInteger reads = new AtomicInteger();
        WorldSnapshot snapshot = Fixtures.snapshot(0, 5L,
                List.of(Fixtures.block(pos, "minecraft:chest", "meta:4", true)));
        List<BlockView> before = new ArrayList<>(snapshot.blocks());
        CaptureResult result = BlueprintCapture.capture(
                Fixtures.standardRequest(0, pos, pos, "C:\\Users\\Alice/secret region!"), snapshot,
                Fixtures.source(facts, reads), Fixtures.catalog());

        assertTrue(result.success());
        Blueprint blueprint = result.blueprint().orElseThrow();
        BlueprintCell cell = blueprint.cells().get(new GridPos(0, 0, 0));
        assertEquals("minecraft:chest", cell.blockId());
        assertEquals(4, cell.meta());
        assertEquals(Map.of("facing", "NORTH"), cell.props());
        assertTrue(cell.config().isEmpty());
        assertEquals(java.util.Set.of("color"), cell.beFields().keySet());
        assertTrue(cell.roles().contains(StructureRole.ANY));
        assertEquals(1, blueprint.cells().size());
        assertEquals("secret_region", blueprint.meta().sourceName());
        assertEquals("secret_region", blueprint.name());
        assertTrue(blueprint.issues().isEmpty(), "forbidden fields are dropped silently with only a count");
        assertTrue(BlueprintPrivacy.assertClean(blueprint).isEmpty());
        assertTrue(BlueprintValidator.blocking(blueprint).isEmpty());
        assertTrue(result.evidence().privacyFieldsDropped() == 14);
        assertEquals(0, result.evidence().missingCount());
        assertEquals(1, result.evidence().cellCount());
        assertTrue(result.evidence().codes().isEmpty());
        assertTrue(result.evidence().notes().isEmpty());
        assertTrue(result.evidence().toString().contains("secret region") == false);
        String output = blueprint.toString() + "|" + result.evidence().toString();
        for (String secret : List.of("SECRET_", "Alice", "secret region", "C:\\Users", "SECRET_CHAT")) {
            assertFalse(output.contains(secret), "leaked " + secret);
        }
        // The read-only view/map/snapshot inputs are not mutated and the map copy still has its value.
        assertEquals(original, raw);
        assertEquals(before, snapshot.blocks());
        assertEquals(1, reads.get(), "each selected cell is read once");
        assertEquals(5L, result.evidence().revision());
        assertEquals(0, result.evidence().dimension());
        assertEquals(pos, result.evidence().firstCorner());
    }

    @Test
    void unknownDangerousAndInvalidTypedFieldsYield014WithFieldNameOnlyNeverValue() {
        BlockPos pos = Fixtures.p(0, 0, 0);
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("color", "{\"string\":\"red\"}");
        raw.put("signal", "NOT_JSON_SECRET");
        raw.put("unknownField", "TOPSECRET_VALUE");
        raw.put("custom.nbt.hack", "EVIL_VALUE");
        raw.put("Items", "INVENTORY_SECRET");
        Map<String, String> original = new LinkedHashMap<>(raw);
        Map<BlockPos, BlockEntityCapture.BlockObservation> facts = Map.of(pos,
                Fixtures.plainObs(1, Map.of(), raw));
        WorldSnapshot snapshot = Fixtures.snapshot(0, 3L,
                List.of(Fixtures.block(pos, "minecraft:stone", "meta:1", true)));
        // maxNbtDepth=2 makes the valid-but-deeper typed BE value fail sanitizing and drop.
        BlueprintLimits limits = new BlueprintLimits(1024, 64, 8, 2);
        CaptureResult result = BlueprintCapture.capture(Fixtures.request(0, pos, pos, "area", limits), snapshot,
                Fixtures.source(facts, null), Fixtures.catalog());
        assertTrue(result.success());
        Blueprint blueprint = result.blueprint().orElseThrow();
        BlueprintCell cell = blueprint.cells().get(new GridPos(0, 0, 0));
        assertEquals(java.util.Set.of("color"), cell.beFields().keySet());
        assertFalse(cell.beFields().containsKey("signal"));
        assertFalse(cell.props().containsKey("unknownField"));
        assertFalse(cell.props().containsKey("custom.nbt.hack"));
        assertTrue(cell.config().isEmpty());
        List<String> details = blueprint.issues().stream().map(i -> i.code() + ":" + i.detail()).toList();
        assertEquals(3, blueprint.issues().size(), details.toString());
        assertTrue(blueprint.issues().stream().allMatch(i -> i.code().equals("RTS-BLD-014")));
        assertTrue(blueprint.issues().stream().allMatch(i -> i.severity() == Severity.WARNING));
        assertTrue(details.contains("RTS-BLD-014:field unknownField"));
        assertTrue(details.contains("RTS-BLD-014:field custom.nbt.hack"));
        assertTrue(details.contains("RTS-BLD-014:field signal"));
        assertEquals(1, result.evidence().privacyFieldsDropped());
        assertTrue(result.evidence().codes().contains("RTS-BLD-014"));
        String output = blueprint.toString() + "|" + result.evidence().toString();
        for (String secret : List.of("TOPSECRET_VALUE", "EVIL_VALUE", "INVENTORY_SECRET", "NOT_JSON_SECRET")) {
            assertFalse(output.contains(secret), "leaked " + secret);
        }
        assertEquals(original, raw);
        assertTrue(BlueprintPrivacy.assertClean(blueprint).isEmpty());
    }

    @Test
    void allForbiddenRootFamiliesAreCoveredAndCaseSensitiveRootRulesWin() {
        for (String key : List.of("Items", "inventory", "Fluids", "Energy", "Network", "AE", "Player", "Owner",
                "Team", "uuid", "chat", "world", "dimension")) {
            assertEquals(1, CapturePrivacyFilter.filter("minecraft:stone",
                    Map.of(key, "PRIVATE_VALUE", "color", "{\"string\":\"green\"}"),
                    com.gtnhrts.rts.archcore.blueprint.model.BlueprintCaptureSpec.standard(),
                    new GridPos(0, 0, 0), new CaptureIssueCollector()).privacyFieldsDropped(), key);
        }
        CapturePrivacyFilter.FilterResult filtered = CapturePrivacyFilter.filter("minecraft:stone",
                Map.of("Items", "PRIVATE_VALUE", "color", "{\"string\":\"green\"}", "mystery", "SECOND_SECRET"),
                com.gtnhrts.rts.archcore.blueprint.model.BlueprintCaptureSpec.standard(),
                new GridPos(0, 0, 0), new CaptureIssueCollector());
        assertEquals(1, filtered.privacyFieldsDropped());
        assertEquals(java.util.Set.of("color"), filtered.beFields().keySet());
        assertFalse(filtered.toString().contains("PRIVATE_VALUE"));
        assertFalse(filtered.toString().contains("SECOND_SECRET"));
        assertEquals("capture", CapturePrivacyFilter.sanitizeSourceName(null));
        assertEquals("capture", CapturePrivacyFilter.sanitizeSourceName("///"));
        assertEquals("Ebf-01", CapturePrivacyFilter.sanitizeSourceName("/a/b/Ebf-01"));
        assertEquals("my_region", CapturePrivacyFilter.sanitizeSourceName("C:\\Users\\Alice\\my region"));
        assertTrue(CapturePrivacyFilter.sanitizeSourceName("x".repeat(200)).length() <= 64);
    }
}

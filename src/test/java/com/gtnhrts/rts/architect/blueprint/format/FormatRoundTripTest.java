package com.gtnhrts.rts.architect.blueprint.format;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintModel;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;

final class FormatRoundTripTest {
    private static final FormatOptions OPTIONS = FormatOptions.standard();
    private static final R2JsonFormat R2 = new R2JsonFormat();
    private static final VanillaNbtFormat VANILLA = new VanillaNbtFormat();

    @Test
    void baseFixtureIsValidAndR2JsonRoundTripsExactlyAndDeterministically() {
        Blueprint blueprint = FormatFixtures.baseBlueprint();
        assertTrue(BlueprintModel.isValid(blueprint), () -> "fixture issues: " + blueprint.issues());
        assertEquals(com.gtnhrts.rts.api.blueprint.BlueprintFormat.R2_JSON, blueprint.meta().format());
        FormatResult first = R2.write(blueprint, OPTIONS);
        assertTrue(first.success());
        assertTrue(first.encodedBytes().length > 0);
        assertTrue(first.diagnostics().isEmpty());
        FormatResult second = R2.write(blueprint, OPTIONS);
        assertArrayEquals(first.encodedBytes(), second.encodedBytes());
        FormatResult read = R2.read(first.encodedBytes(), OPTIONS);
        assertTrue(read.success());
        Blueprint decoded = read.blueprint().orElseThrow();
        assertEquals(blueprint, decoded);
        assertTrue(read.diagnostics().isEmpty(), () -> "diagnostics " + read.diagnostics());
        assertEquals(StructureRole.CASING, decoded.cells().get(new GridPos(0, 1, 0)).roles().get(0));
        assertEquals("north", decoded.cells().get(new GridPos(0, 0, 0)).props().get("facing"));
        assertEquals("3", decoded.cells().get(new GridPos(0, 0, 0)).config().get("tier"));
        assertEquals("{\"int\":5}", decoded.cells().get(new GridPos(0, 0, 0)).beFields().get("color"));
        assertEquals(1, decoded.cells().get(new GridPos(1, 0, 0)).meta());
    }

    @Test
    void vanillaNbtRoundTripsBlocksStatesMetaConfigWhitelistAndIsDeterministic() {
        Blueprint blueprint = FormatFixtures.baseBlueprint();
        FormatResult first = VANILLA.write(blueprint, OPTIONS);
        assertTrue(first.success(), () -> "write diagnostics " + first.diagnostics());
        byte[] bytes = first.encodedBytes();
        assertTrue(ZipSafety.isGzip(bytes));
        assertArrayEquals(bytes, VANILLA.write(blueprint, OPTIONS).encodedBytes());
        FormatResult read = VANILLA.read(bytes, OPTIONS);
        assertTrue(read.success(), () -> "read diagnostics " + read.diagnostics());
        Blueprint decoded = read.blueprint().orElseThrow();
        assertEquals(com.gtnhrts.rts.api.blueprint.BlueprintFormat.VANILLA_NBT, decoded.meta().format());
        assertEquals(1, decoded.meta().formatVersion());
        assertEquals(blueprint.size(), decoded.size());
        assertEquals(blueprint.anchor(), decoded.anchor());
        assertEquals(blueprint.cells().size(), decoded.cells().size());
        BlueprintCell stone = decoded.cells().get(new GridPos(0, 0, 0));
        assertEquals("minecraft:stone", stone.blockId());
        assertEquals(0, stone.meta());
        assertEquals("north", stone.props().get("facing"));
        assertEquals("3", stone.config().get("tier"));
        assertEquals("{\"int\":5}", stone.beFields().get("color"));
        assertEquals("{\"string\":\"red\"}", stone.beFields().get("channel"));
        BlueprintCell glass = decoded.cells().get(new GridPos(1, 0, 0));
        assertEquals("minecraft:glass", glass.blockId());
        assertEquals(1, glass.meta());
        BlueprintCell log = decoded.cells().get(new GridPos(0, 1, 0));
        assertEquals("minecraft:oak_log", log.blockId());
        assertEquals("y", log.props().get("axis"));
        assertEquals(List.of(StructureRole.ANY), log.roles());
        assertTrue(read.diagnostics().isEmpty(), () -> "diagnostics " + read.diagnostics());
        // Deterministic re-read equality.
        assertEquals(decoded, VANILLA.read(bytes, OPTIONS).blueprint().orElseThrow());
    }

    @Test
    void exportFiltersForbiddenInventoryEnergyAndPlayerFields() {
        Blueprint blueprint = FormatFixtures.privacyBlueprint();
        FormatResult r2 = R2.write(blueprint, OPTIONS);
        assertTrue(r2.success());
        String json = new String(r2.encodedBytes(), StandardCharsets.UTF_8);
        assertFalse(json.contains("Items"));
        assertFalse(json.contains("Inventory"));
        assertFalse(json.contains("Energy"));
        assertFalse(json.contains("secret"));
        Blueprint decoded = R2.read(r2.encodedBytes(), OPTIONS).blueprint().orElseThrow();
        BlueprintCell cell = decoded.cells().get(new GridPos(0, 0, 0));
        assertEquals(Map.of("facing", "north"), cell.props());
        assertEquals(Map.of("tier", "2"), cell.config());
        assertEquals(Map.of("color", "{\"int\":1}"), cell.beFields());
        FormatResult vanilla = VANILLA.write(blueprint, OPTIONS);
        assertTrue(vanilla.success());
        assertTrue(vanilla.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".be_field_dropped")));
        Blueprint vanDecoded = VANILLA.read(vanilla.encodedBytes(), OPTIONS).blueprint().orElseThrow();
        BlueprintCell vc = vanDecoded.cells().get(new GridPos(0, 0, 0));
        assertEquals(Map.of("facing", "north", "tier", "2"), new TreeMap<String, String>() {{
            putAll(vc.props()); putAll(vc.config());
        }});
        assertEquals(Map.of("color", "{\"int\":1}"), vc.beFields());
        assertFalse(Arrays.toString(vanilla.encodedBytes()).contains("secret"));
    }

    @Test
    void registrySniffsR2AndVanillaAndRejectsUnsupportedOrCorruptPayloads() {
        Blueprint blueprint = FormatFixtures.baseBlueprint();
        byte[] r2 = R2.write(blueprint, OPTIONS).encodedBytes();
        byte[] vanilla = VANILLA.write(blueprint, OPTIONS).encodedBytes();
        BlueprintCodec codec = new BlueprintCodec();
        FormatResult readR2 = codec.read(r2, "demo.json", OPTIONS);
        assertTrue(readR2.success());
        assertEquals(blueprint.cells(), readR2.blueprint().orElseThrow().cells());
        FormatResult readVan = codec.read(vanilla, "demo.nbt", OPTIONS);
        assertTrue(readVan.success());
        assertEquals("minecraft:stone", readVan.blueprint().orElseThrow().cells().get(new GridPos(0, 0, 0)).blockId());
        FormatResult unsupported = codec.read("not a blueprint".getBytes(StandardCharsets.UTF_8), "x.bin", OPTIONS);
        assertFalse(unsupported.success());
        assertEquals("RTS-BLD-008", unsupported.diagnostics().get(0).code());
        FormatResult badJson = codec.read("{\"broken\":".getBytes(StandardCharsets.UTF_8), "bad.json", OPTIONS);
        assertFalse(badJson.success());
        assertEquals("RTS-BLD-009", badJson.diagnostics().get(0).code());
        assertTrue(badJson.diagnostics().get(0).messageKey().startsWith(FormatDiagnostic.KEY_PREFIX));
        FormatResult oversize = R2.write(blueprint, OPTIONS);
        assertFalse(R2.read(oversize.encodedBytes(), OPTIONS.withLimits(new BlueprintLimits(10, 100, 10, 8))).success());
        assertFalse(codec.write(blueprint, com.gtnhrts.rts.api.blueprint.BlueprintFormat.SPONGE_SCHEM, OPTIONS).success());
        assertFalse(codec.write(blueprint, com.gtnhrts.rts.api.blueprint.BlueprintFormat.LITEMATIC, OPTIONS).success());
        assertFalse(codec.write(blueprint, com.gtnhrts.rts.api.blueprint.BlueprintFormat.BUILDING_GADGETS_JSON, OPTIONS).success());
        assertTrue(codec.write(blueprint, com.gtnhrts.rts.api.blueprint.BlueprintFormat.R2_JSON, OPTIONS).success());
    }

    @Test
    void apiBlueprintCodecDecodeReturnsRejectedIssuesAndEncodeRoundTrips() {
        BlueprintCodec codec = new BlueprintCodec();
        Blueprint blueprint = FormatFixtures.baseBlueprint();
        byte[] encoded = codec.encode(blueprint, com.gtnhrts.rts.api.blueprint.BlueprintFormat.R2_JSON);
        Blueprint decoded = codec.decode(encoded, "demo.json", new BlueprintLimits(1_000_000, 1000, 64, 32));
        assertEquals(blueprint, decoded);
        Blueprint rejected = codec.decode("garbage".getBytes(StandardCharsets.UTF_8), "../evil\nname.schem",
                new BlueprintLimits(1024, 100, 16, 8));
        assertFalse(rejected.issues().isEmpty());
        assertEquals("rejected", rejected.blueprintId());
        assertTrue(rejected.issues().stream().anyMatch(i -> i.severity() == Severity.BLOCKER));
        assertFalse(rejected.name().contains(".."));
        assertFalse(rejected.name().contains("\n"));
        assertThrows(IllegalArgumentException.class, () -> codec.encode(blueprint, com.gtnhrts.rts.api.blueprint.BlueprintFormat.SPONGE_SCHEM));
        byte[] vanilla = codec.encode(blueprint, com.gtnhrts.rts.api.blueprint.BlueprintFormat.VANILLA_NBT);
        assertTrue(ZipSafety.isGzip(vanilla));
        assertEquals(5, codec.registry().formats().size());
        assertTrue(codec.registry().byId("r2_json").isPresent());
        assertTrue(codec.registry().byId("unknown").isEmpty());
    }
}

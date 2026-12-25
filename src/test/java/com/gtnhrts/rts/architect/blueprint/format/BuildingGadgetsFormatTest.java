package com.gtnhrts.rts.architect.blueprint.format;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;

final class BuildingGadgetsFormatTest {
    private static final BuildingGadgetsFormat FORMAT = new BuildingGadgetsFormat();
    private static final FormatOptions OPTIONS = FormatOptions.standard();
    private static FormatResult read(String json, FormatOptions options) {
        return FORMAT.read(json.getBytes(StandardCharsets.UTF_8), options);
    }

    @Test
    void legacyRowMajorTemplateMapsStringsAndUnknownBlockWithConfigUnknownWarning() {
        String json = "{\"version\":0,\"width\":2,\"height\":1,\"length\":2,\"blocks\":["
                + "\"minecraft:stone[axis=x]\",\"minecraft:glass\",\"minecraft:air\",\"mod:missing[axis=y]\"]}";
        FormatResult result = read(json, OPTIONS);
        assertTrue(result.success(), () -> "diagnostics " + result.diagnostics());
        Blueprint bp = result.blueprint().orElseThrow();
        assertEquals(com.gtnhrts.rts.api.blueprint.BlueprintFormat.BUILDING_GADGETS_JSON, bp.meta().format());
        assertEquals(0, bp.meta().formatVersion());
        assertEquals(new GridPos(2, 1, 2), bp.size());
        assertEquals(4, bp.cells().size());
        assertEquals("x", bp.cells().get(new GridPos(0, 0, 0)).props().get("axis"));
        assertEquals("minecraft:glass", bp.cells().get(new GridPos(1, 0, 0)).blockId());
        assertEquals("minecraft:air", bp.cells().get(new GridPos(0, 0, 1)).blockId());
        assertEquals(NbtMapper.UNKNOWN_BLOCK_ID, bp.cells().get(new GridPos(1, 0, 1)).blockId());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".unknown_block")
                && d.detail().contains("mod:missing")));
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".config_unknown")));
        assertTrue(bp.issues().stream().anyMatch(i -> i.code().equals("WARN_BE_UNAVAILABLE")));
    }

    @Test
    void newGenerationPositionedBlocksPreserveUnknownPropertyAndMeta() {
        String json = "{\"version\":1,\"name\":\"demo\",\"size\":[2,1,1],\"blocks\":["
                + "{\"pos\":[0,0,0],\"state\":\"minecraft:stone[facing=north,weird=on]\"},"
                + "{\"pos\":{\"x\":1,\"y\":0,\"z\":0},\"block\":\"minecraft:glass\",\"meta\":2}]}";
        FormatResult result = read(json, OPTIONS);
        assertTrue(result.success(), () -> "diagnostics " + result.diagnostics());
        Blueprint bp = result.blueprint().orElseThrow();
        assertEquals(1, bp.meta().formatVersion());
        assertEquals(new GridPos(2, 1, 1), bp.size());
        BlueprintCell stone = bp.cells().get(new GridPos(0, 0, 0));
        assertEquals("minecraft:stone", stone.blockId());
        assertEquals("north", stone.props().get("facing"));
        assertEquals("on", stone.props().get("weird"));
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".unknown_property")
                && d.detail().contains("weird")));
        assertEquals("minecraft:glass", bp.cells().get(new GridPos(1, 0, 0)).blockId());
        assertEquals(2, bp.cells().get(new GridPos(1, 0, 0)).meta());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".config_unknown")));
    }

    @Test
    void unknownVersionMalformedJsonAndLimitsFailClosed() {
        FormatResult future = read("{\"version\":2,\"size\":[1,1,1],\"blocks\":[]}", OPTIONS);
        assertFalse(future.success());
        assertEquals("RTS-BLD-010", future.diagnostics().get(0).code());
        assertTrue(future.diagnostics().get(0).messageKey().endsWith(".too_new"));
        FormatResult negative = read("{\"version\":-1,\"size\":[1,1,1],\"blocks\":[]}", OPTIONS);
        assertFalse(negative.success());
        assertEquals("RTS-BLD-008", negative.diagnostics().get(0).code());
        FormatResult invalid = read("{\"version\":1,\"size\":[1,1,1],\"blocks\":[", OPTIONS);
        assertFalse(invalid.success());
        assertEquals("RTS-BLD-009", invalid.diagnostics().get(0).code());
        FormatResult duplicate = read("{\"version\":1,\"version\":1,\"size\":[1,1,1],\"blocks\":[]}", OPTIONS);
        assertFalse(duplicate.success());
        assertEquals("RTS-BLD-009", duplicate.diagnostics().get(0).code());
        FormatResult missingBlocks = read("{\"version\":1,\"size\":[1,1,1]}", OPTIONS);
        assertFalse(missingBlocks.success());
        FormatResult badIndex = read("{\"version\":0,\"width\":1,\"height\":1,\"length\":1,\"blocks\":[\"minecraft:stone\",\"minecraft:glass\"]}", OPTIONS);
        assertFalse(badIndex.success());
        assertEquals("RTS-BLD-009", badIndex.diagnostics().get(0).code());
        FormatResult badPos = read("{\"version\":1,\"size\":[1,1,1],\"blocks\":[{\"pos\":[4,0,0],\"state\":\"minecraft:stone\"}]}", OPTIONS);
        assertFalse(badPos.success());
        FormatResult limit = read("{\"version\":1,\"size\":[2,1,1],\"blocks\":[{\"pos\":[0,0,0],\"state\":\"minecraft:stone\"},{\"pos\":[1,0,0],\"state\":\"minecraft:glass\"}]}",
                OPTIONS.withLimits(new BlueprintLimits(1_000_000, 1, 64, 32)));
        assertFalse(limit.success());
        assertEquals("RTS-BLD-007", limit.diagnostics().get(0).code());
        FormatResult depth = read("{\"version\":1,\"size\":[[1],1,1],\"blocks\":[]}",
                OPTIONS.withLimits(new BlueprintLimits(1_000_000, 100, 64, 1)));
        assertFalse(depth.success());
        assertEquals("RTS-BLD-007", depth.diagnostics().get(0).code());
        FormatResult invalidState = read("{\"version\":1,\"size\":[1,1,1],\"blocks\":[{\"pos\":[0,0,0],\"state\":\"bad state!\"}]}", OPTIONS);
        assertFalse(invalidState.success());
        assertFalse(FORMAT.write(FormatFixtures.baseBlueprint(), OPTIONS).success());
    }
}

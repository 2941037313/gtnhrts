package com.gtnhrts.rts.architect.blueprint.format;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;

final class SpongeSchematicFormatTest {
    private static final SpongeSchematicFormat FORMAT = new SpongeSchematicFormat();
    private static final FormatOptions OPTIONS = FormatOptions.standard();

    private static byte[] varints(int... values) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int value : values) {
            int v = value;
            while ((v & ~0x7f) != 0) { out.write((v & 0x7f) | 0x80); v >>>= 7; }
            out.write(v);
        }
        return out.toByteArray();
    }
    private static byte[] v2Fixture(int version, int width, int height, int length, Map<String, Integer> palette,
            byte[] data) {
        NbtTag paletteTag = NbtTag.ofCompound(toTagMap(palette));
        LinkedHashMap<String, NbtTag> tags = new LinkedHashMap<>();
        tags.put("Version", NbtTag.ofInt(version));
        tags.put("DataVersion", NbtTag.ofInt(3465));
        tags.put("Width", NbtTag.ofShort(width));
        tags.put("Height", NbtTag.ofShort(height));
        tags.put("Length", NbtTag.ofShort(length));
        if (version == 2) {
            tags.put("Palette", paletteTag);
            tags.put("BlockData", NbtTag.ofByteArray(data));
        } else {
            tags.put("Blocks", NbtTag.ofCompound(new LinkedHashMap<>(Map.of("Palette", paletteTag, "Data", NbtTag.ofByteArray(data)))));
            tags.put("BlockEntities", NbtTag.ofList(NbtTag.Type.COMPOUND, List.of()));
        }
        return ZipSafety.gzip(NbtCodec.encode("Schematic", tags));
    }
    private static LinkedHashMap<String, NbtTag> toTagMap(Map<String, Integer> map) {
        LinkedHashMap<String, NbtTag> tags = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : map.entrySet()) tags.put(e.getKey(), NbtTag.ofInt(e.getValue()));
        return tags;
    }

    @Test
    void v2PaletteAndVarIntBlockDataMapStatesPropsAndUnknownPlaceholder() {
        Map<String, Integer> palette = new LinkedHashMap<>();
        palette.put("minecraft:stone[axis=y]", 0);
        palette.put("minecraft:glass", 1);
        palette.put("minecraft:air", 2);
        palette.put("mod:missing_machine[facing=up]", 3);
        // 2x1x2: positions (x fastest, then z): stone, glass, air, unknown.
        byte[] data = varints(0, 1, 2, 3);
        byte[] gzip = v2Fixture(2, 2, 1, 2, palette, data);
        FormatResult result = FORMAT.read(gzip, OPTIONS);
        assertTrue(result.success(), () -> "diagnostics " + result.diagnostics());
        Blueprint bp = result.blueprint().orElseThrow();
        assertEquals(com.gtnhrts.rts.api.blueprint.BlueprintFormat.SPONGE_SCHEM, bp.meta().format());
        assertEquals(2, bp.meta().formatVersion());
        assertEquals(new GridPos(2, 1, 2), bp.size());
        assertEquals(4, bp.cells().size());
        assertEquals("minecraft:stone", bp.cells().get(new GridPos(0, 0, 0)).blockId());
        assertEquals("y", bp.cells().get(new GridPos(0, 0, 0)).props().get("axis"));
        assertEquals("minecraft:glass", bp.cells().get(new GridPos(1, 0, 0)).blockId());
        assertEquals("minecraft:air", bp.cells().get(new GridPos(0, 0, 1)).blockId());
        BlueprintCell unknown = bp.cells().get(new GridPos(1, 0, 1));
        assertEquals(NbtMapper.UNKNOWN_BLOCK_ID, unknown.blockId());
        assertNotEquals("minecraft:air", unknown.blockId());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".unknown_block")
                && d.code().equals("RTS-BLD-002") && d.detail().contains("mod:missing_machine")));
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".config_unknown")));
        assertTrue(bp.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-002")));
        assertTrue(result.diagnostics().stream().allMatch(d -> d.messageKey().startsWith(FormatDiagnostic.KEY_PREFIX)));
    }

    @Test
    void v3NestedBlocksCompoundReadsPaletteAndIgnoresBlockEntities() {
        Map<String, Integer> palette = new LinkedHashMap<>();
        palette.put("minecraft:oak_log[axis=x]", 0);
        palette.put("minecraft:stone", 1);
        byte[] gzip = v2Fixture(3, 2, 1, 1, palette, varints(0, 1));
        FormatResult result = FORMAT.read(gzip, OPTIONS);
        assertTrue(result.success(), () -> "diagnostics " + result.diagnostics());
        Blueprint bp = result.blueprint().orElseThrow();
        assertEquals(3, bp.meta().formatVersion());
        assertEquals(new GridPos(2, 1, 1), bp.size());
        assertEquals("x", bp.cells().get(new GridPos(0, 0, 0)).props().get("axis"));
        assertEquals("minecraft:stone", bp.cells().get(new GridPos(1, 0, 0)).blockId());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".config_unknown")));
        // Gzip may be supplied directly or already inflated; both parse the same.
        FormatResult raw = FORMAT.read(ZipSafety.gunzip(gzip, OPTIONS), OPTIONS);
        assertTrue(raw.success());
        assertEquals(bp.cells(), raw.blueprint().orElseThrow().cells());
    }

    @Test
    void futureUnsupportedCorruptAndOverLimitVersionsFailClosed() {
        Map<String, Integer> palette = Map.of("minecraft:stone", 0);
        FormatResult tooNew = FORMAT.read(v2Fixture(4, 1, 1, 1, palette, varints(0)), OPTIONS);
        assertFalse(tooNew.success());
        assertEquals("RTS-BLD-010", tooNew.diagnostics().get(0).code());
        assertTrue(tooNew.diagnostics().get(0).messageKey().endsWith(".too_new"));
        FormatResult old = FORMAT.read(v2Fixture(1, 1, 1, 1, palette, varints(0)), OPTIONS);
        assertFalse(old.success());
        assertEquals("RTS-BLD-008", old.diagnostics().get(0).code());
        FormatResult truncatedVarInt = FORMAT.read(v2Fixture(2, 2, 1, 1,
                Map.of("minecraft:stone", 0), new byte[]{(byte) 0x80}), OPTIONS);
        assertFalse(truncatedVarInt.success());
        assertEquals("RTS-BLD-009", truncatedVarInt.diagnostics().get(0).code());
        assertTrue(truncatedVarInt.diagnostics().get(0).messageKey().endsWith(".corrupt"));
        FormatResult badPalette = FORMAT.read(v2Fixture(2, 1, 1, 1, palette, varints(9)), OPTIONS);
        assertFalse(badPalette.success());
        assertEquals("RTS-BLD-009", badPalette.diagnostics().get(0).code());
        FormatResult trailing = FORMAT.read(v2Fixture(2, 1, 1, 1, palette, varints(0, 0)), OPTIONS);
        assertFalse(trailing.success());
        FormatResult wrongBytes = FORMAT.read(new byte[]{1, 2, 3, 4}, OPTIONS);
        assertFalse(wrongBytes.success());
        FormatResult limit = FORMAT.read(v2Fixture(2, 2, 1, 2, palette, varints(0, 0, 0, 0)),
                OPTIONS.withLimits(new BlueprintLimits(1_000_000, 3, 64, 32)));
        assertFalse(limit.success());
        assertEquals("RTS-BLD-007", limit.diagnostics().get(0).code());
        FormatResult dimLimit = FORMAT.read(v2Fixture(2, 2, 1, 2, palette, varints(0, 0, 0, 0)),
                OPTIONS.withLimits(new BlueprintLimits(1_000_000, 100, 1, 32)));
        assertFalse(dimLimit.success());
        assertEquals("RTS-BLD-007", dimLimit.diagnostics().get(0).code());
        assertFalse(FORMAT.write(FormatFixtures.baseBlueprint(), OPTIONS).success());
    }
}
